package io.github.sanieldous.napreceiver.core.start

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LineLimitTest {

    @Test
    fun theFirstLineIsWrittenAndTheNextOnesOfTheMinuteAreHeldBack() {
        val limit = LineLimit()
        assertEquals("refused", limit.line("refused", nowMs = 1_000))
        assertNull(limit.line("refused", nowMs = 2_000))
        assertNull(limit.line("refused", nowMs = 60_999))
    }

    @Test
    fun afterTheMinuteTheLineCountsWhatWasHeldBack() {
        val limit = LineLimit()
        limit.line("refused", nowMs = 0)
        repeat(5) { limit.line("refused", nowMs = 10_000L + it) }
        assertEquals("refused (and 5 more since the last line)", limit.line("refused", nowMs = 60_000))
        assertEquals("refused", limit.line("refused", nowMs = 120_000))
    }

    @Test
    fun aResetForgetsEverything() {
        val limit = LineLimit()
        limit.line("refused", nowMs = 0)
        limit.line("refused", nowMs = 1)
        limit.reset()
        assertEquals("refused", limit.line("refused", nowMs = 2))
    }
}
