package io.github.sanieldous.napreceiver.core.stream

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LogExcerptTest {

    private val note = LogExcerpt.CUT_NOTE

    /** What the note and its line break take from the limit. */
    private val noteRoom = note.length + 1
    private val old = "x".repeat(200)

    @Test
    fun `a log within the limit is shared whole`() {
        assertEquals("", LogExcerpt.newest(""))
        assertEquals("", LogExcerpt.newest(emptyList()))
        assertEquals("one\ntwo", LogExcerpt.newest("one\ntwo", maxChars = 7))
        assertEquals("one\ntwo", LogExcerpt.newest(listOf(LogLine("one"), LogLine("two", detail = true)), maxChars = 7))
    }

    @Test
    fun `a longer log keeps its newest whole lines and says so first`() {
        assertEquals("$note\nthree", LogExcerpt.newest("$old\ntwo\nthree", maxChars = noteRoom + 7))
        assertEquals("$note\ntwo\nthree", LogExcerpt.newest("$old\ntwo\nthree", maxChars = noteRoom + 9))
        assertEquals("$note\ntwo\nthree", LogExcerpt.newest("$old\ntwo\nthree", maxChars = noteRoom + 10))
        val long = LogExcerpt.newest("x\n".repeat(100_000))
        assertTrue(long.length <= LogExcerpt.MAX_SHARED_CHARS)
        assertTrue(long.startsWith("$note\nx\n"))
    }

    @Test
    fun `a single line over the limit keeps its end`() {
        assertEquals("$note\nyyyy", LogExcerpt.newest(old + "yyyy", maxChars = noteRoom + 4))
        assertEquals("", LogExcerpt.newest("abcdefg", maxChars = 0))
    }

    @Test
    fun `older details are left out before any event`() {
        val lines = listOf(
            LogLine("event 1"),
            LogLine(old, detail = true),
            LogLine("event 2"),
            LogLine("detail 2", detail = true),
            LogLine("event 3"),
        )
        val withoutOldDetail = "event 1\nevent 2\ndetail 2\nevent 3"
        assertEquals("$note\n$withoutOldDetail", LogExcerpt.newest(lines, maxChars = noteRoom + withoutOldDetail.length))
        // Details go before the oldest event does.
        assertEquals("$note\nevent 2\nevent 3", LogExcerpt.newest(lines, maxChars = noteRoom + "event 2\nevent 3".length))
    }

    @Test
    fun `the shared text says how many places were removed and keeps to the limit`() {
        val lines = listOf(LogLine("user=<removed>&password=<removed>"), LogLine("plain"))
        assertEquals(LogExcerpt.removedNote(2) + "\nuser=<removed>&password=<removed>\nplain", LogExcerpt.shared(lines))
        assertEquals("plain", LogExcerpt.shared(listOf(LogLine("plain"))))
        assertEquals("", LogExcerpt.shared(emptyList()))
        val many = (1..10_000).map { LogLine("line $it <removed>") }
        val shared = LogExcerpt.shared(many)
        assertTrue(shared.length <= LogExcerpt.MAX_SHARED_CHARS)
        val head = shared.lines()
        assertTrue(head[0].startsWith("[The app removed "), head[0])
        assertEquals(note, head[1])
        assertEquals("line 10000 <removed>", head.last())
    }

    @Test
    fun `a full compact log of ordinary lines fits into the limit`() {
        val log = (1..1000).map { LogLine("12:00:00.000 Watchdog: reconnect attempt $it in 30 s") }
        assertEquals(log.joinToString("\n") { it.text }, LogExcerpt.newest(log))
    }
}
