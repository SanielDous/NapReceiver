package io.github.sanieldous.napreceiver.core.reconnect

import io.github.sanieldous.napreceiver.core.stream.ConnectTimeoutException
import io.github.sanieldous.napreceiver.core.stream.NoHomeNetworkException
import io.github.sanieldous.napreceiver.core.stream.VpnBlocksHomeNetworkException
import io.github.sanieldous.napreceiver.core.stream.VpnWithoutNameServerException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReturnProbeTest {

    private fun wrapped(cause: Throwable) = IOException("player", cause)

    @Test
    fun `a connect without an answer is a timeout, also inside the error of the player`() {
        val timeout = ConnectTimeoutException("no answer", SocketTimeoutException())
        assertEquals(FailureKind.TIMEOUT, FailureKind.of(timeout))
        assertEquals(FailureKind.TIMEOUT, FailureKind.of(wrapped(timeout)))
    }

    @Test
    fun `a name that timed out at one address and was refused at the last is a timeout`() {
        val refused = ConnectException("ECONNREFUSED (Connection refused)")
        refused.addSuppressed(ConnectTimeoutException("no answer", SocketTimeoutException()))
        assertEquals(FailureKind.TIMEOUT, FailureKind.of(wrapped(refused)))
    }

    @Test
    fun `a refused connect is refused, an unreachable host has no route`() {
        assertEquals(FailureKind.REFUSED, FailureKind.of(wrapped(ConnectException("failed to connect: ECONNREFUSED (Connection refused)"))))
        assertEquals(FailureKind.NO_ROUTE, FailureKind.of(wrapped(NoRouteToHostException("Host unreachable"))))
        // Android names an unreachable host in a ConnectException.
        assertEquals(
            FailureKind.NO_ROUTE,
            FailureKind.of(wrapped(ConnectException("failed to connect after 5000ms: isConnected failed: EHOSTUNREACH (No route to host)"))),
        )
    }

    @Test
    fun `no way to the camera comes before everything else`() {
        for (error in listOf(NoHomeNetworkException(), VpnBlocksHomeNetworkException(), VpnWithoutNameServerException())) {
            assertEquals(FailureKind.NO_WAY, FailureKind.of(wrapped(error)))
        }
    }

    @Test
    fun `a refusal of the camera's RTSP server and any other error`() {
        assertEquals(FailureKind.RTSP_STATUS, FailureKind.of(IOException("RTSP 404"), rtspStatus = 404))
        assertEquals(FailureKind.RTSP_STATUS, FailureKind.of(IOException("401"), loginRefused = true))
        assertEquals(FailureKind.PLAYER_ERROR, FailureKind.of(IOException("something")))
    }

    @Test
    fun `only a failed connect is one`() {
        val failed = FailureKind.entries.filter { it.connectFailed }.toSet()
        assertEquals(setOf(FailureKind.TIMEOUT, FailureKind.REFUSED, FailureKind.NO_ROUTE), failed)
    }

    @Test
    fun `knocks only during an outage after a connect that failed`() {
        for (kind in listOf(FailureKind.TIMEOUT, FailureKind.REFUSED, FailureKind.NO_ROUTE)) {
            assertTrue(ReturnProbe.knocks(kind, outage = true, movePending = false))
            assertFalse(ReturnProbe.knocks(kind, outage = false, movePending = false))
            assertFalse(ReturnProbe.knocks(kind, outage = true, movePending = true))
        }
    }

    @Test
    fun `no knocks for a camera that took the connection, nor without a way`() {
        // Such a camera would take every knock, and the knocks would hammer it with attempts.
        val answered = FailureKind.entries - setOf(FailureKind.TIMEOUT, FailureKind.REFUSED, FailureKind.NO_ROUTE)
        for (kind in answered) assertFalse(ReturnProbe.knocks(kind, outage = true, movePending = false), kind.name)
        assertFalse(ReturnProbe.knocks(null, outage = true, movePending = false))
    }

    @Test
    fun `no knocks in the wait after an attempt a knock started, whatever it failed at`() {
        // The camera took the knock, then failed the attempt; however that looks, the next wait waits.
        for (kind in FailureKind.entries) {
            assertFalse(ReturnProbe.knocks(kind, outage = true, movePending = false, afterKnock = true), kind.name)
        }
        assertTrue(ReturnProbe.knocks(FailureKind.TIMEOUT, outage = true, movePending = false, afterKnock = false))
    }

    @Test
    fun `no knocks on a way that checks a connection only after its connect, nor without a way`() {
        assertTrue(ReturnProbe.knocksOn(hasWay = true, checksAfterConnect = false))
        assertFalse(ReturnProbe.knocksOn(hasWay = true, checksAfterConnect = true))
        assertFalse(ReturnProbe.knocksOn(hasWay = false, checksAfterConnect = false))
    }

    @Test
    fun `after two minutes of an outage a knock every three seconds`() {
        assertEquals(1_000L, ReturnProbe.nextKnockAt(lastKnockAtMs = 0L, attemptAtMs = 10_000L, outageForMs = 119_999L))
        assertEquals(3_000L, ReturnProbe.nextKnockAt(lastKnockAtMs = 0L, attemptAtMs = 10_000L, outageForMs = 120_000L))
        assertNull(ReturnProbe.nextKnockAt(lastKnockAtMs = 7_000L, attemptAtMs = 10_000L, outageForMs = 600_000L))
    }

    @Test
    fun `the first attempts of an outage are logged each, later ones when something changed`() {
        val lines = OutageLines()
        for (number in 1..5) assertTrue(lines.attempt(number, FailureKind.TIMEOUT, "5"), "attempt $number")
        for (number in 6..19) assertFalse(lines.attempt(number, FailureKind.TIMEOUT, "5"), "attempt $number")
        assertTrue(lines.attempt(20, FailureKind.TIMEOUT, "5"))
        assertFalse(lines.attempt(21, FailureKind.TIMEOUT, "5"))
        assertTrue(lines.attempt(22, FailureKind.NO_ROUTE, "5"), "another kind")
        assertTrue(lines.attempt(23, FailureKind.NO_ROUTE, "2.4"), "another band")
        assertFalse(lines.attempt(24, FailureKind.NO_ROUTE, "2.4"))
    }

    @Test
    fun `the router is logged each time at first, later only when its answer changes`() {
        val lines = OutageLines()
        for (number in 0..5) assertTrue(lines.router(number, GatewayAnswer.ANSWERS), "after $number")
        assertFalse(lines.router(6, GatewayAnswer.ANSWERS))
        assertTrue(lines.router(7, GatewayAnswer.SILENT))
        assertFalse(lines.router(40, GatewayAnswer.SILENT))
        assertTrue(lines.router(41, GatewayAnswer.ANSWERS))
    }

    @Test
    fun `a knock every second while the attempt is still far`() {
        assertEquals(1_000L, ReturnProbe.nextKnockAt(lastKnockAtMs = 0L, attemptAtMs = 4_000L))
        assertEquals(3_000L, ReturnProbe.nextKnockAt(lastKnockAtMs = 2_000L, attemptAtMs = 4_000L))
        assertEquals(1_000L, ReturnProbe.nextKnockAt(lastKnockAtMs = 0L, attemptAtMs = 1_500L))
    }

    @Test
    fun `no knock just before the attempt or in a wait of one second`() {
        assertNull(ReturnProbe.nextKnockAt(lastKnockAtMs = 3_000L, attemptAtMs = 4_000L))
        assertNull(ReturnProbe.nextKnockAt(lastKnockAtMs = 0L, attemptAtMs = 1_000L))
    }
}
