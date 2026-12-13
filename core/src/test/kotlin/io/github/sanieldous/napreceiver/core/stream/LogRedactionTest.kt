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
    fun `a long Basic authorization broken into lines by Android loses every line`() {
        val password = "correct horse battery staple with many words 1234567890"
        val long = KnownSecrets.NONE.plus("viewer", password)
        // Media3 asks Android for Base64 with a line break after every 76 characters and at the end.
        val basic = Base64.getMimeEncoder(76, "\n".toByteArray()).encodeToString("viewer:$password".toByteArray())
        val lines = basic.lines()
        assertTrue(lines.size == 2 && lines[1].length >= KnownSecrets.MIN_ANYWHERE, basic)
        val request = "DESCRIBE rtsp://192.0.2.10/stream1 RTSP/1.0\nCSeq: 3\nAuthorization: Basic $basic\n\nUser-Agent: test"
        val expected = "DESCRIBE rtsp://192.0.2.10/stream1 RTSP/1.0\nCSeq: 3\nAuthorization: <removed>\n\nUser-Agent: test"
        // Both nets on their own: the header pattern, and the known secret under a name no pattern knows.
        assertEquals(expected, LogRedaction.redact(request))
        assertEquals(expected, LogRedaction.redact(request, long))
        assertEquals("echo <removed>\nnext", LogRedaction.redact("echo $basic\nnext", long))
        assertEquals("tail <removed>", LogRedaction.redact("tail ${lines[1]}", long))
    }

    @Test
    fun `a user name like a scheme does not keep the address from being cleaned`() {
        for (scheme in listOf("rtsp", "http")) {
            val secrets = KnownSecrets.NONE.plus(scheme, "pw9")
            assertEquals(
                "DESCRIBE $scheme://192.0.2.5:554/stream1",
                LogRedaction.redact("DESCRIBE $scheme://other:pw9@192.0.2.5:554/stream1", secrets),
            )
            assertEquals("user <removed> logged in", LogRedaction.redact("user $scheme logged in", secrets))
        }
    }

    @Test
    fun `an overlong line keeps its start and nothing of a cut address or secret`() {
        val line = "x".repeat(1990) + " rtsp://user:secret@192.0.2.10/stream1 " + "y".repeat(5000)
        val redacted = LogRedaction.redact(line)
        assertTrue(redacted.startsWith("x".repeat(1990) + " ["), redacted.takeLast(80))
        assertTrue(redacted.endsWith("characters left out]"), redacted.takeLast(80))
        assertFalse("user" in redacted || "secret" in redacted)
        val known = "z".repeat(1995) + " Se/cr#t pw and more " + "y".repeat(100)
        val cutKnown = LogRedaction.redact(known, secrets)
        // Cut right before the secret: what is left of the line is there, and the secret is not.
        assertTrue(cutKnown.startsWith("z".repeat(1995) + " ["), cutKnown.takeLast(80))
        assertTrue(cutKnown.endsWith("characters left out]"), cutKnown.takeLast(80))
        assertFalse("Se/" in cutKnown)
        assertEquals("short line", LogRedaction.redact("short line", secrets))
    }

    @Test
    fun `no part of a known secret with spaces is left at the cut, wherever it stands`() {
        val password = "correct horse battery staple"
        val known = KnownSecrets.NONE.plus("admin", password)
        val words = password.split(' ')
        val limit = LogRedaction.MAX_LINE_CHARS
        val forms = listOf(password, "admin:$password", "password=\"$password\"", "password='$password'")
        for (form in forms) {
            for (offset in limit - form.length - 2..limit + 2) {
                val line = "x".repeat(offset) + form + " " + "y".repeat(300)
                val redacted = LogRedaction.redact(line, known)
                // Every such line is cut, and says so, also where a value is removed to its end.
                assertTrue(redacted.endsWith(" characters left out]"), "$form at $offset: ${redacted.takeLast(60)}")
                for (word in words) assertFalse(word in redacted, "$form at $offset: ${redacted.takeLast(60)}")
            }
        }
    }

    @Test
    fun `a quoted credential cut before its closing quote is removed to the end of the line`() {
        assertEquals("password=<removed>", LogRedaction.redact("password=\"open cret"))
        assertEquals("password=<removed>\nnext", LogRedaction.redact("password='open cret\nnext"))
        // Without knowing the password: the pattern still takes the cut value.
        var removed = 0
        for (offset in 1890..1999) {
            val line = "x".repeat(offset) + " password=\"correct horse battery staple\" " + "y".repeat(300)
            val redacted = LogRedaction.redact(line)
            // The line keeps its start up to the credential, which is removed or cut away, and says
            // that it was cut.
            assertTrue(redacted.startsWith("x".repeat(offset) + " "), "at $offset: ${redacted.takeLast(60)}")
            assertTrue(redacted.endsWith(" characters left out]"), "at $offset: ${redacted.takeLast(60)}")
            if ("password=" in redacted) {
                removed++
                assertTrue("password=<removed> [" in redacted, "at $offset: ${redacted.takeLast(60)}")
            }
            assertFalse("horse" in redacted || "battery" in redacted || "correct" in redacted, "at $offset")
        }
        // Some of the lines are cut inside the value, so that the check above is made at all.
        assertTrue(removed > 0)
    }

    @Test
    fun `a value removed to the end of a cut line keeps the note, also when the line is shared`() {
        val tail = " " + "y".repeat(300)
        val cases = mapOf(
            // Cut inside the quotes: the value has no end on the line.
            "x".repeat(1961) + " password=\"correct horse battery staple\"" + tail to
                "x".repeat(1961) + " password=<removed> [308 characters left out]",
            // An unquoted value would run on into the note up to its first space.
            "x".repeat(1965) + " pw=" + "a".repeat(31) + tail to "x".repeat(1965) + " pw=<removed> [301 characters left out]",
        )
        for ((line, expected) in cases) {
            val stored = "12:00:00.000 Test: " + LogRedaction.redact(line)
            assertEquals("12:00:00.000 Test: $expected", stored)
            // DiagnosticLog.sharedText(): redacted once more with a limit that cuts nothing.
            assertEquals(stored, LogRedaction.redact(stored, secrets, maxLineChars = 2 * LogRedaction.MAX_LINE_CHARS))
        }
        // An authorization keeps the note where the line is cut. Shared, the pattern takes the rest
        // of the line again, note and all: only its position tells the note apart from text a camera
        // sent, and the stored line has no positions.
        val authorization = "x".repeat(1970) + " Authorization: Basic " + "QWxh".repeat(10) + tail
        val stored = LogRedaction.redact(authorization)
        assertEquals("x".repeat(1970) + " Authorization: <removed> [341 characters left out]", stored)
        assertEquals(
            "x".repeat(1970) + " Authorization: <removed>",
            LogRedaction.redact(stored, secrets, maxLineChars = 2 * LogRedaction.MAX_LINE_CHARS),
        )
    }

    @Test
    fun `an authorization cut with its note still loses the lines of Base64 that follow`() {
        val next = "Qz7Vb9Kd2Wm5Hr8T".repeat(4) + "Qz7Vb9Kd2Wm5"
        val text = "x".repeat(1970) + " Authorization: Basic " + "QWxh".repeat(10) + " " + "y".repeat(300) +
            "\n" + next + "\nUser-Agent: test"
        val redacted = LogRedaction.redact(text)
        assertEquals("x".repeat(1970) + " Authorization: <removed> [341 characters left out]\n<removed>\nUser-Agent: test", redacted)
    }

    @Test
    fun `no part of a value removed to the end of a cut line is left, wherever the cut falls`() {
        val secret = "Qz7Vb9Kd2Wm5Hr8T"
        val spaced = "Qz7V b9Kd 2Wm5 Hr8T"
        val forms = listOf(
            "password=\"$spaced\"" to spaced,
            "password='$spaced'" to spaced,
            "password=$secret" to secret,
            "Authorization: Basic $secret" to secret,
            "Authorization: Digest username=\"viewer\", response=\"$spaced\"" to spaced,
        )
        for ((form, value) in forms) {
            val fragments = value.windowed(4)
            for (known in listOf(KnownSecrets.NONE, KnownSecrets.NONE.plus("viewer", value))) {
                for (limit in listOf(LogRedaction.MAX_LINE_CHARS, 2 * LogRedaction.MAX_LINE_CHARS)) {
                    for (offset in limit - form.length - 5..limit + 5) {
                        val line = "x".repeat(offset) + " " + form + " " + "y".repeat(300)
                        val redacted = LogRedaction.redact(line, known, maxLineChars = limit)
                        // Written cut at 2000, then shared at 4000, as the app does.
                        val shared = LogRedaction.redact(
                            LogRedaction.redact(line, known),
                            known,
                            maxLineChars = 2 * LogRedaction.MAX_LINE_CHARS,
                        )
                        for (text in listOf(redacted, shared)) {
                            val where = "$form, limit $limit, at $offset: ${text.takeLast(80)}"
                            // Shared, an authorization loses the note again; see the test above.
                            if (text === redacted || !form.startsWith("Authorization")) {
                                assertTrue(text.endsWith(" characters left out]"), where)
                            }
                            for (fragment in fragments) assertFalse(fragment in text, "$fragment in $where")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `a line cut when written loses a password that became known later when it is shared`() {
        val password = "correct horse battery staple"
        val known = KnownSecrets.NONE.plus("admin", password)
        val limit = LogRedaction.MAX_LINE_CHARS
        var withPassword = 0
        for (offset in limit - password.length - 40..limit + 2) {
            val line = "x".repeat(offset) + " " + password + " " + "y".repeat(300)
            // Written before the password was known, then shared with it known.
            val stored = "12:00:00.000 Test: " + LogRedaction.redact(line)
            val shared = LogRedaction.redact(stored, known, maxLineChars = 2 * limit)
            // The shared line is the stored one, not cut a second time.
            assertTrue(shared.startsWith("12:00:00.000 Test: "), "at $offset")
            assertTrue(shared.endsWith("characters left out]"), "at $offset: ${shared.takeLast(60)}")
            if (password in stored) {
                withPassword++
                assertTrue("<removed>" in shared, "at $offset: ${shared.takeLast(60)}")
                for (word in password.split(' ')) assertFalse(word in shared, "at $offset: ${shared.takeLast(60)}")
            }
            assertFalse(password in shared, "at $offset")
        }
        // Some of the stored lines hold the whole password, so that the check above is made at all.
        assertTrue(withPassword > 0)
    }

    @Test
    fun `a long password or user and password before a scheme sign is still removed`() {
        val known = KnownSecrets.NONE.plus("viewer", "longpassword")
        assertEquals("<removed>://x", LogRedaction.redact("longpassword://x", known))
        assertEquals("<removed>://x", LogRedaction.redact("viewer:longpassword://x", known))
    }

    @Test
    fun `an address glued to a dot, a dash, a plus or a digit is cleaned too`() {
        for (prefix in listOf("...", "-", "+", "2", "")) {
            assertEquals("${prefix}rtsp://h/x", LogRedaction.redact("${prefix}rtsp://u:p@h/x"), prefix)
        }
    }

    @Test
    fun `redaction takes linear time even on huge lines`() {
        val shapes = mapOf(
            "alphanumerics" to "a1",
            "names" to "a=",
            "ampersands" to "&",
            "credential names" to "pass=",
            "schemes" to "a://",
            "at signs" to "rtsp://u@",
            "quotes" to "pw=\"",
        )
        val limit = LogRedaction.MAX_LINE_CHARS
        // One huge line, which is cut; many lines just under the limit; and one long line that is
        // not cut, where only the patterns count. Each as text of about the given length.
        // Not caught: quoted values once looked for the end of the line for every value. That scan
        // is so fast that it stays in the noise of a busy machine even on a line of 800 000
        // characters, so a slow path of that kind would pass.
        val cases = shapes.flatMap { (shape, unit) ->
            fun line(chars: Int) = unit.repeat(chars / unit.length)
            listOf<Pair<String, (Int) -> Pair<String, Int>>>(
                "$shape, one huge line" to { chars -> line(chars) to limit },
                "$shape, lines under the limit" to { chars ->
                    List(chars / limit) { line(limit - 1) }.joinToString("\n") to limit
                },
                "$shape, one long line not cut" to { chars -> line(chars) to Int.MAX_VALUE },
            )
        }
        // Compiled code first: the first runs of the JVM are slow in no proportion to the text.
        repeat(2) { cases.forEach { (_, input) -> redact(input(LINEAR_CHARS)) } }
        for ((case, input) in cases) {
            // Four times the text may take about four times as long, never sixteen times: compared
            // with itself, so that a slow or busy machine does not count. The two run right after
            // each other, so that both see the same load, and one such pair within bounds is
            // enough, as other work on the machine comes and goes. They run again while the larger
            // is over, unless the runs have taken long, as they do with a quadratic search.
            val smallInput = input(LINEAR_CHARS)
            val largeInput = input(4 * LINEAR_CHARS)
            var small = 0L
            var large = 0L
            val begin = System.nanoTime()
            for (round in 1..10) {
                val smallRun = nanos(smallInput)
                val largeRun = nanos(largeInput)
                if (round == 1 || largeRun.toDouble() / allowed(smallRun) < large.toDouble() / allowed(small)) {
                    small = smallRun
                    large = largeRun
                }
                if (large <= allowed(small)) break
                if (System.nanoTime() - begin > LINEAR_BUDGET_NANOS) break
            }
            assertTrue(
                large <= allowed(small),
                "$case: ${small / 1_000} µs for $LINEAR_CHARS characters, ${large / 1_000} µs for four times as many",
            )
        }
    }

    private fun allowed(small: Long) = 12 * maxOf(small, LINEAR_FLOOR_NANOS)

    private fun redact(input: Pair<String, Int>) = LogRedaction.redact(input.first, secrets, input.second)

    private fun nanos(input: Pair<String, Int>): Long {
        val start = System.nanoTime()
        redact(input)
        return System.nanoTime() - start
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

    private companion object {
        const val LINEAR_CHARS = 25_000

        // Below this a run is mostly noise; a quadratic search shows well above it at these sizes.
        const val LINEAR_FLOOR_NANOS = 5_000_000L

        // Linear runs take well under a second for all rounds; a quadratic one goes over this
        // after one or two, and the test then fails without trying all of them.
        const val LINEAR_BUDGET_NANOS = 10_000_000_000L
    }
}
