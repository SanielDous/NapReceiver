package io.github.sanieldous.napreceiver.core.stream

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class LogRedactionTest {

    @Test
    fun `credentials in addresses are removed`() {
        assertEquals(
            "DESCRIBE rtsp://192.0.2.10:554/stream1 RTSP/1.0",
            LogRedaction.redact("DESCRIBE rtsp://user:secret@192.0.2.10:554/stream1 RTSP/1.0"),
        )
        assertEquals("open RTSPS://camera.local/a", LogRedaction.redact("open RTSPS://u:p%40x@camera.local/a"))
    }

    @Test
    fun `authorization headers lose their value`() {
        val message = listOf(
            "SETUP rtsp://192.0.2.10:554/stream1/track2 RTSP/1.0",
            "CSeq: 4",
            "Authorization: Digest username=\"user\", realm=\"cam\", nonce=\"abc\", response=\"0123\"",
            "Transport: RTP/AVP/TCP;unicast;interleaved=2-3",
        ).joinToString("\n")
        val redacted = LogRedaction.redact(message)
        assertFalse("user" in redacted)
        assertFalse("0123" in redacted)
        assertEquals("Authorization: <removed>", redacted.lines()[2])
        assertEquals("Transport: RTP/AVP/TCP;unicast;interleaved=2-3", redacted.lines()[3])
    }

    @Test
    fun `credentials typed with special characters do not survive in part`() {
        assertEquals("open rtsp://192.0.2.10/stream1", LogRedaction.redact("open rtsp://user:se/cret@192.0.2.10/stream1"))
        assertEquals("open rtsp://192.0.2.10/stream1", LogRedaction.redact("open rtsp://user:se@cret@192.0.2.10/stream1"))
        assertEquals("GET http://192.0.2.10/onvif", LogRedaction.redact("GET http://user:secret@192.0.2.10/onvif"))
    }

    @Test
    fun `credentials inside the path or the query are removed`() {
        assertEquals(
            "DESCRIBE rtsp://192.0.2.10:554/user=<removed>&password=<removed>&channel=1&stream=0.sdp RTSP/1.0",
            LogRedaction.redact("DESCRIBE rtsp://192.0.2.10:554/user=admin&password=secret&channel=1&stream=0.sdp RTSP/1.0"),
        )
        assertEquals(
            "rtsp://192.0.2.10/live?usr=<removed>&pwd=<removed>",
            LogRedaction.redact("rtsp://192.0.2.10/live?usr=admin&pwd=secret"),
        )
        assertEquals(
            "Digest username=<removed>, realm=\"cam\"",
            LogRedaction.redact("Digest username=\"some one\", realm=\"cam\""),
        )
    }

    @Test
    fun `other text stays untouched`() {
        val text = "RTSP/1.0 401 Unauthorized\nWWW-Authenticate: Digest realm=\"cam\", nonce=\"abc\""
        assertEquals(text, LogRedaction.redact(text))
        assertEquals("mail a@b.example", LogRedaction.redact("mail a@b.example"))
        val transport = "Transport: RTP/AVP/TCP;unicast;interleaved=0-1;mode=play\nSession: 12345;timeout=60"
        assertEquals(transport, LogRedaction.redact(transport))
    }
}
