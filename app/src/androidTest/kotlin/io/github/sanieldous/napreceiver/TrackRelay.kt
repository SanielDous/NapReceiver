package io.github.sanieldous.napreceiver

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A relay on a port of the phone between the app and the test camera, like [TcpRelay], that knows
 * which interleaved channel carries which track, whatever the payload type: it reads the session
 * description of the camera (the answer to DESCRIBE) and the SETUP requests of the app, which name
 * a track and the channels it gets (RFC 2326, 10.12). [TcpRelay] tells the sound from the picture
 * by the static payload type of G.711; AAC, Opus, PCM and the rest have dynamic ones like the
 * picture.
 *
 * [cut] drops every connection and refuses new ones, a camera that was switched off; [pass] takes
 * connections again. Without [audio], the RTP packets of the sound track are dropped and the
 * picture, the RTCP reports and the RTSP answers pass: a camera whose microphone or sound encoder
 * died while its picture goes on (scenario 8).
 *
 * [close] ends everything and waits for the threads, so that nothing lives on into the next test.
 */
class TrackRelay(private val upstreamHost: String, private val upstreamPort: Int) : AutoCloseable {

    /** Whether the sound of the camera reaches the app. */
    @Volatile
    var audio: Boolean = true

    /** RTP packets of the sound passed on to the app, and those dropped without [audio]. */
    val audioPackets = AtomicInteger()
    val droppedAudioPackets = AtomicInteger()

    /** RTP packets of the picture passed on to the app. */
    val videoPackets = AtomicInteger()

    /**
     * The encodings the camera announced in its session descriptions (`a=rtpmap`), as
     * "kind encoding" in upper case, for example "AUDIO MP4A-LATM" or "VIDEO H265".
     */
    val encodings: MutableSet<String> = CopyOnWriteArraySet()

    /**
     * For an H.265 picture: the NAL units of the camera by their type (RFC 7798, 1.1.4), counted in
     * the RTP packets of the picture that passed, with the units inside aggregation packets and the
     * first fragment of each fragmented unit. 19 and 20 are IDR pictures, 21 a CRA picture.
     */
    val h265NalUnits = ConcurrentHashMap<Int, AtomicInteger>()

    /** [h265NalUnits] as "type: count", sorted by type. */
    fun h265NalSummary(): String = h265NalUnits.toSortedMap().entries.joinToString { "${it.key}: ${it.value.get()}" }

    /** The connections the relay took and led on to the camera. */
    val openedConnections = AtomicInteger()

    @Volatile
    private var cutting = false

    @Volatile
    private var closed = false

    // Not getLoopbackAddress(): on Android that is ::1, and the address of the app is 127.0.0.1.
    private val server = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName(LOOPBACK), 0), BACKLOG)
        soTimeout = ACCEPT_POLL_MS
    }
    private val sockets = CopyOnWriteArraySet<Socket>()
    private val threads = CopyOnWriteArraySet<Thread>()

    /** The port on the phone that leads to the camera. */
    val port: Int = server.localPort

    init {
        start("track-relay-accept") { accept() }
    }

    /** [url] of the camera, led through the relay. */
    fun route(url: String): String = url.replaceFirst("@$upstreamHost:$upstreamPort/", "@$LOOPBACK:$port/")
        .also { check(it != url) { "the address of the test camera is not understood" } }

    /** Drops every connection and refuses new ones, until [pass]. */
    fun cut() {
        cutting = true
        sockets.forEach(::drop)
    }

    fun pass() {
        cutting = false
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        sockets.forEach(::drop)
        val deadline = System.currentTimeMillis() + CLOSE_TIMEOUT_MS
        threads.forEach { it.join(maxOf(1, deadline - System.currentTimeMillis())) }
        val alive = threads.filter { it.isAlive }.map { it.name }
        check(alive.isEmpty()) { "relay threads still running after close: $alive" }
    }

    private fun start(name: String, body: () -> Unit) {
        val started = thread(name = name, isDaemon = true, start = false) {
            try {
                body()
            } finally {
                threads -= Thread.currentThread()
            }
        }
        threads += started
        started.start()
    }

    private fun accept() {
        while (!closed) {
            val client = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                return
            }
            if (cutting) {
                runCatching { client.close() }
                continue
            }
            start("track-relay-open") { open(client) }
        }
    }

    /** What one connection learned about its tracks. */
    private class Tracks {
        /** The control attributes of the sound tracks in the session description. */
        val audioControls = CopyOnWriteArraySet<String>()
        val videoControls = CopyOnWriteArraySet<String>()

        /** The RTP channel of each track the app set up, by its kind. */
        val kinds = ConcurrentHashMap<Int, String>()
    }

    private fun open(client: Socket) {
        openedConnections.incrementAndGet()
        sockets += client
        val upstream = Socket()
        sockets += upstream
        try {
            upstream.connect(InetSocketAddress(upstreamHost, upstreamPort), CONNECT_TIMEOUT_MS)
        } catch (_: IOException) {
            drop(client)
            drop(upstream)
            return
        }
        if (closed || cutting) {
            drop(client)
            drop(upstream)
            return
        }
        val tracks = Tracks()
        start("track-relay-requests") { pump(client, upstream, tracks, fromApp = true) }
        start("track-relay-answers") { pump(upstream, client, tracks, fromApp = false) }
    }

    /** Passes interleaved frames and RTSP messages from [from] to [to], one by one. */
    private fun pump(from: Socket, to: Socket, tracks: Tracks, fromApp: Boolean) {
        try {
            val input = DataInputStream(BufferedInputStream(from.getInputStream()))
            val output = to.getOutputStream()
            while (true) {
                val first = input.read()
                if (first < 0) break
                if (first == INTERLEAVED) {
                    val channel = input.readUnsignedByte()
                    val length = input.readUnsignedShort()
                    val packet = ByteArray(length).also(input::readFully)
                    if (!fromApp && !frame(channel, tracks, packet)) continue
                    write(output, byteArrayOf(first.toByte(), channel.toByte(), (length shr 8).toByte(), length.toByte()) + packet)
                } else {
                    val message = rtspMessage(first, input)
                    learn(message.toString(Charsets.UTF_8), tracks, fromApp)
                    write(output, message)
                }
            }
        } catch (_: IOException) {
            // The other side is gone or the relay dropped the connection.
        } catch (_: RuntimeException) {
            // Something that is no RTSP: the connection is dropped, the test process lives on.
        } finally {
            drop(from)
            drop(to)
        }
    }

    /** Whether a frame of the camera on [channel] passes, and counts it. */
    private fun frame(channel: Int, tracks: Tracks, packet: ByteArray): Boolean {
        if (channel % 2 != 0) return true
        when (tracks.kinds[channel]) {
            AUDIO -> {
                if (!audio) {
                    droppedAudioPackets.incrementAndGet()
                    return false
                }
                audioPackets.incrementAndGet()
            }
            VIDEO -> {
                videoPackets.incrementAndGet()
                if ("VIDEO H265" in encodings) runCatching { countH265(packet) }
            }
        }
        return true
    }

    /** Counts the NAL units of one RTP packet of an H.265 picture by type; see [h265NalUnits]. */
    private fun countH265(packet: ByteArray) {
        val first = packet[0].toInt() and 0xFF
        var offset = RTP_HEADER_BYTES + (first and 0x0F) * CSRC_BYTES
        if (first and RTP_EXTENSION != 0) {
            val words = ((packet[offset + 2].toInt() and 0xFF) shl 8) or (packet[offset + 3].toInt() and 0xFF)
            offset += EXTENSION_HEADER_BYTES + words * EXTENSION_WORD_BYTES
        }
        fun type(at: Int) = (packet[at].toInt() shr 1) and 0x3F
        fun count(type: Int) = h265NalUnits.getOrPut(type) { AtomicInteger() }.incrementAndGet()
        when (val type = type(offset)) {
            H265_AGGREGATION -> {
                var at = offset + H265_PAYLOAD_HEADER_BYTES
                while (at + AP_SIZE_BYTES < packet.size) {
                    val size = ((packet[at].toInt() and 0xFF) shl 8) or (packet[at + 1].toInt() and 0xFF)
                    count(type(at + AP_SIZE_BYTES))
                    at += AP_SIZE_BYTES + size
                }
            }
            H265_FRAGMENT -> {
                val header = packet[offset + H265_PAYLOAD_HEADER_BYTES].toInt() and 0xFF
                if (header and FU_START != 0) count(header and 0x3F)
            }
            else -> count(type)
        }
    }

    /**
     * Learns the tracks from the session description in an answer of the camera, and the channels
     * of a track from a SETUP request of the app (`Transport: ...;interleaved=0-1`).
     */
    private fun learn(text: String, tracks: Tracks, fromApp: Boolean) {
        if (!fromApp) {
            val body = text.substringAfter("\r\n\r\n", "")
            if (!body.startsWith("v=")) return
            var kind = ""
            for (line in body.lines().map { it.trim() }) {
                if (line.startsWith("m=")) {
                    kind = line.removePrefix("m=").substringBefore(' ')
                    // The static payload types of G.711 need no rtpmap (RFC 3551).
                    val types = line.split(' ').drop(3)
                    if ("0" in types) encodings += "$kind PCMU".uppercase()
                    if ("8" in types) encodings += "$kind PCMA".uppercase()
                }
                if (line.startsWith("a=rtpmap:") && kind.isNotEmpty()) {
                    val encoding = line.substringAfter(' ', "").substringBefore('/')
                    if (encoding.isNotEmpty()) encodings += "$kind $encoding".uppercase()
                }
                if (line.startsWith("a=control:") && kind.isNotEmpty()) {
                    val control = line.removePrefix("a=control:")
                    if (kind == AUDIO) tracks.audioControls += control
                    if (kind == VIDEO) tracks.videoControls += control
                }
            }
            return
        }
        if (!text.startsWith("SETUP ")) return
        val uri = text.substringBefore("\r\n").split(' ').getOrElse(1) { "" }
        val channel = INTERLEAVED_CHANNELS.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return
        fun names(control: String) = uri == control || uri.endsWith("/$control")
        when {
            tracks.audioControls.any(::names) -> tracks.kinds[channel] = AUDIO
            tracks.videoControls.any(::names) -> tracks.kinds[channel] = VIDEO
        }
    }

    private fun write(output: OutputStream, bytes: ByteArray) {
        if (cutting) throw IOException("cut")
        output.write(bytes)
        output.flush()
    }

    /** One RTSP message that began with [first]: header lines up to the empty one, then the body. */
    private fun rtspMessage(first: Int, input: DataInputStream): ByteArray {
        val message = ByteArrayOutputStream()
        message.write(first)
        var contentLength = 0
        var line = ByteArrayOutputStream().apply { write(first) }
        while (true) {
            val next = input.read()
            if (next < 0) throw EOFException()
            message.write(next)
            if (message.size() > MAX_BODY_BYTES) throw IOException("an RTSP head without end")
            if (next != '\n'.code) {
                line.write(next)
                continue
            }
            val text = line.toString(Charsets.US_ASCII.name()).trim()
            line = ByteArrayOutputStream()
            if (text.isEmpty()) break
            val (name, value) = text.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            if (name.trim().equals("Content-Length", ignoreCase = true)) {
                contentLength = value.trim().toIntOrNull()?.takeIf { it in 0..MAX_BODY_BYTES }
                    ?: throw IOException("no usable Content-Length: $value")
            }
        }
        message.write(ByteArray(contentLength).also(input::readFully))
        return message.toByteArray()
    }

    private fun drop(socket: Socket) {
        runCatching { socket.close() }
        sockets -= socket
    }

    private companion object {
        const val AUDIO = "audio"
        const val VIDEO = "video"
        val INTERLEAVED_CHANNELS = Regex("""interleaved=(\d+)""", RegexOption.IGNORE_CASE)
        const val LOOPBACK = "127.0.0.1"
        const val INTERLEAVED = '$'.code
        const val BACKLOG = 50

        /** Far more than any RTSP body of the test camera, a session description of a few hundred bytes. */
        const val MAX_BODY_BYTES = 64 * 1024
        const val CONNECT_TIMEOUT_MS = 5_000
        const val CLOSE_TIMEOUT_MS = 10_000L
        const val ACCEPT_POLL_MS = 50
        const val RTP_HEADER_BYTES = 12
        const val CSRC_BYTES = 4
        const val RTP_EXTENSION = 0x10
        const val EXTENSION_HEADER_BYTES = 4
        const val EXTENSION_WORD_BYTES = 4
        const val H265_PAYLOAD_HEADER_BYTES = 2
        const val H265_AGGREGATION = 48
        const val H265_FRAGMENT = 49
        const val AP_SIZE_BYTES = 2
        const val FU_START = 0x80
    }
}
