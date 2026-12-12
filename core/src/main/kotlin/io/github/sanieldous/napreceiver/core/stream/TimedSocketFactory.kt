package io.github.sanieldous.napreceiver.core.stream

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * F16: opens the RTSP connection with a time limit. Media3 connects with the default factory,
 * which has none: an address that swallows the packets keeps the connect waiting for as long as
 * the system lets it, about two minutes on Linux. The connect runs on the playback thread of the
 * player, so every stop and the next attempt wait behind it, also once the camera is back.
 * With the limit the attempt fails like any other, and the next one follows the usual waits.
 */
public class TimedSocketFactory(private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS) : SocketFactory() {

    override fun createSocket(): Socket = Socket()

    override fun createSocket(host: String, port: Int): Socket = connected(InetSocketAddress(host, port), local = null)

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connected(InetSocketAddress(host, port), InetSocketAddress(localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket = connected(InetSocketAddress(host, port), local = null)

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        connected(InetSocketAddress(address, port), InetSocketAddress(localAddress, localPort))

    private fun connected(remote: InetSocketAddress, local: InetSocketAddress?): Socket {
        val socket = Socket()
        try {
            if (local != null) socket.bind(local)
            socket.connect(remote, connectTimeoutMs)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        return socket
    }

    public companion object {
        /** A camera in the home network answers within a fraction of a second. */
        public const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 5_000
    }
}
