package io.github.sanieldous.napreceiver.core.reconnect

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class OutageRecordTest {

    @Test
    fun `the summary counts the attempts by kind, the knocks and the alarm`() {
        val record = OutageRecord(sinceMs = 10_000L, detectedAtMs = 13_000L)
        record.attemptFailed(FailureKind.TIMEOUT)
        record.attemptFailed(FailureKind.TIMEOUT)
        record.attemptFailed(FailureKind.NO_ROUTE)
        repeat(4) { record.knocked() }
        record.alarmCame()
        assertEquals(
            "outage over: 47.3 s from the last data to the return (seen after 3.0 s), " +
                "failed attempts 3 (timeout 2, no route 1), knocks 4, alarm yes, camera restarted: likely",
            record.summary(nowMs = 57_250L, restart = RestartVerdict.LIKELY),
        )
    }

    @Test
    fun `an attempt that ran out learns later that its connect got no answer`() {
        val record = OutageRecord(sinceMs = 0L, detectedAtMs = 0L)
        record.attemptFailed(FailureKind.NO_DESCRIPTION)
        record.amend(FailureKind.NO_DESCRIPTION, FailureKind.TIMEOUT)
        record.amend(FailureKind.NO_SOUND, FailureKind.TIMEOUT)
        assertEquals(1, record.failedAttempts)
        assertEquals("timeout 1", record.kindsText())
    }

    @Test
    fun `an outage without failed attempts`() {
        val record = OutageRecord(sinceMs = 0L, detectedAtMs = 3_000L)
        assertEquals(
            "outage over: 5.0 s from the last data to the return (seen after 3.0 s), " +
                "failed attempts 0 (none), knocks 0, alarm no, camera restarted: unknown",
            record.summary(nowMs = 5_000L, restart = RestartVerdict.UNKNOWN),
        )
    }

    @Test
    fun `the lines name no address`() {
        val record = OutageRecord(sinceMs = 0L, detectedAtMs = 0L)
        FailureKind.entries.forEach(record::attemptFailed)
        val lines = listOf(
            record.summary(1_000L, RestartVerdict.UNKNOWN),
            WifiLink(-61, 433, 5_180).words(),
        )
        for (line in lines) assertFalse(Regex("""\d+\.\d+\.\d+\.\d+""").containsMatchIn(line), line)
    }

    @Test
    fun `the origin of a description, without its address`() {
        val message = "RTSP/1.0 200 OK\nCSeq: 2\nContent-Type: application/sdp\n\nv=0\no=- 1702700000123456 1 IN IP4 192.0.2.10\ns=Session\n"
        assertEquals(SdpOrigin("1702700000123456", "1"), SdpOrigin.find(message))
        assertNull(SdpOrigin.find("RTSP/1.0 200 OK\nCSeq: 3\nSession: 12345678\n"))
        assertNull(SdpOrigin.find("o=-"))
    }

    @Test
    fun `a restart is likely only where the origin stayed the same before`() {
        val restarts = CameraRestarts()
        val first = SdpOrigin("100", "1")
        val second = SdpOrigin("200", "1")
        assertEquals(RestartVerdict.UNKNOWN, restarts.connected("main", first))
        assertEquals(RestartVerdict.UNLIKELY, restarts.connected("main", first))
        assertEquals(RestartVerdict.LIKELY, restarts.connected("main", second))
        // Stable again afterwards.
        assertEquals(RestartVerdict.UNLIKELY, restarts.connected("main", second))
    }

    @Test
    fun `a server with a new origin for every session says nothing`() {
        val restarts = CameraRestarts()
        assertEquals(RestartVerdict.UNKNOWN, restarts.connected("main", SdpOrigin("1", "1")))
        assertEquals(RestartVerdict.UNKNOWN, restarts.connected("main", SdpOrigin("2", "1")))
        assertEquals(RestartVerdict.UNKNOWN, restarts.connected("main", SdpOrigin("3", "1")))
    }

    @Test
    fun `each stream has its own origin, and none is unknown`() {
        val restarts = CameraRestarts()
        restarts.connected("main", SdpOrigin("1", "1"))
        restarts.connected("main", SdpOrigin("1", "1"))
        assertEquals(RestartVerdict.UNKNOWN, restarts.connected("background", SdpOrigin("9", "1")))
        assertEquals(RestartVerdict.UNLIKELY, restarts.connected("main", SdpOrigin("1", "1")))
        assertEquals(RestartVerdict.UNKNOWN, restarts.connected("main", null))
    }

    @Test
    fun `the Wi-Fi in words, without what Android does not know`() {
        assertEquals("Wi-Fi -61 dBm, 5 GHz, 433 Mbit/s", WifiLink.of(-61, 433, 5_180).words())
        assertEquals("Wi-Fi -70 dBm, 2.4 GHz, 72 Mbit/s", WifiLink.of(-70, 72, 2_437).words())
        assertEquals("Wi-Fi -55 dBm, 6 GHz", WifiLink.of(-55, -1, 5_975).words())
        assertEquals("Wi-Fi unknown", WifiLink.of(-127, -1, -1).words())
    }

    @Test
    fun `the router answers when it takes or refuses the connect`() {
        assertEquals(GatewayAnswer.ANSWERS, GatewayAnswer.of(null))
        assertEquals(GatewayAnswer.ANSWERS, GatewayAnswer.of(ConnectException("ECONNREFUSED (Connection refused)")))
        assertEquals(GatewayAnswer.SILENT, GatewayAnswer.of(SocketTimeoutException("failed to connect after 1000ms")))
        assertEquals(GatewayAnswer.SILENT, GatewayAnswer.of(NoRouteToHostException()))
        assertEquals(GatewayAnswer.SILENT, GatewayAnswer.of(ConnectException("isConnected failed: EHOSTUNREACH (No route to host)")))
        assertEquals(GatewayAnswer.UNKNOWN, GatewayAnswer.of(IOException("other")))
    }
}
