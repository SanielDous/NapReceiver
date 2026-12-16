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
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Spec section 13.1, the part of the "Störschicht" a test can play from inside the app's own
 * process: a relay on a port of the phone between the app and the test camera. RTSP runs over
 * TCP (section 4), so picture, sound and the RTSP exchange all pass through it.
 *
 * It passes everything on ([pass]), drops every connection and refuses new ones as if the camera
 * were switched off ([cut]), or keeps connections open and passes nothing on, a hang without a
 * disconnect ([hang], scenario 7). Leaving a hang drops what was held: the camera has long given
 * up on those sessions.
 *
 * [close] ends everything, also a hang: it closes the server and every socket, which ends every
 * thread of the relay, and waits for them, so that nothing of one test lives on into the next.
 *
 * Without [media], it plays a camera that answers but sends nothing (issue #102): the RTSP
 * exchange passes in both directions, but the picture and sound the camera interleaves into the
 * connection (RFC 2326, 10.12) never reach the app. The relay itself still receives them; it runs
 * in the app's process, so they count for the traffic counter of the app, but not for the
 * connection of the player. [media] can be switched while the relay runs, if it was created with
 * [filtering]: a camera that comes back after an outage with an answer but without sound.
 *
 * With [mediaDelayMs], every connection gets its picture and sound only that long after it was
 * opened: a camera that needs a while to its first sound. What the camera sent meanwhile is held
 * and passed on then, so that the first packet carries the timestamp the answer to PLAY announced,
 * as with a real camera. With [NEVER], picture and sound are dropped and the answers pass.
 * [holdingMedia] holds them the same way, for as long as the test wants.
 *
 * With [mediaLifetimeMs], the relay ends every connection that long after the first picture or
 * sound it passed on: a camera that serves a stream for a moment and then ends the connection.
 *
 * With [wrapSoon], the relay renumbers the RTP packets of each channel so that their sequence
 * numbers wrap from 65535 to 0 after [WRAP_AFTER_PACKETS] packets (issue #140): a camera that
 * reaches the wrap within seconds instead of minutes.
 */
class TcpRelay(
    private val upstreamHost: String,
    private val upstreamPort: Int,
    media: Boolean = true,
    mediaDelayMs: Long = 0,
    filtering: Boolean = false,
) : AutoCloseable {

    /**
     * How long after it was opened a connection gets picture and sound. A connection takes the
     * value it finds when it opens; a change holds for the connections opened after it, so that
     * the session that runs keeps its sound while the next one has none ([NEVER]).
     */
    @Volatile
    var mediaDelayMs: Long = mediaDelayMs

    /**
     * While set, every connection holds its picture and sound as with [mediaDelayMs], until the
     * test clears it: a camera whose first sound comes when the test says, not after a fixed time.
     * Needs [filtering].
     */
    @Volatile
    var holdingMedia: Boolean = false
        set(value) {
            check(filtering) { "a relay without filtering cannot hold its media" }
            field = value
        }

    /** Whether picture and sound of the camera reach the app. */
    @Volatile
    var media: Boolean = media
        set(value) {
            check(filtering) { "a relay without filtering cannot switch its media" }
            field = value
        }

    /**
     * How long a connection lives after the first picture or sound it passed on; then the relay
     * ends it, as a camera that ends its stream a moment after it began (F18b). A connection takes
     * the value it finds when it opens; [NEVER] for no end. Needs [filtering].
     */
    @Volatile
    var mediaLifetimeMs: Long = NEVER
        set(value) {
            check(filtering) { "a relay without filtering cannot end its connections" }
            field = value
        }

    /** The connections the relay ended because their [mediaLifetimeMs] was over. */
    val endedConnections = AtomicInteger()

    /** When the relay last ended a connection for its [mediaLifetimeMs], in [SystemClock.elapsedRealtime]. */
    @Volatile
    var lastEndedAtMs: Long = 0
        private set

    /** The connections of the app the relay took and led on to the camera; not the refused ones. */
    val openedConnections = AtomicInteger()

    /** When the relay last took a connection of the app, in [SystemClock.elapsedRealtime]. */
    @Volatile
    var lastOpenedAtMs: Long = 0
        private set

    /**
     * Drops the RTP packets (picture and sound, the even interleaved channels) and passes RTCP on:
     * a camera whose connection still trickles, but that sends no sound. Needs [filtering].
     */
    @Volatile
    var rtcpOnly: Boolean = false
        set(value) {
            check(filtering) { "a relay without filtering cannot drop RTP" }
            field = value
        }

    /**
     * Whether the connections opened from now on number their RTP packets to wrap soon; see the
     * class. Needs [filtering].
     */
    @Volatile
    var wrapSoon: Boolean = false
        set(value) {
            check(filtering) { "a relay without filtering cannot renumber" }
            field = value
        }

    private val filtering = filtering || !media || mediaDelayMs > 0

    private enum class Mode { PASS, CUT, HANG }

    // Not getLoopbackAddress(): on Android that is ::1, and the address of the app is 127.0.0.1.
    private val server = ServerSocket(0, BACKLOG, InetAddress.getByName(LOOPBACK))
    private val sockets = CopyOnWriteArraySet<Socket>()
    private val threads = CopyOnWriteArraySet<Thread>()

    @Volatile
    private var mode = Mode.PASS

    @Volatile
    private var closed = false

    /** The port on the phone that leads to the camera. */
    val port: Int = server.localPort

    /** Without [media]: the RTSP messages of the camera passed on, and the frames held back. */
    val answers = AtomicInteger()
    val withheldFrames = AtomicInteger()

    init {
        start("relay-accept") { accept() }
    }

    /** [url] of the camera, led through the relay. */
    fun route(url: String): String = url.replaceFirst("@$upstreamHost:$upstreamPort/", "@$LOOPBACK:$port/")
        .also { check(it != url) { "the address of the test camera is not understood" } }

    fun pass() = switchTo(Mode.PASS)

    fun cut() = switchTo(Mode.CUT)

    fun hang() = switchTo(Mode.HANG)

    override fun close() {
        closed = true
        runCatching { server.close() }
        dropAll()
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

    private fun switchTo(next: Mode) {
        val before = mode
        mode = next
        if (next == Mode.CUT || before == Mode.HANG) dropAll()
    }

    private fun accept() {
        while (!closed) {
            val client = try {
                server.accept()
            } catch (_: IOException) {
                return
            }
            if (mode == Mode.CUT) {
                runCatching { client.close() }
                continue
            }
            start("relay-open") { open(client) }
        }
    }

    private fun open(client: Socket) {
        lastOpenedAtMs = SystemClock.elapsedRealtime()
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
        if (closed || mode == Mode.CUT || client.isClosed) {
            drop(client)
            drop(upstream)
            return
        }
        pump(client, upstream)
        if (filtering) pumpFiltered(upstream, client) else pump(upstream, client)
    }

    /**
     * Passes the RTSP messages of the camera on, and its interleaved frames only while [media] is
     * on and [mediaDelayMs] since the connection was opened have passed; the others are dropped.
     */
    private fun pumpFiltered(from: Socket, to: Socket) = start("relay-pump") {
        val openedAt = System.currentTimeMillis()
        val delayMs = mediaDelayMs
        val lifetimeMs = mediaLifetimeMs
        // Per channel: what is added to the camera's sequence numbers, modulo 2^16.
        val wrapOffsets = if (wrapSoon) HashMap<Int, Int>() else null
        var firstMediaAt = 0L
        try {
            val input = DataInputStream(BufferedInputStream(from.getInputStream()))
            val output = to.getOutputStream()
            while (true) {
                val first = input.read()
                if (first < 0) break
                val message = if (first == INTERLEAVED) {
                    // Channel, then the length of the RTP or RTCP packet that follows.
                    val channel = input.readUnsignedByte()
                    val length = input.readUnsignedShort()
                    val packet = ByteArray(length).also(input::readFully)
                    val rtp = channel % 2 == 0
                    // A slow camera: its first packet comes late, with the timestamp its PLAY answer
                    // announced. So the stream is held, not cut short at its beginning.
                    if (delayMs < NEVER) {
                        while ((System.currentTimeMillis() - openedAt < delayMs || holdingMedia) && !closed && !from.isClosed) {
                            Thread.sleep(HANG_POLL_MS)
                        }
                    }
                    if (!media || (rtp && rtcpOnly) || delayMs >= NEVER) {
                        withheldFrames.incrementAndGet()
                        continue
                    }
                    // A camera that ends the connection a moment after its stream began.
                    val now = System.currentTimeMillis()
                    if (firstMediaAt == 0L) firstMediaAt = now
                    if (lifetimeMs < NEVER && now - firstMediaAt >= lifetimeMs) {
                        lastEndedAtMs = SystemClock.elapsedRealtime()
                        endedConnections.incrementAndGet()
                        break
                    }
                    if (rtp && wrapOffsets != null && length >= RTP_HEADER && (packet[0].toInt() and 0xC0) == RTP_VERSION_2) {
                        val sequence = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
                        val offset = wrapOffsets.getOrPut(channel) { (SEQUENCES - WRAP_AFTER_PACKETS - sequence) and SEQUENCE_MASK }
                        val renumbered = (sequence + offset) and SEQUENCE_MASK
                        packet[2] = (renumbered shr 8).toByte()
                        packet[3] = renumbered.toByte()
                    }
                    byteArrayOf(first.toByte(), channel.toByte(), (length shr 8).toByte(), length.toByte()) + packet
                } else {
                    answers.incrementAndGet()
                    rtspMessage(first, input)
                }
                while (mode == Mode.HANG && !closed && !from.isClosed) Thread.sleep(HANG_POLL_MS)
                if (from.isClosed || to.isClosed) break
                output.write(message)
                output.flush()
            }
        } catch (_: IOException) {
            // The other side is gone or the relay dropped the connection.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            drop(from)
            drop(to)
        }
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
            if (next != '\n'.code) {
                line.write(next)
                continue
            }
            val text = line.toString(Charsets.US_ASCII.name()).trim()
            line = ByteArrayOutputStream()
            if (text.isEmpty()) break
            val (name, value) = text.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            if (name.trim().equals("Content-Length", ignoreCase = true)) contentLength = value.trim().toInt()
        }
        message.write(ByteArray(contentLength).also(input::readFully))
        return message.toByteArray()
    }

    private fun pump(from: Socket, to: Socket) = start("relay-pump") {
        val buffer = ByteArray(BUFFER_BYTES)
        try {
            val input = from.getInputStream()
            val output = to.getOutputStream()
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                // A hang holds what came in, and the connection stays open.
                while (mode == Mode.HANG && !closed && !from.isClosed) Thread.sleep(HANG_POLL_MS)
                if (from.isClosed || to.isClosed) break
                output.write(buffer, 0, read)
            }
        } catch (_: IOException) {
            // The other side is gone or the relay dropped the connection.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            drop(from)
            drop(to)
        }
    }

    private fun dropAll() = sockets.forEach(::drop)

    private fun drop(socket: Socket) {
        runCatching { socket.close() }
        sockets -= socket
    }

    companion object {
        /** A [mediaDelayMs] for connections that never get picture or sound. */
        const val NEVER = Long.MAX_VALUE / 2

        /** With [wrapSoon], the packets of a channel up to the wrap of their numbers. */
        const val WRAP_AFTER_PACKETS = 40

        private const val RTP_HEADER = 12
        private const val RTP_VERSION_2 = 0x80
        private const val SEQUENCES = 65_536
        private const val SEQUENCE_MASK = 0xFFFF

        private const val LOOPBACK = "127.0.0.1"
        private const val INTERLEAVED = '$'.code
        private const val BACKLOG = 50
        private const val BUFFER_BYTES = 16 * 1024
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val HANG_POLL_MS = 20L
        private const val CLOSE_TIMEOUT_MS = 10_000L
    }
}
