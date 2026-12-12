package io.github.sanieldous.napreceiver.core.stream

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assumptions.assumeTrue

class TimedSocketFactoryTest {

    private val loopback: InetAddress = InetAddress.getLoopbackAddress()
    private val ipv4: InetAddress = InetAddress.getByName("127.0.0.1")

    /** Loopback addresses nobody listens at: the servers of these tests bind 127.0.0.1 only. */
    private val nobody: InetAddress = InetAddress.getByName("127.0.0.2")
    private val otherNobody: InetAddress = InetAddress.getByName("127.0.0.3")

    @Test
    fun `a camera that answers is connected`() {
        ServerSocket(0, 1, loopback).use { server ->
            TimedSocketFactory(LIMIT_MS).createSocket(loopback.hostAddress, server.localPort).use { socket ->
                assertTrue(socket.isConnected)
            }
        }
    }

    @Test
    fun `a connect that gets no answer gives up after the time limit`() {
        blackHole { port ->
            val startedAt = System.nanoTime()
            // A ConnectTimeoutException: monitoring tells "the camera does not answer" by it.
            assertFailsWith<ConnectTimeoutException> {
                // Without the limit this waits for the system, about two minutes on Linux.
                assertTimeoutPreemptively(Duration.ofMillis((LIMIT_MS + MARGIN_MS).toLong())) {
                    TimedSocketFactory(LIMIT_MS).createSocket(loopback.hostAddress, port)
                }
            }
            val tookMs = (System.nanoTime() - startedAt) / NANOS_PER_MS
            assertTrue(tookMs >= LIMIT_MS - TOLERANCE_MS, "gave up after $tookMs ms, before the limit")
        }
    }

    @Test
    fun `every address of a name is tried, in the order the system gives them`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val asked = mutableListOf<String>()
            // Nothing listens at the first address: as a camera with RTSP on IPv4 only, asked at
            // its IPv6 address first.
            val factory = TimedSocketFactory(LIMIT_MS * 5) { host -> asked += host; listOf(nobody, ipv4) }
            factory.createSocket("camera.example", server.localPort).use { socket ->
                assertTrue(socket.isConnected)
                assertEquals(ipv4, socket.inetAddress)
            }
            assertEquals(listOf("camera.example"), asked)
        }
    }

    @Test
    fun `if no address connects, the error of the last one is thrown and the others are kept`() {
        ServerSocket(0, 1, ipv4).use { server ->
            val factory = TimedSocketFactory(LIMIT_MS * 5) { listOf(nobody, otherNobody) }
            val error = assertFailsWith<IOException> { factory.createSocket("camera.example", server.localPort) }
            assertEquals(1, error.suppressed.size)
        }
    }

    @Test
    fun `several addresses share the time limit of one attempt`() {
        blackHole { port ->
            val startedAt = System.nanoTime()
            val factory = TimedSocketFactory(LIMIT_MS * 2) { listOf(loopback, loopback) }
            val error = assertFailsWith<ConnectTimeoutException> {
                assertTimeoutPreemptively(Duration.ofMillis((LIMIT_MS * 2 + MARGIN_MS).toLong())) {
                    factory.createSocket("camera.example", port)
                }
            }
            val tookMs = (System.nanoTime() - startedAt) / NANOS_PER_MS
            // Each address got half, not the whole limit.
            assertTrue(tookMs < LIMIT_MS * 2 + SHARE_TOLERANCE_MS, "took $tookMs ms for two addresses")
            assertTrue(tookMs >= LIMIT_MS * 2 - TOLERANCE_MS, "took $tookMs ms, less than the limit")
            assertTrue(error.suppressed.single() is ConnectTimeoutException)
        }
    }

    /**
     * Runs [test] with a port at which connects get no answer. A listening socket that never
     * accepts answers until its queue is full. Linux then drops further attempts without an
     * answer, like an address that swallows the packets. Other systems refuse them instead;
     * there is nothing to test then.
     */
    private fun blackHole(test: (port: Int) -> Unit) {
        ServerSocket(0, 1, loopback).use { server ->
            val address = InetSocketAddress(loopback, server.localPort)
            val queued = mutableListOf<Socket>()
            try {
                val blackHole = (1..MAX_QUEUE).any {
                    val socket = Socket()
                    try {
                        socket.connect(address, PROBE_MS)
                        queued += socket
                        false
                    } catch (e: SocketTimeoutException) {
                        socket.close()
                        true
                    } catch (e: IOException) {
                        socket.close()
                        false
                    }
                }
                assumeTrue(blackHole, "this system refuses a full queue instead of dropping the attempt")
                test(server.localPort)
            } finally {
                queued.forEach { it.close() }
            }
        }
    }

    private companion object {
        const val LIMIT_MS = 1_000
        const val MARGIN_MS = 4_000
        const val TOLERANCE_MS = 50
        const val SHARE_TOLERANCE_MS = 700
        const val NANOS_PER_MS = 1_000_000L
        const val PROBE_MS = 500
        const val MAX_QUEUE = 20
    }
}
