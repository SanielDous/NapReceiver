package io.github.sanieldous.napreceiver.core.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
    fun `the bar draws filled steps and a low line for the empty ones`() {
        assertEquals("_____", AudioLevel.bar(AudioLevel.SILENCE_DBFS, 5))
        assertEquals("▮▮▮__", AudioLevel.bar(-30.0, 5))
        assertEquals("▮▮▮▮▮", AudioLevel.bar(0.0, 5))
        assertEquals("", AudioLevel.bar(0.0, 0))
    }

    @Test
    fun `an empty step is never a hollow box, which reads like a missing character`() {
        assertFalse("▯" in AudioLevel.bar(AudioLevel.SILENCE_DBFS, 5))
        assertEquals(1, AudioLevel.BAR_EMPTY.length)
        assertTrue(AudioLevel.BAR_EMPTY[0].code < 128, "in the ASCII range, so in every font")
    }

    @Test
    fun `the bar in the app is empty where the notification bar is empty`() {
        assertEquals(0f, AudioLevel.barFraction(AudioLevel.QUIET_DBFS))
        assertEquals(0f, AudioLevel.barFraction(-70.0))
        assertEquals(0f, AudioLevel.barFraction(Double.NaN))
        assertEquals(0.5f, AudioLevel.barFraction(-30.0))
        assertEquals(1f, AudioLevel.barFraction(3.0))
    }
}
