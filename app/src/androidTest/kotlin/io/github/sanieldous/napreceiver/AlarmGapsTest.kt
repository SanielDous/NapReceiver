package io.github.sanieldous.napreceiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rule of [AlarmGaps]: a loud quarter second at least every 3.5 s. Plain logic, no emulator needed. */
class AlarmGapsTest {

    private val loud = -50.0
    private val beep = List(4) { -22.0 }

    private fun gap(ms: Long) = List((ms / AlarmGaps.QUARTER_MS).toInt()) { -100.0 }

    @Test
    fun aBeepGapBeepTrackWithAGapOf2point5SecondsGoesOn() {
        val track = beep + gap(2_500) + beep + gap(2_500) + beep
        assertEquals(2_500L, AlarmGaps.longestGapMs(track, loud))
        assertTrue(AlarmGaps.goesOn(track, loud))
    }

    @Test
    fun aBeepGapBeepTrackWithAGapOf4SecondsDoesNotGoOn() {
        val track = beep + gap(2_500) + beep + gap(4_000) + beep
        assertEquals(4_000L, AlarmGaps.longestGapMs(track, loud))
        assertFalse(AlarmGaps.goesOn(track, loud))
    }

    @Test
    fun aGapAtTheEndOfTheRecordingCounts() {
        val track = beep + gap(1_000) + beep + gap(3_750)
        assertEquals(3_750L, AlarmGaps.longestGapMs(track, loud))
        assertFalse(AlarmGaps.goesOn(track, loud))
    }

    @Test
    fun silenceAllThroughDoesNotGoOn() {
        assertFalse(AlarmGaps.goesOn(gap(2_000), loud))
        assertFalse(AlarmGaps.goesOn(emptyList(), loud))
    }

    @Test
    fun theTightenedRuleOfIssue292AllowsNoQuietQuarter() {
        val steady = List(40) { -22.0 }
        assertTrue(AlarmGaps.goesOn(steady, loud, maxGapMs = 0))
        assertFalse(AlarmGaps.goesOn(steady + gap(250) + steady, loud, maxGapMs = 0))
    }
}
