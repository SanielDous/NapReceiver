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
    fun `other text stays untouched`() {
        val text = "RTSP/1.0 401 Unauthorized\nWWW-Authenticate: Digest realm=\"cam\", nonce=\"abc\""
        assertEquals(text, LogRedaction.redact(text))
        assertEquals("mail a@b.example", LogRedaction.redact("mail a@b.example"))
    }
}
