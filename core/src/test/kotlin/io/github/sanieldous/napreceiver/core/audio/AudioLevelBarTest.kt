package io.github.sanieldous.napreceiver.core.audio

import kotlin.test.Test
import kotlin.test.assertEquals

class AudioLevelBarTest {
    @Test
    fun `a level bar is empty in a quiet room and full at full scale`() {
        assertEquals(0, AudioLevel.barSteps(AudioLevel.SILENCE_DBFS, 5))
        assertEquals(0, AudioLevel.barSteps(-60.0, 5))
        assertEquals(0, AudioLevel.barSteps(Double.NaN, 5))
        assertEquals(5, AudioLevel.barSteps(0.0, 5))
        assertEquals(5, AudioLevel.barSteps(3.0, 5))
    }

    @Test
    fun `sound above the quiet level always fills at least one step`() {
        assertEquals(1, AudioLevel.barSteps(-59.0, 5))
        assertEquals(1, AudioLevel.barSteps(-50.0, 5))
        assertEquals(3, AudioLevel.barSteps(-30.0, 5))
        assertEquals(4, AudioLevel.barSteps(-12.0, 5))
        assertEquals(0, AudioLevel.barSteps(-10.0, 0))
    }

    @Test
    fun `the bar has one character per step, filled ones first`() {
        val full = AudioLevel.BAR_FULL
        val empty = AudioLevel.BAR_EMPTY
        assertEquals(empty.repeat(5), AudioLevel.bar(AudioLevel.SILENCE_DBFS, 5))
        assertEquals(full.repeat(3) + empty.repeat(2), AudioLevel.bar(-30.0, 5))
        assertEquals(full.repeat(5), AudioLevel.bar(0.0, 5))
        assertEquals("", AudioLevel.bar(0.0, 0))
    }
}
