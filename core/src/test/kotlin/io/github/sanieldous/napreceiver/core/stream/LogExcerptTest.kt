package io.github.sanieldous.napreceiver.core.stream

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LogExcerptTest {

    @Test
    fun `a log within the limit is shared whole`() {
        assertEquals("", LogExcerpt.newest(""))
        assertEquals("one\ntwo", LogExcerpt.newest("one\ntwo", maxChars = 7))
    }

    @Test
    fun `a longer log keeps its newest whole lines`() {
        assertEquals("three", LogExcerpt.newest("one\ntwo\nthree", maxChars = 7))
        assertEquals("two\nthree", LogExcerpt.newest("one\ntwo\nthree", maxChars = 9))
        assertEquals("two\nthree", LogExcerpt.newest("one\ntwo\nthree", maxChars = 10))
    }

    @Test
    fun `a single line over the limit keeps its end`() {
        assertEquals("defg", LogExcerpt.newest("abcdefg", maxChars = 4))
        assertEquals("", LogExcerpt.newest("abcdefg", maxChars = 0))
    }

    @Test
    fun `a full log of ordinary lines fits into the limit`() {
        val log = (1..1000).joinToString("\n") { "12:00:00.000 Monitor: " + "x".repeat(120) }
        assertTrue(log.length <= LogExcerpt.MAX_SHARED_CHARS)
        assertEquals(log, LogExcerpt.newest(log))
    }
}
