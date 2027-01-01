package io.github.sanieldous.napreceiver.core.stream

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory

/**
 * F16: opens the RTSP connection with a time limit. Media3 connects with the default factory,
 * which has none: an address that swallows the packets keeps the connect waiting for as long as
 * the system lets it, about two minutes on Linux. The connect runs on the playback thread of the
 * player, so every stop and the next attempt wait behind it, also once the camera is back.
 * With the limit the attempt fails like any other, and the next one follows the usual waits.
 *
 * A camera stored by name may resolve to several addresses, an IPv6 and an IPv4 one for example,
 * with RTSP on only one of them. As the default factory of Android does, every address is tried in
 * the order the system gives them. The limit holds for the attempt as a whole, so that it ends
 * within the time the watchdog gives an attempt: each address gets an even share of what is left,
 * at least [MIN_ADDRESS_TIMEOUT_MS]. An address that refuses at once leaves its share to the
 * others. If none connects, the error of the last address is thrown, the others attached as
 * suppressed; a time limit that ran out is a [ConnectTimeoutException] (see [connectTimedOut]).
 *
 * N4a: every socket goes the way of the [CameraNetwork] that [network] gives for the camera's
 * host at the time of the attempt, and names are looked up that way too. If it gives none, the
 * attempt fails at once with a [NoHomeNetworkException], before anything is sent; it may also
 * throw a [VpnBlocksHomeNetworkException] itself. Each socket is checked by the way right after it
 * connected and before it is handed on ([CameraNetwork.checkConnected]); a way that went elsewhere
 * ends the attempt with a [NoHomeNetworkException]. Only an address of the phone itself (loopback)
 * is neither bound nor checked: it never leaves the phone.
 *
 * F19: the sockets count what the camera sends into the [SessionTraffic] that was set when they
 * were opened. With RTP over TCP (decision 5) picture, sound, RTCP and the RTSP answers all come
 * over this one connection, so these are exactly the bytes of the player's session, and nothing
 * else the app receives.
 *
 * Issue #140: with [guardRtp] (the default) the player reads each connection through an
 * [InterleavedRtpGuard], so that Media3 loses no packet at the wrap of the RTP sequence numbers;
 * [onRenumbered] hears of each renumbering ([RtpWrapGuard]), [onRtpInfo] of a `rtptime` in `RTP-Info`
 * that differs from the first timestamp of its channel (F5b), [onRtpInfoSummary] once per connection
 * of what it announced, [onRtpInfoFailed] once of a failure to read it. Off only for tests that show the loss.
 *
 * F4b: with [tls] (a camera addressed with `rtsps://`) the TLS handshake runs over the connection
 * once it is connected and checked for its way, within what is left of the time limit, and at
 * least [MIN_ADDRESS_TIMEOUT_MS]; nothing is sent before. Counting and guard then read the
 * decrypted stream. A TLS failure ends the attempt at once, as the way does: no other address of
 * the name is tried with a certificate that was refused.
 *
 * F1: what the player sends goes through [OneLineHeaders], on a plain and on a TLS connection, so
 * that Media3's Basic sign-in of a long `user:password` stays on one line.
 */
public class TimedSocketFactory internal constructor(
    private val connectTimeoutMs: Int,
    private val newSocket: (SessionTraffic?) -> Socket,
    private val network: (host: String?) -> CameraNetwork?,
    private val tls: CameraTls? = null,
    /** F4b: the TCP socket under the TLS; it reads the encrypted bytes and counts nothing. */
    private val plainSocket: () -> Socket = { Socket() },
    /** F4b: the guard of a TLS connection, which reads the decrypted bytes. */
    private val newGuard: () -> RtpWrapGuard? = { null },
) : SocketFactory() {

    public constructor(
        connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        guardRtp: Boolean = true,
        onRenumbered: (channel: Int, from: Int, to: Int, firstPacket: Boolean) -> Unit = { _, _, _, _ -> },
        onRtpInfo: (channel: Int, clockHz: Int?, rtpTime: Long, firstTimestamp: Long) -> Unit = { _, _, _, _ -> },
        onRtpInfoFailed: (Throwable) -> Unit = {},
        onRtpInfoSummary: (entries: Int, matched: Int, laterTicks: Map<Int, Long>) -> Unit = { _, _, _ -> },
        /** Issue #301: each packet of the sound as it is read, for [SoundLag]; only with [guardRtp]. */
        onAudioPacket: (timestamp: Long, clockHz: Int) -> Unit = { _, _ -> },
        /** Issue #312: the picture and the sound share this payload type, so [onAudioPacket] stays silent for it. */
        onSharedPayloadType: (payloadType: Int) -> Unit = {},
        tls: CameraTls? = null,
        network: (host: String?) -> CameraNetwork?,
    ) : this(
        connectTimeoutMs,
        { traffic ->
            CountingSocket(traffic, if (guardRtp) RtpWrapGuard(onRtpInfo, onRtpInfoFailed, onRtpInfoSummary, onAudioPacket, onSharedPayloadType, onRenumbered) else null)
        },
        network,
        tls,
        newGuard = { if (guardRtp) RtpWrapGuard(onRtpInfo, onRtpInfoFailed, onRtpInfoSummary, onAudioPacket, onSharedPayloadType, onRenumbered) else null },
    )

    /**
     * Where the sockets opened from now on count what they receive. The caller sets a new one
     * before it prepares a new session; the sockets of an earlier session keep theirs.
     */
    @Volatile
    public var traffic: SessionTraffic? = null

    /**
     * Issue #316: told true when a connect to the camera begins (the lookup of its name included)
     * and false when it ends, either way, on the thread that connects: the playback thread of the
     * player. A stop that waits behind a long connect is no wedge of the playback.
     */
    @Volatile
    public var onConnecting: ((Boolean) -> Unit)? = null

    /**
     * Not connected yet, but already bound to the home network. The host is not known yet. A way
     * that checks each connection after the connect (through a VPN) gives no such socket: it would
     * be connected outside this factory, unchecked. Media3 does not use this one.
     */
    override fun createSocket(): Socket {
        // F4b: a socket connected elsewhere would skip the TLS; Media3 does not use this one.
        if (tls != null) throw IOException("an encrypted camera needs its host and port")
        val route = network(null) ?: throw NoHomeNetworkException()
        if (route.checksAfterConnect) throw NoHomeNetworkException()
        val socket = newSocket(traffic)
        try {
            route.bind(socket)
        } catch (e: Throwable) {
            runCatching { socket.close() }
            throw e
        }
        return socket
    }

    override fun createSocket(host: String, port: Int): Socket = connected(host, port, local = null) { it.resolve(host) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connected(host, port, InetSocketAddress(localHost, localPort)) { it.resolve(host) }

    override fun createSocket(host: InetAddress, port: Int): Socket =
        connected(host.hostAddress, port, local = null) { listOf(host) }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        connected(address.hostAddress, port, InetSocketAddress(localAddress, localPort)) { listOf(address) }

    private fun connected(
        host: String?,
        port: Int,
        local: InetSocketAddress?,
        addressesIn: (CameraNetwork) -> List<InetAddress>,
    ): Socket {
        val watch = onConnecting
        watch?.invoke(true)
        try {
            return connectedOnce(host, port, local, addressesIn)
        } finally {
            watch?.invoke(false)
        }
    }

    private fun connectedOnce(
        host: String?,
        port: Int,
        local: InetSocketAddress?,
        addressesIn: (CameraNetwork) -> List<InetAddress>,
    ): Socket {
        // N4a: one way for the whole attempt, asked once, before any lookup.
        val route = network(host) ?: throw NoHomeNetworkException()
        val addresses = addressesIn(route)
        val deadline = System.nanoTime() + connectTimeoutMs * NANOS_PER_MS
        val failures = mutableListOf<IOException>()
        val session = traffic
        addresses.forEachIndexed { index, address ->
            val leftMs = (deadline - System.nanoTime()) / NANOS_PER_MS
            val timeoutMs = maxOf(leftMs / (addresses.size - index), MIN_ADDRESS_TIMEOUT_MS.toLong()).toInt()
            val socket = if (tls == null) newSocket(session) else plainSocket()
            var connected = false
            try {
                if (!address.isLoopbackAddress) route.bind(socket)
                if (local != null) socket.bind(local)
                socket.connect(InetSocketAddress(address, port), timeoutMs)
                // N4a: before the socket goes back, so before a byte is sent: did it go the way?
                if (!address.isLoopbackAddress) route.checkConnected(socket)
                // F4b: the handshake goes over this very socket, bound and checked; it closes it on failure.
                val handed = tls?.secure(
                    socket,
                    host ?: address.hostAddress,
                    port,
                    maxOf((deadline - System.nanoTime()) / NANOS_PER_MS, MIN_ADDRESS_TIMEOUT_MS.toLong()).toInt(),
                    session,
                    newGuard(),
                ) ?: socket
                connected = true
                return handed
            } catch (e: NoHomeNetworkException) {
                // The way is gone: no other address is tried.
                throw e
            } catch (e: CameraTlsException) {
                // F4b: the camera answered; its certificate or its TLS is the problem, at any address.
                throw e
            } catch (e: IOException) {
                failures += if (e is SocketTimeoutException) {
                    ConnectTimeoutException("no answer from $address within $timeoutMs ms", e)
                } else {
                    e
                }
            } finally {
                // Also on an error that is no IOException, which goes on to the caller.
                if (!connected) runCatching { socket.close() }
            }
        }
        val last = failures.lastOrNull() ?: IOException("no address")
        failures.dropLast(1).forEach(last::addSuppressed)
        throw last
    }

    public companion object {
        /** A camera in the home network answers within a fraction of a second. */
        public const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 5_000

        /** The least time one address gets, also when the time of the attempt is used up. */
        public const val MIN_ADDRESS_TIMEOUT_MS: Int = 1_000
        private const val NANOS_PER_MS = 1_000_000L
    }
}

/** The camera did not answer the connect within the time limit of [TimedSocketFactory]. */
public class ConnectTimeoutException(message: String, cause: Throwable) : SocketTimeoutException(message) {
    init {
        initCause(cause)
    }
}

/**
 * F16: whether a time limit of [TimedSocketFactory] ran out in this error: in it, one of its
 * causes, or one of the errors attached as suppressed. A camera name with several addresses may
 * time out at one and be refused at the last; the camera did not answer at the address that
 * matters, and the refusal names no other cause.
 */
public fun Throwable.connectTimedOut(): Boolean = anyInChain { it is ConnectTimeoutException }

/**
 * F19: what the camera sent on the connections of one session of the player. Only the reading
 * side counts: these are the bytes the camera sent, as the player received them.
 *
 * [onEnded] is called once, on the thread that read, when the camera ends the connection (end of
 * the stream or an error while reading), but not when the app closes it itself. Media3 1.11.1
 * does not report that end: its RTSP client ignores a failed read, and the player only ends the
 * stream after its RTP timeout (`RtspMediaSource.DEFAULT_TIMEOUT_MS`, 8 seconds).
 */
public class SessionTraffic(private val onEnded: () -> Unit = {}) {
    private val received = AtomicLong()
    private val ended = AtomicBoolean()

    /** Bytes received so far on the connections of this session. */
    public val bytesReceived: Long get() = received.get()

    /** True once the camera ended a connection of this session. */
    public val endedByCamera: Boolean get() = ended.get()

    internal fun add(bytes: Long) {
        received.addAndGet(bytes)
    }

    internal fun endedByCamera() {
        if (ended.compareAndSet(false, true)) onEnded()
    }
}

/**
 * A socket that counts what it receives into [traffic] and tells when the other side ends it, and
 * that gives the received RTP to [guard] first (issue #140).
 */
internal class CountingSocket(traffic: SessionTraffic?, guard: RtpWrapGuard? = null) : Socket() {

    @Volatile
    private var closedHere = false
    private val reading = ReadSide(traffic, guard) { closedHere }

    override fun getInputStream(): InputStream = reading.wrap(super.getInputStream())

    /** F1: each header of a request on one line, also Media3's Basic sign-in ([OneLineHeaders]). */
    override fun getOutputStream(): OutputStream = OneLineHeaders(super.getOutputStream())

    override fun close() {
        closedHere = true
        super.close()
    }
}

/**
 * What a connection of the player receives: counted into [traffic], and given to [guard] first
 * (issue #140). The same for a plain connection ([CountingSocket]) and, after decryption, for a TLS
 * one ([SecuredSocket]). [closedHere] tells whether the app closed the connection itself.
 */
internal class ReadSide(
    private val traffic: SessionTraffic?,
    private val guard: RtpWrapGuard?,
    private val closedHere: () -> Boolean,
) {
    private var counted: InputStream? = null

    fun wrap(raw: InputStream): InputStream {
        if (traffic == null && guard == null) return raw
        return synchronized(this) {
            counted ?: run {
                val guarded = guard?.let { InterleavedRtpGuard(raw, it) } ?: raw
                traffic?.let { CountingInputStream(guarded, it) } ?: guarded
            }.also { counted = it }
        }
    }

    private inner class CountingInputStream(input: InputStream, private val session: SessionTraffic) :
        FilterInputStream(input) {

        override fun read(): Int = counted { super.read().also { if (it >= 0) session.add(1L) } }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            counted { super.read(b, off, len).also { if (it > 0) session.add(it.toLong()) } }

        // Skipped bytes were received as well.
        override fun skip(n: Long): Long {
            val skipped = try {
                super.skip(n)
            } catch (e: IOException) {
                if (!closedHere()) session.endedByCamera()
                throw e
            }
            if (skipped > 0) session.add(skipped)
            return skipped
        }

        private fun counted(read: () -> Int): Int {
            val result = try {
                read()
            } catch (e: IOException) {
                if (!closedHere()) session.endedByCamera()
                throw e
            }
            if (result < 0 && !closedHere()) session.endedByCamera()
            return result
        }
    }
}
