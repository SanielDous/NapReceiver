package io.github.sanieldous.napreceiver.core.stream

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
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
 * suppressed; a time limit that ran out is a [ConnectTimeoutException].
 */
public class TimedSocketFactory internal constructor(
    private val connectTimeoutMs: Int,
    private val resolve: (String) -> List<InetAddress>,
) : SocketFactory() {

    public constructor(connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS) :
        this(connectTimeoutMs, { host -> InetAddress.getAllByName(host).toList() })

    override fun createSocket(): Socket = Socket()

    override fun createSocket(host: String, port: Int): Socket = connected(resolve(host), port, local = null)

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connected(resolve(host), port, InetSocketAddress(localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket = connected(listOf(host), port, local = null)

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        connected(listOf(address), port, InetSocketAddress(localAddress, localPort))

    private fun connected(addresses: List<InetAddress>, port: Int, local: InetSocketAddress?): Socket {
        val deadline = System.nanoTime() + connectTimeoutMs * NANOS_PER_MS
        val failures = mutableListOf<IOException>()
        addresses.forEachIndexed { index, address ->
            val leftMs = (deadline - System.nanoTime()) / NANOS_PER_MS
            val timeoutMs = maxOf(leftMs / (addresses.size - index), MIN_ADDRESS_TIMEOUT_MS.toLong()).toInt()
            val socket = Socket()
            try {
                if (local != null) socket.bind(local)
                socket.connect(InetSocketAddress(address, port), timeoutMs)
                return socket
            } catch (e: IOException) {
                socket.close()
                failures += if (e is SocketTimeoutException) {
                    ConnectTimeoutException("no answer from $address within $timeoutMs ms", e)
                } else {
                    e
                }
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
