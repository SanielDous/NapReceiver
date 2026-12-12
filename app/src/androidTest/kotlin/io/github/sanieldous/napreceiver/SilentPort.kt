package io.github.sanieldous.napreceiver

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * A port on the phone at which a connect gets no answer at all, as at an address that swallows
 * the packets (F16). A listening socket that never accepts answers until its queue is full; the
 * Linux kernel of Android then drops every further attempt without a word. It stays so until
 * [close].
 */
class SilentPort : AutoCloseable {

    // Not getLoopbackAddress(): on Android that is ::1; see TcpRelay.
    private val server = ServerSocket(0, 1, InetAddress.getByName(LOOPBACK))
    private val queued = mutableListOf<Socket>()

    val port: Int = server.localPort

    /** Whether the kernel really dropped an attempt; a test that needs it cannot run otherwise. */
    val silent: Boolean = (1..MAX_QUEUE).any {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(LOOPBACK, port), PROBE_MS)
            queued += socket
            false
        } catch (_: SocketTimeoutException) {
            socket.close()
            true
        } catch (_: IOException) {
            socket.close()
            false
        }
    }

    /** [url] of the camera, led to this port. */
    fun route(url: String): String = url.replaceFirst(Regex("@[^/@]+/"), "@$LOOPBACK:$port/")
        .also { check(it != url) { "the address of the test camera is not understood" } }

    override fun close() {
        queued.forEach { runCatching { it.close() } }
        runCatching { server.close() }
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val PROBE_MS = 1_000
        const val MAX_QUEUE = 20
    }
}
