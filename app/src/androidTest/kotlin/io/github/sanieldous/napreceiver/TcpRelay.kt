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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
 * [silence] plays a camera that is not there at all (issue #116): new connects get no answer, as
 * at an address that swallows the packets, and the connections it has pass nothing on, as in a
 * hang. The relay stops taking connections and fills the queue of its port with connections of its
 * own, until the kernel drops every further connect without a word (as [SilentPort]); [pass] takes
 * them out again, and the port answers at once.
 *
 * With [wrapSoon], the relay renumbers the RTP packets of each channel so that their sequence
 * numbers wrap from 65535 to 0 after [packetsToWrap] packets (issue #140): a camera that
 * reaches the wrap within seconds instead of minutes. The first packet of each channel is then
 * numbered 65536 - [packetsToWrap].
 *
 * Without [video], it drops the video
 * and passes the sound: a camera whose picture died while its sound lives. Without [audio], the
 * other way round: a camera whose microphone died while its picture goes on (scenario 8). [videoKeyFramesOnly]
 * plays a camera at a low frame rate. The video packets it passes are numbered without the gaps.
 *
 * With [videoTimesFallBackAfterMs], the relay plays what Media3 1.11.1 makes of the video 13 h 15 min
 * 22 s into a connection (issue #150): that long after the first picture or sound of a connection,
 * from the next video frame on, it moves the RTP timestamps of the video back to 1 s after the
 * first one of the connection. Media3 counts the time of a sample from the first timestamp, so the
 * times of the video fall back to the start of the connection while the sound runs on, as they do
 * when the 32-bit distance wraps; only the frames are seconds late instead of hours, both far beyond
 * what the video renderer drops. The video is the track with a dynamic payload type: at the test
 * camera's `/cam`, H.264 beside G.711 (payload type 8).
 *
 * With [recording], it keeps the RTSP messages of both sides ([rtsp]), as the server sees the
 * requests of the app: which tracks a session sets up (scenario 3). [listenPort] puts the relay on
 * a fixed port of the phone instead of a free one, for a camera whose address changes and whose
 * port stays (scenario 18). With [countingPackets] and without filtering, it counts the RTP
 * packets it passed on ([audioPackets]); only IdlePhoneE2eTest asks for that.
 */
class TcpRelay(
    private val upstreamHost: String,
    private val upstreamPort: Int,
    media: Boolean = true,
    mediaDelayMs: Long = 0,
    filtering: Boolean = false,
    private val recording: Boolean = false,
    listenPort: Int = 0,
    private val countingPackets: Boolean = false,
) : AutoCloseable {

    /** One RTSP message the relay passed on: of [connection], the n-th one it took, counted from 1. */
    data class RtspMessage(val connection: Int, val fromApp: Boolean, val text: String) {
        /** For a request, its method; empty for an answer. */
        val method: String get() = if (fromApp) text.substringBefore(' ') else ""

        /** For a request, the address it names. */
        val uri: String get() = text.substringBefore("\r\n").split(' ').getOrElse(1) { "" }
    }

    /** With [recording]: every RTSP message of both sides, in the order each side sent them. */
    val rtsp = CopyOnWriteArrayList<RtspMessage>()

    /** With [recording]: the connections that are over, whoever ended them. */
    val closedConnections = CopyOnWriteArraySet<Int>()

    /** With [recording]: the connections the app closed (end of its stream), and those the camera closed. */
    val closedByApp = CopyOnWriteArraySet<Int>()
    val closedByCamera = CopyOnWriteArraySet<Int>()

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
     * Whether the video of the camera reaches the app; without it the sound goes on alone, a camera
     * whose picture died. The video is the track with a dynamic payload type, see the class. Needs
     * [filtering].
     */
    @Volatile
    var video: Boolean = true
        set(value) {
            check(filtering) { "a relay without filtering cannot drop the video" }
            field = value
        }

    /**
     * Whether the sound of the camera reaches the app; without it the picture goes on alone, a
     * camera whose microphone died in a running session (scenario 8). The sound is the track with a
     * static payload type: at the test camera's `/cam`, G.711 (payload type 8). Its RTCP passes, as
     * a camera's reports go on. Needs [filtering].
     */
    @Volatile
    var audio: Boolean = true
        set(value) {
            check(filtering) { "a relay without filtering cannot drop the sound" }
            field = value
        }

    /**
     * Review of #309: the sound is the payload type that the camera's session description names
     * for its `m=audio`, also a dynamic one (L16 at 8 kHz, Opus), instead of the static one alone.
     * Set before the connection. Needs [filtering].
     */
    @Volatile
    var soundByDescription: Boolean = false
        set(value) {
            check(filtering) { "a relay without filtering cannot tell the sound" }
            field = value
        }

    /**
     * How long after it was opened a connection drops its video: a camera whose first key frame
     * comes late, while its sound flows from the start (issue #179). A connection takes the value
     * it finds when it opens. Needs [filtering].
     */
    @Volatile
    var videoDelayMs: Long = 0
        set(value) {
            check(filtering) { "a relay without filtering cannot hold back the video" }
            field = value
        }

    /**
     * How long after it was opened a connection drops the key frames of its video (H.264 IDR, with
     * the parameter sets) and passes the frames between them: a camera whose first key frame comes
     * late, while its picture's packets flow from the start with its sound. Media3 counts the
     * picture's time from its first packet, so, unlike with [videoDelayMs], the picture's times
     * agree with the sound's when it joins (issue #280); it drops the frames before the first key
     * frame itself. A connection takes the value it finds when it opens. Needs [filtering].
     */
    @Volatile
    var keyFrameDelayMs: Long = 0
        set(value) {
            check(filtering) { "a relay without filtering cannot hold back key frames" }
            field = value
        }

    /**
     * With [filtering]: when the latest connection passed its first RTP packet of sound to the app,
     * in [SystemClock.elapsedRealtime]; 0 before. The beginning of the sound's time in the player,
     * so that a test can tell how far behind the camera the sound plays (N3).
     */
    @Volatile
    var firstSoundAtMs: Long = 0
        private set

    /**
     * Passes only the key frames of the video (H.264 IDR, with the parameter sets) and drops the
     * frames between them: a camera at a low frame rate, one frame per key frame interval (2 s at
     * the test camera). Needs [filtering].
     */
    @Volatile
    var videoKeyFramesOnly: Boolean = false
        set(value) {
            check(filtering) { "a relay without filtering cannot drop frames" }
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

    /**
     * Issue #301: the most bytes a second the relay passes from the camera to the app, 0 for no
     * limit: a link that carries less than the camera sends. What it cannot pass waits in the
     * camera's queue, as the relay then reads no more than it passes. Needs [filtering].
     */
    @Volatile
    var cameraBytesPerSecond: Long = 0
        set(value) {
            check(filtering) { "a relay without filtering cannot limit its rate" }
            field = value
        }

    /** Issue #301: the bytes passed from the camera to the app with [filtering], over all connections. */
    val bytesToApp = AtomicLong()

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
     * When each connect of the app was taken, in [SystemClock.elapsedRealtime]: also those [cut]
     * ends at once, never the relay's own of [silence].
     */
    val acceptedAtMs = CopyOnWriteArrayList<Long>()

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

    /** With [wrapSoon], the packets of a channel up to the wrap of their numbers; taken as [wrapSoon] is. */
    @Volatile
    var packetsToWrap: Int = WRAP_AFTER_PACKETS

    /**
     * How long after the first picture or sound of a connection the times of its video fall back to
     * its start; see the class. A connection takes the value it finds when it opens; [NEVER] for no
     * fall-back. Needs [filtering].
     */
    @Volatile
    var videoTimesFallBackAfterMs: Long = NEVER
        set(value) {
            check(filtering) { "a relay without filtering cannot move timestamps" }
            field = value
        }

    /** The connections whose video times fell back, and when the last one did, in [SystemClock.elapsedRealtime]. */
    val videoTimesFellBack = AtomicInteger()

    @Volatile
    var videoTimesFellBackAtMs: Long = 0
        private set

    private val filtering = filtering || !media || mediaDelayMs > 0 || recording

    private enum class Mode { PASS, CUT, HANG, SILENT }

    // Not getLoopbackAddress(): on Android that is ::1, and the address of the app is 127.0.0.1.
    // Taking connections looks at the mode between short waits, so that a silence stops it.
    private val server = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName(LOOPBACK), listenPort), BACKLOG)
        soTimeout = ACCEPT_POLL_MS
    }
    private val sockets = CopyOnWriteArraySet<Socket>()
    private val threads = CopyOnWriteArraySet<Thread>()

    /** The relay's own connections that fill the queue of its port during a [silence]. */
    private val fillers = CopyOnWriteArraySet<Socket>()

    /** Their ports, by which the relay knows them when it takes them out of the queue. */
    private val fillerPorts = CopyOnWriteArraySet<Int>()

    /** The thread that takes connections is not taking any; see [silence]. */
    @Volatile
    private var acceptIdle = false

    @Volatile
    private var mode = Mode.PASS

    @Volatile
    private var closed = false

    /** The port on the phone that leads to the camera. */
    val port: Int = server.localPort

    /**
     * With [countingPackets] and without filtering: the RTP packets of the sound and of the picture
     * the camera sent the app, and when the last packet of the sound was, in
     * [SystemClock.elapsedRealtime]. They are counted on the side, after each piece was passed on as
     * it came, so the bytes go through with the same timing as without counting. Tests that watch
     * the sound tell by them whether a gap came with the camera's data or behind it, in the app.
     * Should the counting fail, it stops for that connection and [countingFailed] says so; the
     * relay goes on.
     */
    val audioPackets = AtomicInteger()
    val videoPackets = AtomicInteger()

    /** With [countingPackets]: the counting of a connection failed, so the counts above are short. */
    @Volatile
    var countingFailed: Boolean = false
        private set

    @Volatile
    var lastAudioPacketAtMs: Long = 0
        private set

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

    /**
     * From now on a connect gets no answer, and the connections there are pass nothing on, until
     * [pass]. Returns once a connect of its own got no answer; false if the kernel never dropped
     * one, and then a test that needs the silence cannot run.
     */
    fun silence(): Boolean {
        switchTo(Mode.SILENT)
        val deadline = SystemClock.elapsedRealtime() + CLOSE_TIMEOUT_MS
        while (!acceptIdle && SystemClock.elapsedRealtime() < deadline) Thread.sleep(HANG_POLL_MS)
        return (1..MAX_FILLERS).any {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(LOOPBACK, port), FILL_PROBE_MS)
                fillerPorts += socket.localPort
                fillers += socket
                false
            } catch (_: SocketTimeoutException) {
                socket.close()
                true
            } catch (_: IOException) {
                socket.close()
                false
            }
        }
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        dropFillers()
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
        // What a hang or a silence held is stale; the relay's own connections leave the queue.
        // A hang that goes silent keeps holding them: a camera that stalled and then went away.
        val stillHeld = before == Mode.HANG && next == Mode.SILENT
        if (next == Mode.CUT || ((before == Mode.HANG || before == Mode.SILENT) && !stillHeld)) dropAll()
        if (before == Mode.SILENT && next != Mode.SILENT) dropFillers()
    }

    /** The relay's own connections end; their other ends in the queue are taken and closed by [accept]. */
    private fun dropFillers() {
        fillers.forEach { runCatching { it.close() } }
        fillers.clear()
    }

    private fun accept() {
        while (!closed) {
            if (mode == Mode.SILENT) {
                acceptIdle = true
                Thread.sleep(HANG_POLL_MS)
                continue
            }
            acceptIdle = false
            val client = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                return
            }
            if (fillerPorts.remove(client.port)) {
                runCatching { client.close() }
                continue
            }
            acceptedAtMs += SystemClock.elapsedRealtime()
            // Taken while a silence began: as if it had not come through.
            if (mode == Mode.SILENT) {
                runCatching { client.close() }
                continue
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
        val connection = openedConnections.incrementAndGet()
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
        if (recording) pumpRequests(client, upstream, connection) else pump(client, upstream)
        val counter = if (countingPackets) PacketCounter() else null
        if (filtering) pumpFiltered(upstream, client, connection) else pump(upstream, client, counter)
    }

    /**
     * With [recording]: passes on what the app sends, as [pump] does, and keeps its RTSP requests.
     * The app interleaves RTCP reports of its own into the connection (RFC 2326, 10.12); they pass.
     */
    private fun pumpRequests(from: Socket, to: Socket, connection: Int) = start("relay-pump") {
        try {
            val input = DataInputStream(BufferedInputStream(from.getInputStream()))
            val output = to.getOutputStream()
            while (true) {
                val first = input.read()
                if (first < 0) {
                    closedByApp += connection
                    break
                }
                val message = if (first == INTERLEAVED) {
                    val channel = input.readUnsignedByte()
                    val length = input.readUnsignedShort()
                    byteArrayOf(first.toByte(), channel.toByte(), (length shr 8).toByte(), length.toByte()) +
                        ByteArray(length).also(input::readFully)
                } else {
                    rtspMessage(first, input).also { rtsp += RtspMessage(connection, fromApp = true, it.toString(Charsets.UTF_8)) }
                }
                while (holding() && !closed && !from.isClosed) Thread.sleep(HANG_POLL_MS)
                if (from.isClosed || to.isClosed) break
                output.write(message)
                output.flush()
            }
        } catch (_: IOException) {
            // The other side is gone or the relay dropped the connection.
        } catch (_: RuntimeException) {
            // Something that is no RTSP: the connection is dropped, the test process lives on.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            closedConnections += connection
            drop(from)
            drop(to)
        }
    }

    /**
     * Passes the RTSP messages of the camera on, and its interleaved frames only while [media] is
     * on and [mediaDelayMs] since the connection was opened have passed; the others are dropped.
     */
    private fun pumpFiltered(from: Socket, to: Socket, connection: Int) = start("relay-pump") {
        val openedAt = System.currentTimeMillis()
        val delayMs = mediaDelayMs
        val lifetimeMs = mediaLifetimeMs
        val fallBackAfterMs = videoTimesFallBackAfterMs
        val videoLateMs = videoDelayMs
        val keyFramesLateMs = keyFrameDelayMs
        var keyFramesHeld = keyFramesLateMs > 0
        // The RTP timestamp of the video packet before, to see where a picture (access unit) begins.
        var heldVideoTimestamp = -1L
        var soundPassed = false
        // The video's first timestamp and the one of its last packet, and what is taken off once its times fell back.
        var videoFirstTimestamp = -1L
        var videoLastTimestamp = -1L
        var videoTimestampShift = -1L
        // Per channel: what is added to the camera's sequence numbers, modulo 2^16.
        val wrapOffsets = if (wrapSoon) HashMap<Int, Int>() else null
        val toWrap = packetsToWrap
        var firstMediaAt = 0L
        // Video packets dropped so far; the ones passed on are numbered without the gap, as a
        // camera that sends fewer would number them.
        var droppedVideo = 0
        // Issue #301: the rate this connection is held to, since when, and what it passed since.
        var limitedRate = 0L
        var limitedSinceMs = 0L
        var limitedBytes = 0L
        // Review of #309: the payload type of the sound as the session description names it, or -1.
        var soundType = -1
        try {
            val input = DataInputStream(BufferedInputStream(from.getInputStream()))
            val output = to.getOutputStream()
            while (true) {
                val first = input.read()
                if (first < 0) {
                    if (recording) closedByCamera += connection
                    break
                }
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
                    val payloadType = if (rtp && length >= RTP_HEADER) packet[1].toInt() and 0x7F else -1
                    val isVideo = payloadType >= DYNAMIC_PAYLOAD_TYPES && payloadType != soundType
                    if (rtp && length >= RTP_HEADER && !isVideo && !audio) {
                        withheldFrames.incrementAndGet()
                        continue
                    }
                    val videoHeld = videoLateMs > 0 && System.currentTimeMillis() - openedAt < videoLateMs
                    // The hold ends at the first packet of a picture (its RTP timestamp differs from
                    // the packet before), never inside one: the test cameras send several slices per
                    // picture (-tune zerolatency), and a key frame without its first slice would pass.
                    if (isVideo && keyFramesHeld) {
                        val timestamp = readTimestamp(packet)
                        val newPicture = heldVideoTimestamp >= 0 && timestamp != heldVideoTimestamp
                        heldVideoTimestamp = timestamp
                        if (newPicture && System.currentTimeMillis() - openedAt >= keyFramesLateMs) keyFramesHeld = false
                    }
                    val keyFrameHeld = isVideo && keyFramesHeld && !betweenKeyFrames(packet)
                    if (isVideo && (!video || videoHeld || keyFrameHeld || (videoKeyFramesOnly && betweenKeyFrames(packet)))) {
                        withheldFrames.incrementAndGet()
                        droppedVideo++
                        continue
                    }
                    if (isVideo && droppedVideo > 0) {
                        val sequence = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
                        val renumbered = (sequence - droppedVideo) and SEQUENCE_MASK
                        packet[2] = (renumbered shr 8).toByte()
                        packet[3] = renumbered.toByte()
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
                        val offset = wrapOffsets.getOrPut(channel) { (SEQUENCES - toWrap - sequence) and SEQUENCE_MASK }
                        val renumbered = (sequence + offset) and SEQUENCE_MASK
                        packet[2] = (renumbered shr 8).toByte()
                        packet[3] = renumbered.toByte()
                    }
                    if (rtp && fallBackAfterMs < NEVER && length >= RTP_HEADER && (packet[1].toInt() and 0x7F) >= DYNAMIC_PAYLOAD_TYPES) {
                        val timestamp = readTimestamp(packet)
                        if (videoFirstTimestamp < 0) videoFirstTimestamp = timestamp
                        // At the first packet of a frame once the time is up, never inside a frame.
                        if (videoTimestampShift < 0 && now - firstMediaAt >= fallBackAfterMs && timestamp != videoLastTimestamp) {
                            videoTimestampShift = (timestamp - videoFirstTimestamp - VIDEO_TICKS_PER_SECOND) and TIMESTAMP_MASK
                            videoTimesFellBackAtMs = SystemClock.elapsedRealtime()
                            videoTimesFellBack.incrementAndGet()
                        }
                        videoLastTimestamp = timestamp
                        if (videoTimestampShift >= 0) writeTimestamp(packet, (timestamp - videoTimestampShift) and TIMESTAMP_MASK)
                    }
                    if (rtp && length >= RTP_HEADER && !isVideo && !soundPassed) {
                        soundPassed = true
                        firstSoundAtMs = SystemClock.elapsedRealtime()
                    }
                    byteArrayOf(first.toByte(), channel.toByte(), (length shr 8).toByte(), length.toByte()) + packet
                } else {
                    answers.incrementAndGet()
                    rtspMessage(first, input).also {
                        if (recording) rtsp += RtspMessage(connection, fromApp = false, it.toString(Charsets.UTF_8))
                        if (soundByDescription) {
                            SOUND_MEDIA.find(it.toString(Charsets.UTF_8))?.let { media -> soundType = media.groupValues[1].toInt() }
                        }
                    }
                }
                while (holding() && !closed && !from.isClosed) Thread.sleep(HANG_POLL_MS)
                // Issue #301: at most the rate, counted from when it was set; the bytes wait meanwhile.
                val rate = cameraBytesPerSecond
                if (rate > 0) {
                    if (rate != limitedRate) {
                        limitedRate = rate
                        limitedSinceMs = SystemClock.elapsedRealtime()
                        limitedBytes = 0
                    }
                    limitedBytes += message.size
                    val dueMs = limitedSinceMs + limitedBytes * 1_000 / rate
                    while (SystemClock.elapsedRealtime() < dueMs && !closed && !from.isClosed) {
                        Thread.sleep(minOf(HANG_POLL_MS, dueMs - SystemClock.elapsedRealtime()).coerceAtLeast(1))
                    }
                } else {
                    limitedRate = 0
                }
                if (from.isClosed || to.isClosed) break
                output.write(message)
                output.flush()
                bytesToApp.addAndGet(message.size.toLong())
            }
        } catch (_: IOException) {
            // The other side is gone or the relay dropped the connection.
        } catch (_: RuntimeException) {
            // Something that is no RTSP: the connection is dropped, the test process lives on.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            if (recording) closedConnections += connection
            drop(from)
            drop(to)
        }
    }

    /**
     * Whether an H.264 packet (RFC 6184) carries a frame that is no key frame: a slice of a non-IDR
     * picture, alone, as a fragment, or in an aggregate (STAP-A, which the test camera uses for the
     * small slices of `-tune zerolatency`). Parameter sets and IDR slices pass.
     */
    private fun betweenKeyFrames(packet: ByteArray): Boolean {
        var offset = RTP_HEADER + 4 * (packet[0].toInt() and 0x0F)
        if ((packet[0].toInt() and RTP_EXTENSION) != 0 && packet.size >= offset + 4) {
            offset += 4 + 4 * (((packet[offset + 2].toInt() and 0xFF) shl 8) or (packet[offset + 3].toInt() and 0xFF))
        }
        if (packet.size <= offset) return false
        var type = packet[offset].toInt() and NAL_TYPE
        if (type == NAL_STAP_A) {
            var unit = offset + 1
            while (unit + 2 < packet.size) {
                val size = ((packet[unit].toInt() and 0xFF) shl 8) or (packet[unit + 1].toInt() and 0xFF)
                if ((packet[unit + 2].toInt() and NAL_TYPE) == NAL_NON_IDR_SLICE) return true
                unit += 2 + size
            }
            return false
        }
        if (type == NAL_FU_A && packet.size > offset + 1) type = packet[offset + 1].toInt() and NAL_TYPE
        return type == NAL_NON_IDR_SLICE
    }

    private fun readTimestamp(packet: ByteArray): Long =
        (4..7).fold(0L) { value, index -> (value shl 8) or (packet[index].toLong() and 0xFF) }

    private fun writeTimestamp(packet: ByteArray, timestamp: Long) {
        for (index in 4..7) packet[index] = (timestamp shr (8 * (7 - index))).toByte()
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

    private fun pump(from: Socket, to: Socket, counter: PacketCounter? = null) = start("relay-pump") {
        val buffer = ByteArray(BUFFER_BYTES)
        var counterBroken = false
        try {
            val input = from.getInputStream()
            val output = to.getOutputStream()
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                // A hang holds what came in, and the connection stays open.
                while (holding() && !closed && !from.isClosed) Thread.sleep(HANG_POLL_MS)
                if (from.isClosed || to.isClosed) break
                output.write(buffer, 0, read)
                // Only counts: whatever it throws ends the counting, never the pump's thread, whose
                // uncaught exception would end the whole instrumentation process.
                if (counter != null && !counterBroken) {
                    runCatching { counter.take(buffer, read) }.onFailure {
                        counterBroken = true
                        countingFailed = true
                    }
                }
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

    /**
     * Follows the stream of the camera as it was passed on and counts its RTP packets (RFC 2326,
     * 10.12): an interleaved frame is `$`, the channel, two bytes of length and the packet; anything
     * else is an RTSP answer, whose head ends with an empty line and whose body has the length its
     * Content-Length says. Only reads; one per connection, on its pump's thread.
     */
    private inner class PacketCounter {
        private var state = START
        private var channel = 0
        private var remaining = 0
        private var packetByte = 0
        private var payloadType = -1
        private val head = StringBuilder()

        fun take(bytes: ByteArray, count: Int) {
            for (i in 0 until count) step(bytes[i].toInt() and 0xFF)
        }

        private fun step(b: Int) {
            when (state) {
                START -> if (b == INTERLEAVED) {
                    state = CHANNEL
                } else {
                    head.setLength(0)
                    head.append(b.toChar())
                    state = RTSP_HEAD
                }
                CHANNEL -> {
                    channel = b
                    state = LENGTH_HIGH
                }
                LENGTH_HIGH -> {
                    remaining = b shl 8
                    state = LENGTH_LOW
                }
                LENGTH_LOW -> {
                    remaining = remaining or b
                    packetByte = 0
                    payloadType = -1
                    state = if (remaining == 0) START else PACKET
                }
                PACKET -> {
                    if (packetByte == 1) payloadType = b and 0x7F
                    packetByte++
                    remaining--
                    if (remaining == 0) {
                        packetDone()
                        state = START
                    }
                }
                RTSP_HEAD -> {
                    head.append(b.toChar())
                    // No answer has a head this long: lost in the stream, it waits for the next frame.
                    if (head.length > MAX_RTSP_HEAD) {
                        state = START
                    } else if (head.endsWith("\r\n\r\n")) {
                        remaining = CONTENT_LENGTH.find(head)?.groupValues?.get(1)?.toInt() ?: 0
                        state = if (remaining == 0) START else RTSP_BODY
                    }
                }
                RTSP_BODY -> if (--remaining == 0) state = START
            }
        }

        private fun packetDone() {
            // RTP on the even channels; the video has a dynamic payload type, the sound (G.711) not.
            if (channel % 2 != 0 || packetByte < RTP_HEADER || payloadType < 0) return
            if (payloadType >= DYNAMIC_PAYLOAD_TYPES) {
                videoPackets.incrementAndGet()
            } else {
                audioPackets.incrementAndGet()
                lastAudioPacketAtMs = SystemClock.elapsedRealtime()
            }
        }
    }

    /** A hang or a silence: the connections there are pass nothing on. */
    private fun holding(): Boolean = mode == Mode.HANG || mode == Mode.SILENT

    private fun dropAll() = sockets.forEach(::drop)

    private fun drop(socket: Socket) {
        runCatching { socket.close() }
        sockets -= socket
    }

    companion object {
        /** A [mediaDelayMs] for connections that never get picture or sound. */
        const val NEVER = Long.MAX_VALUE / 2

        /** The [packetsToWrap] unless a test sets others. */
        const val WRAP_AFTER_PACKETS = 40

        /** The number of a channel's first packet with [wrapSoon] and [packetsToWrap] packets up to the wrap. */
        fun firstNumber(packetsToWrap: Int): Int = SEQUENCES - packetsToWrap

        private const val RTP_HEADER = 12
        private const val RTP_VERSION_2 = 0x80
        private const val SEQUENCES = 65_536
        private const val SEQUENCE_MASK = 0xFFFF
        private const val DYNAMIC_PAYLOAD_TYPES = 96

        /** The first payload type of the sound in a session description. */
        private val SOUND_MEDIA = Regex("""(?m)^m=audio \d+ \S+ (\d+)""")

        /** The states of [PacketCounter]. */
        private const val START = 0
        private const val CHANNEL = 1
        private const val LENGTH_HIGH = 2
        private const val LENGTH_LOW = 3
        private const val PACKET = 4
        private const val RTSP_HEAD = 5
        private const val RTSP_BODY = 6
        private const val MAX_RTSP_HEAD = 16_384
        private val CONTENT_LENGTH = Regex("(?i)content-length:\\s*(\\d+)")
        private const val RTP_EXTENSION = 0x10
        private const val NAL_TYPE = 0x1F
        private const val NAL_NON_IDR_SLICE = 1
        private const val NAL_FU_A = 28
        private const val NAL_STAP_A = 24
        private const val TIMESTAMP_MASK = 0xFFFF_FFFFL
        private const val VIDEO_TICKS_PER_SECOND = 90_000L

        private const val LOOPBACK = "127.0.0.1"
        private const val INTERLEAVED = '$'.code
        private const val BACKLOG = 50
        private const val BUFFER_BYTES = 16 * 1024

        /** Far more than any RTSP body of the test camera, a session description of a few hundred bytes. */
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val HANG_POLL_MS = 20L
        private const val CLOSE_TIMEOUT_MS = 10_000L
        private const val ACCEPT_POLL_MS = 50
        private const val FILL_PROBE_MS = 1_000
        private const val MAX_FILLERS = BACKLOG + 20
    }
}
