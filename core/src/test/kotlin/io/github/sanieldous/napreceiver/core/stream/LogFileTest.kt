package io.github.sanieldous.napreceiver.core.stream

import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LogFileTest {

    private val written = LocalDateTime.of(2026, 12, 16, 3, 12, 4)
    private val head = LogFile.Head(
        appVersion = "1.4.2",
        flavor = "foss",
        androidRelease = "16",
        apiLevel = 36,
        phoneModel = "Google Pixel 8",
        timeZone = "Europe/Berlin",
        written = written,
    )

    @Test
    fun `the name says when and which version, and nothing else`() {
        assertEquals("napreceiver-log-2026-12-16-031204-1.4.2.txt", LogFile.name(written, "1.4.2"))
        assertEquals("napreceiver-log-2026-12-16-031204-0.1.0-debug.txt", LogFile.name(written, "0.1.0-debug"))
        // Nothing that could make a path or an odd name.
        assertEquals("napreceiver-log-2026-12-16-031204-1_2_3.txt", LogFile.name(written, "1/2 3"))
    }

    @Test
    fun `the head names app, Android, phone model and time zone, then the lines follow`() {
        val text = LogFile.text(head, listOf(LogLine("03:00:00.000 Monitor: start"), LogLine("03:00:01.000 RtspClient: OPTIONS", detail = true)))
        assertEquals(
            """
            NapReceiver diagnostic log
            App: 1.4.2 (foss)
            Android: 16 (API 36)
            Phone: Google Pixel 8
            Written: 2026-12-16 03:12:04, time zone Europe/Berlin
            Lines: 2. Their times are local times, without the date.

            03:00:00.000 Monitor: start
            03:00:01.000 RtspClient: OPTIONS

            """.trimIndent(),
            text,
        )
    }

    @Test
    fun `the file keeps every line, also far beyond what can be shared as text`() {
        val lines = (1..2_000).map { LogLine("line $it " + "x".repeat(100), detail = it % 2 == 0) }
        val text = LogFile.text(head, lines)
        assertTrue(text.length > 2 * LogExcerpt.MAX_SHARED_CHARS)
        assertFalse(LogExcerpt.CUT_NOTE in text)
        for (line in lines) assertTrue(line.text in text)
        assertTrue(text.endsWith(lines.last().text + "\n"))
        assertTrue(LogExcerpt.shared(lines).lines().size < text.lines().size)
    }

    /** F4: the credentials of the test camera, known by now, are gone; the line around them stays. */
    @Test
    fun `credentials are removed again with all that is known by now, and the head counts them`() {
        val secrets = KnownSecrets.NONE.plus("tester", "secret")
        val lines = listOf(
            LogLine("03:00:00.000 Monitor: connecting to rtsp://tester:secret@10.0.2.2:8554/cam"),
            LogLine("03:00:01.000 Camera: the camera repeats secret as tester"),
            LogLine("03:00:02.000 RtspClient: Authorization: Basic dGVzdGVyOnNlY3JldA==", detail = true),
        )
        val text = LogFile.text(head, lines, secrets)
        assertFalse("secret" in text, text)
        assertFalse(Regex("(?<![\\p{L}\\p{N}])tester(?![\\p{L}\\p{N}])").containsMatchIn(text), text)
        assertFalse("dGVzdGVyOnNlY3JldA" in text, text)
        assertTrue("10.0.2.2:8554/cam" in text, text)
        assertTrue("the camera repeats" in text, text)
        val removed = Regex(Regex.escape(LogRedaction.REMOVED)).findAll(text).count() - 1
        assertTrue(LogExcerpt.removedNote(removed) in text, text)
    }

    @Test
    fun `an empty log is a head without lines`() {
        val text = LogFile.text(head, emptyList())
        assertTrue(text.startsWith(LogFile.FIRST_LINE + "\n"))
        assertTrue("Lines: 0." in text)
        assertTrue(text.endsWith("date.\n\n"))
    }
}
