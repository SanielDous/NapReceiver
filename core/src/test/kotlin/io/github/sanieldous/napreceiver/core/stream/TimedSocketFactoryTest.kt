package io.github.sanieldous.napreceiver.core.stream

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assumptions.assumeTrue

class TimedSocketFactoryTest {

    private val loopback: InetAddress = InetAddress.getLoopbackAddress()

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
        // A listening socket that never accepts answers until its queue is full. Linux then drops
        // further attempts without an answer, like an address that swallows the packets. Other
        // systems refuse them instead; there is nothing to test then.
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

                val startedAt = System.nanoTime()
                assertFailsWith<SocketTimeoutException> {
                    // Without the limit this waits for the system, about two minutes on Linux.
                    assertTimeoutPreemptively(Duration.ofMillis((LIMIT_MS + MARGIN_MS).toLong())) {
                        TimedSocketFactory(LIMIT_MS).createSocket(loopback.hostAddress, server.localPort)
                    }
                }
                val tookMs = (System.nanoTime() - startedAt) / 1_000_000
                assertTrue(tookMs >= LIMIT_MS - TOLERANCE_MS, "gave up after $tookMs ms, before the limit")
            } finally {
                queued.forEach { it.close() }
            }
        }
    }

    private companion object {
        const val LIMIT_MS = 1_000
        const val MARGIN_MS = 4_000
        const val TOLERANCE_MS = 50
        const val PROBE_MS = 500
        const val MAX_QUEUE = 20
    }
}
