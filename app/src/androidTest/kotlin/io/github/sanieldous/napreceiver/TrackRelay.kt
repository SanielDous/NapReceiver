package io.github.sanieldous.napreceiver

import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
 * died while its picture goes on (scenario 8). Without [video], likewise the RTP packets of the
 * picture: a camera that offers a picture and sends none (issue #179).
 *
 * [servedPath] stands in for a camera that restarted with another stream: the requests of the app
 * name the path it was given, and the relay asks the test camera for another path instead. With
 * [cut] and [pass] around it, the camera comes back with another session description.
 *
 * With an [account], the relay is a camera with an account of its own: it asks the app to sign in
 * (401 with Basic or Digest), checks the answer as a camera does, and signs in at the test camera
 * with the test camera's own account instead.
 *
 * [close] ends everything and waits for the threads, so that nothing lives on into the next test.
 */
class TrackRelay(private val upstreamHost: String, private val upstreamPort: Int) : AutoCloseable {

    /** Whether the sound of the camera reaches the app. */
    @Volatile
    var audio: Boolean = true

    /** RTP packets of the sound passed on to the app, and those dropped without [audio] or by [audioEveryMs]. */
    val audioPackets = AtomicInteger()
    val droppedAudioPackets = AtomicInteger()

    /**
     * With more than 0, at most one RTP packet of the sound passes per this many ms and the rest
     * are dropped: the sparse packets of a camera that suppresses its pauses but still sends a
     * frame now and then (Opus DTX: one every 400 ms; AMR: a silence descriptor every 160 ms).
     */
    @Volatile
    var audioEveryMs: Long = 0

    @Volatile
    private var lastAudioPassedAtMs = 0L

    /** Whether the picture of the camera reaches the app. */
    @Volatile
    var video: Boolean = true

    /** RTP packets of the picture passed on to the app, and those dropped without [video]. */
    val videoPackets = AtomicInteger()
    val droppedVideoPackets = AtomicInteger()

    /** Pictures passed on to the app: RTP packets of the picture with a new timestamp. */
    val videoFrames = AtomicInteger()

    /** Bytes of the RTP packets of the picture passed on to the app. */
    val videoBytes = AtomicLong()

    /** The session descriptions of the camera (the bodies of its answers to DESCRIBE), in order. */
    val descriptions: MutableList<String> = CopyOnWriteArrayList()

    /**
     * Requests of the app whose `Authorization` header holds a line break inside its value, not
     * only at its end: Media3 1.11.1 asks Android for Base64 with a line break after every 76
     * characters (`Base64.DEFAULT`), so a long `user:password` is cut in two lines. The app repairs
     * that before it sends the request (spec 16.2), so none should come.
     */
    val brokenAuthorizations = AtomicInteger()

    /**
     * The first part of the path the test camera is asked for, in place of the one in the app's
     * requests; null passes them as they are. A connection keeps the value it had when it opened.
     */
    @Volatile
    var servedPath: String? = null

    /** The account the app must sign in with, see [Account]; null passes the requests as they are. */
    @Volatile
    var account: Account? = null

    /**
     * The account of a camera: [user] and [password], asked for with a digest (RFC 2617, without
     * qop, as Media3 1.11.1 answers it) or, without [digest], with Basic (RFC 7617, where the user
     * name ends at the first colon). [upstreamUser] and [upstreamPassword] are the test camera's.
     */
    class Account(
        val user: String,
        val password: String,
        val digest: Boolean,
        val upstreamUser: String,
        val upstreamPassword: String,
    )

    /** Requests of the app that came with the right sign-in for [account]. */
    val signedIn = AtomicInteger()

    /** Requests of the app the relay refused with 401, for [account]. */
    val refused = AtomicInteger()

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

    /** See [fallSilent]: nothing is accepted, and the queue is full of [fillers]. */
    @Volatile
    private var silent = false
    private val fillers = CopyOnWriteArrayList<Socket>()

    /** The [fillers] still to be taken out of the queue after a silence. */
    private val drain = AtomicInteger()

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

    /**
     * Drops every connection and answers nothing from now on, until [pass]: a camera whose network
     * swallows everything. Nothing is refused; a connect runs into its own time limit. Linux drops
     * the SYN to a socket whose queue is full, so the relay takes no more connections and fills
     * its queue itself, until a connect of its own gets no answer.
     */
    fun fallSilent() {
        silent = true
        sockets.forEach(::drop)
        // The accept that is under way ends.
        Thread.sleep(2L * ACCEPT_POLL_MS)
        repeat(2 * BACKLOG) {
            val filler = Socket()
            try {
                filler.connect(InetSocketAddress(LOOPBACK, port), SILENT_CONNECT_MS)
                fillers += filler
            } catch (_: SocketTimeoutException) {
                filler.close()
                return
            }
        }
        error("the relay still takes connections: ${fillers.size} in its queue")
    }

    fun pass() {
        if (silent) {
            fillers.forEach { runCatching { it.close() } }
            // They stand first in the queue; nobody is behind them who wants the camera.
            drain.set(fillers.size)
            fillers.clear()
            silent = false
        }
        cutting = false
    }

    override fun close() {
        closed = true
        fillers.forEach { runCatching { it.close() } }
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
            if (silent) {
                Thread.sleep(ACCEPT_POLL_MS.toLong())
                continue
            }
            val client = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                return
            }
            if (drain.get() > 0) {
                drain.decrementAndGet()
                runCatching { client.close() }
                continue
            }
            if (cutting || silent) {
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

        /** The path asked for in place of the app's, see [servedPath]. */
        var servedPath: String? = null

        /** The RTP timestamp of the last packet of the picture. */
        var videoTimestamp: Long = -1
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
        if (closed || cutting || silent) {
            drop(client)
            drop(upstream)
            return
        }
        val tracks = Tracks().also { it.servedPath = servedPath }
        start("track-relay-requests") { pump(client, upstream, tracks, fromApp = true) }
        start("track-relay-answers") { pump(upstream, client, tracks, fromApp = false) }
    }

    /** Passes interleaved frames and RTSP messages from [from] to [to], one by one. */
    private fun pump(from: Socket, to: Socket, tracks: Tracks, fromApp: Boolean) {
        try {
            val input = DataInputStream(BufferedInputStream(from.getInputStream()))
            while (true) {
                val first = input.read()
                if (first < 0) break
                if (first == INTERLEAVED) {
                    val channel = input.readUnsignedByte()
                    val length = input.readUnsignedShort()
                    val packet = ByteArray(length).also(input::readFully)
                    if (!fromApp && !frame(channel, tracks, packet)) continue
                    write(to, byteArrayOf(first.toByte(), channel.toByte(), (length shr 8).toByte(), length.toByte()) + packet)
                } else {
                    var message = rtspMessage(first, input).let { if (fromApp) served(it, tracks.servedPath) else it }
                    val account = account
                    if (fromApp && account != null) {
                        learn(message.toString(Charsets.UTF_8), tracks, fromApp)
                        val signed = signIn(message, account)
                        if (signed == null) {
                            refused.incrementAndGet()
                            write(from, unauthorized(message, account))
                            continue
                        }
                        signedIn.incrementAndGet()
                        message = signed
                    } else {
                        learn(message.toString(Charsets.UTF_8), tracks, fromApp)
                    }
                    write(to, message)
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
                val every = audioEveryMs
                if (every > 0) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastAudioPassedAtMs < every) {
                        droppedAudioPackets.incrementAndGet()
                        return false
                    }
                    lastAudioPassedAtMs = now
                }
                audioPackets.incrementAndGet()
            }
            VIDEO -> {
                if (!video) {
                    droppedVideoPackets.incrementAndGet()
                    return false
                }
                videoPackets.incrementAndGet()
                videoBytes.addAndGet(packet.size.toLong())
                if (packet.size >= RTP_HEADER_BYTES) {
                    val timestamp = (4 until 8).fold(0L) { value, at -> (value shl 8) or (packet[at].toLong() and 0xFF) }
                    if (timestamp != tracks.videoTimestamp) videoFrames.incrementAndGet()
                    tracks.videoTimestamp = timestamp
                }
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
            descriptions += body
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
        val head = text.substringBefore("\r\n\r\n")
        val authorization = head.split("\r\n").firstOrNull { it.startsWith("Authorization:", ignoreCase = true) }
        if (authorization != null && '\n' in authorization.trimEnd('\n')) brokenAuthorizations.incrementAndGet()
        if (!text.startsWith("SETUP ")) return
        val uri = text.substringBefore("\r\n").split(' ').getOrElse(1) { "" }
        val channel = INTERLEAVED_CHANNELS.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return
        fun names(control: String) = uri == control || uri.endsWith("/$control")
        when {
            tracks.audioControls.any(::names) -> tracks.kinds[channel] = AUDIO
            tracks.videoControls.any(::names) -> tracks.kinds[channel] = VIDEO
        }
    }

    /**
     * The request [message] of the app with the first part of its path replaced by [path], see
     * [servedPath]. Only the request line changes, so its length counts for nothing.
     */
    private fun served(message: ByteArray, path: String?): ByteArray {
        if (path == null) return message
        val text = message.toString(Charsets.ISO_8859_1)
        val lineEnd = text.indexOf("\r\n")
        if (lineEnd <= 0) return message
        val parts = text.substring(0, lineEnd).split(' ')
        if (parts.size != 3) return message
        val uri = parts[1]
        val scheme = uri.indexOf("://")
        val pathStart = if (scheme > 0) uri.indexOf('/', scheme + 3) else -1
        if (pathStart < 0) return message
        val rest = uri.substring(pathStart + 1)
        val tail = rest.indexOf('/').let { if (it < 0) "" else rest.substring(it) }
        val line = "${parts[0]} ${uri.substring(0, pathStart + 1)}$path$tail ${parts[2]}"
        return (line + text.substring(lineEnd)).toByteArray(Charsets.ISO_8859_1)
    }

    /**
     * The request [message] signed in for the test camera, if it carries the right sign-in for
     * [account]; null if not. Only the `Authorization` header changes.
     */
    private fun signIn(message: ByteArray, account: Account): ByteArray? {
        val text = message.toString(Charsets.UTF_8)
        val headEnd = text.indexOf("\r\n\r\n")
        if (headEnd < 0) return null
        val lines = text.substring(0, headEnd).split("\r\n")
        val method = lines.first().substringBefore(' ')
        fun isAuthorization(line: String) = line.startsWith("Authorization:", ignoreCase = true)
        val value = lines.drop(1).firstOrNull(::isAuthorization)?.substringAfter(':')?.trim() ?: return null
        val right = if (account.digest) digestIsRight(value, account, method) else basicIsRight(value, account)
        if (!right) return null
        val upstream = Base64.getEncoder()
            .encodeToString("${account.upstreamUser}:${account.upstreamPassword}".toByteArray(Charsets.UTF_8))
        val head = (lines.filterNot(::isAuthorization) + "Authorization: Basic $upstream").joinToString("\r\n")
        return (head + text.substring(headEnd)).toByteArray(Charsets.UTF_8)
    }

    /** RFC 7617: `user:password` in Base64; line breaks inside it are read over, as many servers do. */
    private fun basicIsRight(value: String, account: Account): Boolean {
        if (!value.startsWith("Basic ", ignoreCase = true)) return false
        val decoded = runCatching { String(Base64.getMimeDecoder().decode(value.substring(BASIC.length)), Charsets.UTF_8) }
            .getOrNull() ?: return false
        return decoded == "${account.user}:${account.password}"
    }

    /** RFC 2617 without qop: the response for [method] and the `uri` the request names. */
    private fun digestIsRight(value: String, account: Account, method: String): Boolean {
        if (!value.startsWith("Digest ", ignoreCase = true)) return false
        val fields = DIGEST_FIELD.findAll(value.substring(DIGEST.length))
            .associate { it.groupValues[1].lowercase() to it.groupValues[2].ifEmpty { it.groupValues[3] } }
        if (fields["username"] != account.user || fields["realm"] != REALM || fields["nonce"] != NONCE) return false
        val uri = fields["uri"] ?: return false
        val ha1 = md5("${account.user}:$REALM:${account.password}")
        val ha2 = md5("$method:$uri")
        return fields["response"] == md5("$ha1:$NONCE:$ha2")
    }

    /** The answer of a camera to a request without the right sign-in. */
    private fun unauthorized(message: ByteArray, account: Account): ByteArray {
        val cseq = CSEQ.find(message.toString(Charsets.UTF_8))?.groupValues?.get(1) ?: "0"
        val challenge = if (account.digest) "Digest realm=\"$REALM\", nonce=\"$NONCE\"" else "Basic realm=\"$REALM\""
        return "RTSP/1.0 401 Unauthorized\r\nCSeq: $cseq\r\nWWW-Authenticate: $challenge\r\n\r\n".toByteArray(Charsets.US_ASCII)
    }

    private fun md5(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** Writes to [socket]; both pumps of a connection may write to the app, one at a time. */
    private fun write(socket: Socket, bytes: ByteArray) {
        if (cutting) throw IOException("cut")
        synchronized(socket) {
            val output = socket.getOutputStream()
            output.write(bytes)
            output.flush()
        }
    }

    /**
     * One RTSP message that began with [first]: header lines up to the empty one, then the body. A
     * line ends with CR LF (RFC 2326, 4); a bare LF inside it, as in Media3's Basic sign-in, does
     * not end it.
     */
    private fun rtspMessage(first: Int, input: DataInputStream): ByteArray {
        val message = ByteArrayOutputStream()
        message.write(first)
        var contentLength = 0
        var line = ByteArrayOutputStream().apply { write(first) }
        var previous = first
        while (true) {
            val next = input.read()
            if (next < 0) throw EOFException()
            message.write(next)
            if (message.size() > MAX_BODY_BYTES) throw IOException("an RTSP head without end")
            val endOfLine = next == '\n'.code && previous == '\r'.code
            previous = next
            if (!endOfLine) {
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
        val DIGEST_FIELD = Regex("""([A-Za-z]+)\s*=\s*(?:"([^"]*)"|([^,\s]+))""")
        val CSEQ = Regex("""(?im)^CSeq:\s*(\d+)""")
        const val BASIC = "Basic "
        const val DIGEST = "Digest "
        const val REALM = "NapReceiver test camera"
        const val NONCE = "4e617052656365697665720000000001"
        val INTERLEAVED_CHANNELS = Regex("""interleaved=(\d+)""", RegexOption.IGNORE_CASE)
        const val LOOPBACK = "127.0.0.1"
        const val INTERLEAVED = '$'.code
        const val BACKLOG = 50

        /** A connect on the phone itself takes well under a millisecond; one that takes this long got no answer. */
        const val SILENT_CONNECT_MS = 500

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
