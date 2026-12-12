package io.github.sanieldous.napreceiver

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Bytes the app receives that are no stream: inside the app's own process, a socket on the
 * loopback sends a little to another one, a few times a second, until [close]. The traffic counter
 * of the app counts them like the answers of an address that refuses a connection.
 */
class LoopbackChatter : AutoCloseable {

    // Not getLoopbackAddress(): on Android that is ::1; see TcpRelay.
    private val server = ServerSocket(0, 1, InetAddress.getByName(LOOPBACK))
    private val sender = Socket(LOOPBACK, server.localPort)
    private val receiver = server.accept()
    private val sentBytes = AtomicLong()

    @Volatile
    private var closed = false

    /** The bytes sent so far. */
    val sent: Long get() = sentBytes.get()

    private val reading = thread(name = "chatter-read") {
        val buffer = ByteArray(CHUNK)
        runCatching { while (receiver.getInputStream().read(buffer) >= 0) Unit }
    }

    private val writing = thread(name = "chatter-write") {
        val chunk = ByteArray(CHUNK)
        runCatching {
            while (!closed) {
                sender.getOutputStream().write(chunk)
                sender.getOutputStream().flush()
                sentBytes.addAndGet(CHUNK.toLong())
                Thread.sleep(GAP_MS)
            }
        }
    }

    override fun close() {
        closed = true
        runCatching { sender.close() }
        runCatching { receiver.close() }
        runCatching { server.close() }
        writing.join(JOIN_MS)
        reading.join(JOIN_MS)
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val CHUNK = 1_024
        const val GAP_MS = 200L
        const val JOIN_MS = 5_000L
    }
}
