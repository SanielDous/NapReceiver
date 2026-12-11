package io.github.sanieldous.napreceiver.core.stream

import java.io.IOException
import java.net.UnknownHostException
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LogRedactionTest {

    private val secrets = KnownSecrets.NONE.plus("viewer", "Se/cr#t pw")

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
    fun `names that are only part of a word or end in an underscore count as well`() {
        val cases = mapOf(
            "DESCRIBE rtsp://192.0.2.10:554/channel=1_user=admin_password=secret.sdp RTSP/1.0" to
                "DESCRIBE rtsp://192.0.2.10:554/channel=1_user=<removed> RTSP/1.0",
            "/live?loginName=admin&loginPassword=secret" to "/live?loginName=<removed>&loginPassword=<removed>",
            "/live?userid=admin&passwd=secret&psw=x&pw=y&key=z" to
                "/live?userid=<removed>&passwd=<removed>&psw=<removed>&pw=<removed>&key=<removed>",
            "/live?auth=YWRtaW46c2VjcmV0" to "/live?auth=<removed>",
            "/live?user=admin&password=se;cret,more" to "/live?user=<removed>&password=<removed>",
            "/live?password='se cret'" to "/live?password=<removed>",
            "/live?token=abc&channel=2" to "/live?token=<removed>&channel=2",
        )
        for ((text, expected) in cases) assertEquals(expected, LogRedaction.redact(text), text)
    }

    @Test
    fun `known secrets are removed wherever the patterns do not reach`() {
        val cases = mapOf(
            "GET rtsp://192.0.2.10/viewer/Se/cr#t pw/ch1" to "GET rtsp://192.0.2.10/<removed>/<removed>/ch1",
            "/live?password='Se/cr#t pw' x" to "/live?password=<removed> x",
            "PLAY rtsp://192.0.2.10/Se%2Fcr%23t%20pw/ch1" to "PLAY rtsp://192.0.2.10/<removed>/ch1",
            "lower rtsp://192.0.2.10/Se%2fcr%23t%20pw" to "lower rtsp://192.0.2.10/<removed>",
            "x viewer:Se/cr#t pw y" to "x <removed> y",
            "glued abcSe/cr#t pwdef" to "glued abc<removed>def",
        )
        for ((text, expected) in cases) assertEquals(expected, LogRedaction.redact(text, secrets), text)
        val basic = Base64.getEncoder().encodeToString("viewer:Se/cr#t pw".toByteArray())
        assertEquals("seen <removed>", LogRedaction.redact("seen $basic", secrets))
        assertEquals("seen <removed>", LogRedaction.redact("seen ${basic.trimEnd('=')}", secrets))
    }

    @Test
    fun `short secrets and user names are only removed as whole tokens`() {
        val short = KnownSecrets.NONE.plus("admin", "1")
        assertEquals(
            "<removed> wants /<removed>/<removed>/ch1; administrator, ch1x, 12:01, viewer1",
            LogRedaction.redact("admin wants /admin/1/ch1; administrator, ch1x, 12:01, viewer1", short),
        )
        // A short password costs every lone "1", which is the price of not leaking it.
        assertEquals("CSeq: <removed>", LogRedaction.redact("CSeq: 1", short))
        assertEquals("a user named <removed>", LogRedaction.redact("a user named viewer", secrets))
        assertEquals("username=<removed>", LogRedaction.redact("username=\"viewer\"", secrets))
    }

    @Test
    fun `known secrets never show and stay the same set when nothing is new`() {
        assertEquals("KnownSecrets(<removed>)", secrets.toString())
        assertSame(secrets, secrets.plus("viewer", "Se/cr#t pw"))
        assertSame(KnownSecrets.NONE, KnownSecrets.NONE.plus("", " "))
        assertTrue(KnownSecrets.NONE.isEmpty)
        assertFalse(secrets.isEmpty)
        val both = secrets.plus("other", "another pw")
        assertEquals("<removed> <removed>", LogRedaction.redact("Se/cr#t pw another pw", both))
    }

    @Test
    fun `messages in the cause chain are kept and redacted`() {
        val error = IOException(
            "DESCRIBE failed for rtsp://viewer:Se%2Fcr%23t%20pw@192.0.2.10/stream1",
            UnknownHostException("Unable to resolve host \"viewer\""),
        )
        val text = LogRedaction.redact(LogRedaction.withCauses("player error", RuntimeException("outer", error)), secrets)
        assertEquals(
            listOf(
                "player error",
                "  caused by RuntimeException: outer",
                "  caused by IOException: DESCRIBE failed for rtsp://192.0.2.10/stream1",
                "  caused by UnknownHostException: Unable to resolve host \"<removed>\"",
            ),
            text.lines(),
        )
    }

    @Test
    fun `other text stays untouched`() {
        val text = "RTSP/1.0 401 Unauthorized\nWWW-Authenticate: Digest realm=\"cam\", nonce=\"abc\""
        assertEquals(text, LogRedaction.redact(text, secrets))
        assertEquals("mail a@b.example", LogRedaction.redact("mail a@b.example", secrets))
        val exchange = listOf(
            "RTSP/1.0 200 OK",
            "CSeq: 4",
            "Transport: RTP/AVP/TCP;unicast;interleaved=0-1;mode=play;ssrc=1A2B3C4D",
            "Session: 12345;timeout=60",
            "RTP-Info: url=rtsp://192.0.2.10:554/stream1/track1;seq=7;rtptime=1234",
            "a=fmtp:96 packetization-mode=1;profile-level-id=42001f;sprop-parameter-sets=Z0IAH5WoFAFuQA==,aM48gA==",
            "12:00:00.000 Monitor: 1 min: 512 kbit/s (480 to 560), rebuffers 0, state 3, battery 80 %",
        ).joinToString("\n")
        assertEquals(exchange, LogRedaction.redact(exchange, secrets))
    }
}
