package io.github.sanieldous.napreceiver

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArraySet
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
 */
class TcpRelay(private val upstreamHost: String, private val upstreamPort: Int) : AutoCloseable {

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
        pump(upstream, client)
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

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val BACKLOG = 50
        const val BUFFER_BYTES = 16 * 1024
        const val CONNECT_TIMEOUT_MS = 5_000
        const val HANG_POLL_MS = 20L
        const val CLOSE_TIMEOUT_MS = 10_000L
    }
}
