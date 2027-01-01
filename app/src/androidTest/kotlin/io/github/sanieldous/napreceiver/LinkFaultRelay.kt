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
import java.util.ArrayDeque
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Block 4 of the big run, "network faults": a link between the app and the test camera with the
 * faults of a poor or broken network on the camera→phone leg, played from inside the app's process
 * like [TcpRelay] (spec 13.1, "Störschicht"). `tc netem` on the runner cannot be reached from an
 * instrumented test, and it would shape the emulator's whole network, the test's own connections
 * to the ear and to adb included; the relay shapes only the camera's connection, and the test
 * switches it at the moment it chooses.
 *
 * RTSP runs over TCP with interleaved RTP (spec, decision 5). On TCP nothing is lost or reordered
 * on the way: a lost IP packet is sent again, and everything behind it waits. So the faults are
 * played as what reaches the app's socket:
 * - [Quality.tcpLossPercent], packet loss as TCP shows it: each message of the camera (an
 *   interleaved RTP or RTCP frame, or an RTSP answer) is lost with that chance and comes after a
 *   retransmission timeout, 200 ms (Linux's shortest), doubled for each further loss of the same
 *   message; whatever follows waits behind it (head-of-line blocking). Pessimistic on purpose: every
 *   loss is a tail loss that waits for the timeout, none is repaired by a fast retransmit.
 * - [Quality.dropRtpPercent], packet loss as RTP shows it: the RTP packet is gone. Over TCP that
 *   happens where a sender drops what it cannot send in time (a camera or an RTSP server whose send
 *   queue is full, as MediaMTX's `writeQueueSize`), and it is what loss looks like to the player's
 *   RTP readers, with gaps in the sequence numbers.
 * - [Quality.delayMs] and [Quality.jitterMs]: every message comes that long later, the jitter a
 *   random share of it per message, in order (TCP keeps the order, so a late message holds back the
 *   ones behind it).
 * - [Quality.reorderPercent]: an RTP packet changes place with the next packet of its channel. TCP
 *   itself never reorders; a sender does, one that feeds RTP it received over UDP into the RTSP
 *   connection (a recorder or a proxy in front of the camera). Media3's reordering queue must cope.
 * - [Quality.bytesPerSecond]: the link carries no more than this. What the camera sends beyond it
 *   waits in the relay, up to [QUEUE_LIMIT_BYTES] (about what the socket buffers of both ends hold),
 *   and then the relay stops reading, so that the camera's own send queue fills, as on a real link.
 *
 * [freeze] stalls the link: nothing passes in either direction, and with `blockConnects` a new
 * connect gets no answer (the queue of the port is filled, as in [TcpRelay.silence]). [thaw] lets
 * through what was held, as TCP does once the link is back; what the camera closed meanwhile is
 * closed then. [halfOpen] kills the connections there are without a word (no FIN, no RST: a camera
 * that restarted, a router that lost its state) and lets new ones pass. [reset] ends them with a
 * TCP reset (RST) towards the app, as a camera does that drops its sessions.
 *
 * The relay keeps what reached the app: when each audio packet was written to the app's socket
 * ([longestAudioGapMs]) and how long it waited in the relay ([longestDelayMs]). The sound is the
 * track with a static payload type: at the test camera's `/cam`, G.711 (payload type 8).
 *
 * [close] ends every socket and thread and waits for them.
 */
class LinkFaultRelay(
    private val upstreamHost: String,
    private val upstreamPort: Int,
    seed: Long = SEED,
) : AutoCloseable {

    /** The faults of the camera→phone direction while the link passes; see the class. */
    data class Quality(
        val tcpLossPercent: Double = 0.0,
        val dropRtpPercent: Double = 0.0,
        val delayMs: Long = 0,
        val jitterMs: Long = 0,
        val reorderPercent: Double = 0.0,
        /** 0: no cap. */
        val bytesPerSecond: Long = 0,
    )

    /** The faults from now on; each message takes the value it finds when it arrives. */
    @Volatile
    var quality = Quality()

    /** The connections of the app the relay took and led on to the camera. */
    val openedConnections = AtomicInteger()

    /** When each connection of the app was taken, in [SystemClock.elapsedRealtime]. */
    val openedAtMs = CopyOnWriteArrayList<Long>()

    /** What the camera sent, in bytes, as read from its connections. */
    val bytesFromCamera = AtomicLong()

    /** RTP packets dropped, messages that waited for a retransmission, RTP packets moved. */
    val droppedPackets = AtomicInteger()
    val retransmissions = AtomicInteger()
    val reorderedPackets = AtomicInteger()

    /** When each audio packet reached the app's socket, in [SystemClock.elapsedRealtime]. */
    private val audioWrittenAtMs = CopyOnWriteArrayList<Long>()

    /**
     * Issue #301: the watchdog counts the outage "no data" from the last bytes that reached the
     * app's socket, of any kind and on any connection. When bytes were last written, and the
     * pauses of [DATA_GAP_MS] or more between writes ([dataSilentForMs]).
     */
    @Volatile
    private var lastDataWrittenAtMs = SystemClock.elapsedRealtime()
    private val dataGaps = CopyOnWriteArrayList<LongArray>()

    /** Per audio packet written: when, and how long it waited in the relay. */
    private val delays = CopyOnWriteArrayList<LongArray>()

    private val random = Random(seed)

    @Volatile
    private var frozen = false

    @Volatile
    private var blockingConnects = false

    @Volatile
    private var acceptIdle = false

    @Volatile
    private var closed = false

    // Not getLoopbackAddress(): on Android that is ::1, and the address of the app is 127.0.0.1.
    private val server = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName(LOOPBACK), 0), BACKLOG)
        soTimeout = ACCEPT_POLL_MS
    }
    private val links = CopyOnWriteArraySet<Link>()
    private val threads = CopyOnWriteArraySet<Thread>()
    private val fillers = CopyOnWriteArraySet<Socket>()
    private val fillerPorts = CopyOnWriteArraySet<Int>()

    /** The port on the phone that leads to the camera. */
    val port: Int = server.localPort

    init {
        start("link-accept") { accept() }
    }

    /** [url] of the camera, led through the relay. */
    fun route(url: String): String = url.replaceFirst("@$upstreamHost:$upstreamPort/", "@$LOOPBACK:$port/")
        .also { check(it != url) { "the address of the test camera is not understood" } }

    /**
     * The link stalls: from now on nothing passes in either direction. With [blockConnects], a new
     * connect gets no answer either; that takes about a second to set up (the queue of the port is
     * filled), after the data already stopped. Returns false if the kernel never dropped a connect,
     * and then a test that needs it cannot run.
     */
    fun freeze(blockConnects: Boolean): Boolean {
        frozen = true
        if (!blockConnects) return true
        blockingConnects = true
        val deadline = SystemClock.elapsedRealtime() + CLOSE_TIMEOUT_MS
        while (!acceptIdle && SystemClock.elapsedRealtime() < deadline) Thread.sleep(POLL_MS)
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

    /** The link is back: what was held passes now, and new connects are answered. */
    fun thaw() {
        frozen = false
        blockingConnects = false
        fillers.forEach { runCatching { it.close() } }
        fillers.clear()
    }

    /** The connections there are die without a word and stay open; new ones pass. */
    fun halfOpen() {
        links.forEach { it.dead = true }
    }

    /** The connections there are end with a TCP reset towards the app; new ones pass. */
    fun reset() {
        links.forEach { link ->
            link.dead = true
            runCatching {
                link.client.setSoLinger(true, 0)
                link.client.close()
            }
            runCatching { link.upstream.close() }
        }
    }

    /**
     * The longest time between two audio packets written to the app, among those written from
     * [fromMs] to [toMs]; the first one counts from [fromMs]. Without any, the whole span.
     */
    fun longestAudioGapMs(fromMs: Long, toMs: Long): Long {
        var last = fromMs
        var longest = 0L
        for (at in audioWrittenAtMs) {
            if (at < fromMs) continue
            if (at > toMs) break
            longest = maxOf(longest, at - last)
            last = at
        }
        return maxOf(longest, toMs - last)
    }

    /**
     * How long no byte had reached the app at [atMs] (issue #301, the clock of "no data"); pauses
     * shorter than [DATA_GAP_MS] count as none.
     */
    fun dataSilentForMs(atMs: Long): Long = synchronized(dataGaps) {
        if (atMs >= lastDataWrittenAtMs) return atMs - lastDataWrittenAtMs
        dataGaps.firstOrNull { atMs >= it[0] && atMs < it[1] }?.let { atMs - it[0] } ?: 0
    }

    /** The pauses in the bytes to the app of [ms] or more that overlap [fromMs] to [toMs], the open one included, as from and to. */
    fun dataGapsOver(ms: Long, fromMs: Long, toMs: Long): List<LongArray> = synchronized(dataGaps) {
        (dataGaps + longArrayOf(lastDataWrittenAtMs, maxOf(lastDataWrittenAtMs, toMs)))
            .filter { it[1] - it[0] > ms && it[1] >= fromMs && it[0] <= toMs }
    }

    /** How long the audio packets written from [fromMs] to [toMs] waited in the relay, at most. */
    fun longestDelayMs(fromMs: Long, toMs: Long): Long =
        delays.filter { it[0] in fromMs..toMs }.maxOfOrNull { it[1] } ?: 0

    /** The bytes per second the camera sent over [ms] from now; blocks for that long. */
    fun measureBytesPerSecond(ms: Long): Long {
        val before = bytesFromCamera.get()
        SystemClock.sleep(ms)
        return (bytesFromCamera.get() - before) * 1_000 / ms
    }

    override fun close() {
        closed = true
        frozen = false
        runCatching { server.close() }
        fillers.forEach { runCatching { it.close() } }
        links.forEach { it.drop() }
        val deadline = System.currentTimeMillis() + CLOSE_TIMEOUT_MS
        threads.forEach { it.join(maxOf(1, deadline - System.currentTimeMillis())) }
        val alive = threads.filter { it.isAlive }.map { it.name }
        check(alive.isEmpty()) { "relay threads still running after close: $alive" }
    }

    private fun start(name: String, body: () -> Unit) {
        val started = thread(name = name, isDaemon = true, start = false) {
            try {
                body()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                threads -= Thread.currentThread()
            }
        }
        threads += started
        started.start()
    }

    private fun accept() {
        while (!closed) {
            if (blockingConnects) {
                acceptIdle = true
                Thread.sleep(POLL_MS)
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
            if (blockingConnects) {
                runCatching { client.close() }
                continue
            }
            start("link-open") { open(client) }
        }
    }

    /** One message of the camera on its way to the app. */
    private class Message(
        val bytes: ByteArray,
        val arrivedAtMs: Long,
        val deliverAtMs: Long,
        val audio: Boolean,
        val end: Boolean = false,
    )

    private inner class Link(val client: Socket, val upstream: Socket) {
        /** Half-open or reset: nothing passes any more, in either direction. */
        @Volatile
        var dead = false

        val lock = ReentrantLock()
        val changed = lock.newCondition()
        val queue = ArrayDeque<Message>()
        var queuedBytes = 0L
        var lastDeliverAtMs = 0L

        fun drop() {
            runCatching { client.close() }
            runCatching { upstream.close() }
            lock.withLock { changed.signalAll() }
            links -= this
        }
    }

    private fun open(client: Socket) {
        openedAtMs += SystemClock.elapsedRealtime()
        openedConnections.incrementAndGet()
        val upstream = Socket()
        val link = Link(client, upstream)
        links += link
        try {
            upstream.tcpNoDelay = true
            client.tcpNoDelay = true
            upstream.connect(InetSocketAddress(upstreamHost, upstreamPort), CONNECT_TIMEOUT_MS)
        } catch (_: IOException) {
            link.drop()
            return
        }
        if (closed) {
            link.drop()
            return
        }
        start("link-up") { pumpUp(link) }
        start("link-read") { readDown(link) }
        start("link-write") { writeDown(link) }
    }

    /** App to camera: passed as it comes, held while the link stalls, never passed once it is dead. */
    private fun pumpUp(link: Link) {
        val buffer = ByteArray(BUFFER_BYTES)
        try {
            val input = link.client.getInputStream()
            val output = link.upstream.getOutputStream()
            while (true) {
                val read = input.read(buffer)
                while ((frozen || link.dead) && !closed && !link.upstream.isClosed) Thread.sleep(POLL_MS)
                if (read < 0 || closed) break
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (_: IOException) {
            // The other side is gone or the relay dropped the connection.
        } finally {
            if (!link.dead) link.drop()
        }
    }

    /** Camera to app, reading: each message gets its time of delivery, or is dropped or moved. */
    private fun readDown(link: Link) {
        var heldBack: Message? = null
        var heldChannel = -1
        try {
            val input = DataInputStream(BufferedInputStream(link.upstream.getInputStream()))
            while (true) {
                val first = input.read()
                if (first < 0) break
                val now = SystemClock.elapsedRealtime()
                val q = quality
                if (first == INTERLEAVED) {
                    val channel = input.readUnsignedByte()
                    val length = input.readUnsignedShort()
                    val packet = ByteArray(length).also(input::readFully)
                    bytesFromCamera.addAndGet(4L + length)
                    if (link.dead) continue
                    val rtp = channel % 2 == 0 && length >= RTP_HEADER
                    val audio = rtp && (packet[1].toInt() and 0x7F) < DYNAMIC_PAYLOAD_TYPES
                    if (rtp && chance(q.dropRtpPercent)) {
                        droppedPackets.incrementAndGet()
                        continue
                    }
                    val bytes = byteArrayOf(first.toByte(), channel.toByte(), (length shr 8).toByte(), length.toByte()) + packet
                    // A packet moved behind the next one of its channel; never held for long.
                    val waiting = heldBack
                    if (waiting != null && (heldChannel == channel || now - waiting.arrivedAtMs > REORDER_HOLD_MS)) {
                        if (rtp && heldChannel == channel) {
                            enqueue(link, bytes, now, audio, q)
                            enqueue(link, waiting.bytes, waiting.arrivedAtMs, waiting.audio, q)
                            reorderedPackets.incrementAndGet()
                            heldBack = null
                            continue
                        }
                        enqueue(link, waiting.bytes, waiting.arrivedAtMs, waiting.audio, q)
                        heldBack = null
                    }
                    if (rtp && heldBack == null && chance(q.reorderPercent)) {
                        heldBack = Message(bytes, now, 0, audio)
                        heldChannel = channel
                        continue
                    }
                    enqueue(link, bytes, now, audio, q)
                } else {
                    val message = rtspMessage(first, input)
                    bytesFromCamera.addAndGet(message.size.toLong())
                    if (link.dead) continue
                    enqueue(link, message, now, false, q)
                }
            }
        } catch (_: IOException) {
            // The camera is gone or the relay dropped the connection.
        } catch (_: RuntimeException) {
            // Something that is no RTSP: the connection is dropped, the test process lives on.
        } finally {
            heldBack?.let { enqueue(link, it.bytes, it.arrivedAtMs, it.audio, quality) }
            // The end comes after what was sent before it, and not while the link stalls.
            link.lock.withLock {
                link.queue.addLast(Message(ByteArray(0), SystemClock.elapsedRealtime(), link.lastDeliverAtMs, audio = false, end = true))
                link.changed.signalAll()
            }
        }
    }

    private fun enqueue(link: Link, bytes: ByteArray, arrivedAtMs: Long, audio: Boolean, q: Quality) {
        var stall = 0L
        var timeout = RETRANSMISSION_TIMEOUT_MS
        while (stall < MAX_RETRANSMISSION_STALL_MS && chance(q.tcpLossPercent)) {
            stall += timeout
            timeout *= 2
        }
        if (stall > 0) retransmissions.incrementAndGet()
        val jitter = if (q.jitterMs > 0) synchronized(random) { (random.nextDouble() * q.jitterMs).toLong() } else 0L
        link.lock.withLock {
            // Backpressure: the relay stops reading, so that the camera's own queue fills.
            while (link.queuedBytes > QUEUE_LIMIT_BYTES && !closed && !link.client.isClosed) link.changed.await(POLL_MS, TimeUnit.MILLISECONDS)
            val deliverAt = maxOf(link.lastDeliverAtMs, arrivedAtMs + q.delayMs + jitter + stall)
            link.lastDeliverAtMs = deliverAt
            link.queue.addLast(Message(bytes, arrivedAtMs, deliverAt, audio))
            link.queuedBytes += bytes.size
            link.changed.signalAll()
        }
    }

    /** Camera to app, writing: at the time of delivery, while the link passes, within the cap. */
    private fun writeDown(link: Link) {
        var nextSendAtMs = 0L
        try {
            val output = link.client.getOutputStream()
            while (!closed) {
                val message = link.lock.withLock {
                    while (link.queue.isEmpty() && !closed && !link.client.isClosed) link.changed.await(POLL_MS, TimeUnit.MILLISECONDS)
                    link.queue.peekFirst()
                } ?: break
                while (!closed && !link.client.isClosed) {
                    if (frozen || link.dead) {
                        Thread.sleep(POLL_MS)
                        continue
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now >= message.deliverAtMs && now >= nextSendAtMs) break
                    Thread.sleep(1)
                }
                if (closed || link.client.isClosed) break
                if (message.end) break
                output.write(message.bytes)
                output.flush()
                val now = SystemClock.elapsedRealtime()
                synchronized(dataGaps) {
                    if (now - lastDataWrittenAtMs >= DATA_GAP_MS) dataGaps += longArrayOf(lastDataWrittenAtMs, now)
                    lastDataWrittenAtMs = maxOf(lastDataWrittenAtMs, now)
                }
                val cap = quality.bytesPerSecond
                nextSendAtMs = if (cap > 0) maxOf(now, nextSendAtMs) + message.bytes.size * 1_000L / cap else 0L
                // Kept for the sound only, a few packets a second: the lists copy themselves on each change.
                if (message.audio) {
                    audioWrittenAtMs += now
                    if (delays.size < MAX_DELAY_SAMPLES) delays += longArrayOf(now, now - message.arrivedAtMs)
                }
                link.lock.withLock {
                    link.queue.pollFirst()
                    link.queuedBytes -= message.bytes.size
                    link.changed.signalAll()
                }
            }
        } catch (_: IOException) {
            // The app is gone or the relay dropped the connection.
        } finally {
            if (!link.dead) link.drop()
        }
    }

    private fun chance(percent: Double): Boolean = percent > 0 && synchronized(random) { random.nextDouble() * 100 < percent }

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

    companion object {
        /** The seed of the faults' chances: the same faults in every run. */
        const val SEED = 264L

        /** Linux's shortest retransmission timeout. */
        const val RETRANSMISSION_TIMEOUT_MS = 200L

        /** A message waits at most this long for its retransmissions (200, 400, 800, 1600 ms ...). */
        const val MAX_RETRANSMISSION_STALL_MS = 3_000L

        /** What the link holds before the camera's own queue fills: about the socket buffers of both ends. */
        const val QUEUE_LIMIT_BYTES = 512L * 1024

        /** A packet held back to be reordered passes after this, also when no packet of its channel followed. */
        const val REORDER_HOLD_MS = 200L

        private const val RTP_HEADER = 12
        private const val DYNAMIC_PAYLOAD_TYPES = 96
        private const val LOOPBACK = "127.0.0.1"
        private const val INTERLEAVED = '$'.code
        private const val BACKLOG = 50
        private const val BUFFER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val MAX_DELAY_SAMPLES = 20_000
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val POLL_MS = 20L

        /** Shorter pauses between writes to the app are the rhythm of the camera, not a gap in the data. */
        const val DATA_GAP_MS = 200L
        private const val CLOSE_TIMEOUT_MS = 10_000L
        private const val ACCEPT_POLL_MS = 50
        private const val FILL_PROBE_MS = 1_000
        private const val MAX_FILLERS = BACKLOG + 20
    }
}
