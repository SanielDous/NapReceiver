package io.github.sanieldous.napreceiver.core.audio

import kotlin.test.Test
import kotlin.test.assertEquals

class LoudnessTest {
    @Test
    fun `a quiet room and silence read quiet`() {
        assertEquals(Loudness.QUIET, AudioLevel.loudness(AudioLevel.SILENCE_DBFS))
        assertEquals(Loudness.QUIET, AudioLevel.loudness(-70.0))
        assertEquals(Loudness.QUIET, AudioLevel.loudness(-60.0))
        assertEquals(Loudness.QUIET, AudioLevel.loudness(Double.NaN))
    }

    @Test
    fun `sound above the quiet level reads soft, medium or loud`() {
        assertEquals(Loudness.SOFT, AudioLevel.loudness(-59.0))
        assertEquals(Loudness.SOFT, AudioLevel.loudness(-40.1))
        assertEquals(Loudness.MEDIUM, AudioLevel.loudness(-40.0))
        assertEquals(Loudness.MEDIUM, AudioLevel.loudness(-20.1))
        // The test tone of the end-to-end tests.
        assertEquals(Loudness.LOUD, AudioLevel.loudness(-18.0))
        assertEquals(Loudness.LOUD, AudioLevel.loudness(3.0))
    }

    @Test
    fun `the bar in the app is empty where the notification says quiet`() {
        assertEquals(0f, AudioLevel.barFraction(AudioLevel.QUIET_DBFS))
        assertEquals(0f, AudioLevel.barFraction(-70.0))
        assertEquals(0f, AudioLevel.barFraction(Double.NaN))
        assertEquals(0.5f, AudioLevel.barFraction(-30.0))
        assertEquals(1f, AudioLevel.barFraction(0.0))
        assertEquals(1f, AudioLevel.barFraction(3.0))
    }
}
