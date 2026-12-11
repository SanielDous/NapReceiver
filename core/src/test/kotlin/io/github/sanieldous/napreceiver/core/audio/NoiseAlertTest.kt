package io.github.sanieldous.napreceiver.core.audio

import io.github.sanieldous.napreceiver.core.settings.CallBehavior
import io.github.sanieldous.napreceiver.core.settings.NoiseVibration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NoiseAlertTest {

    @Test
    fun `the monitor is paused or turned down during a call and the user's mute wins`() {
        assertEquals(1f, MonitorVolume.of(mutedByUser = false, inCall = false, callBehavior = CallBehavior.PAUSE_AND_RESUME))
        assertEquals(0f, MonitorVolume.of(mutedByUser = false, inCall = true, callBehavior = CallBehavior.PAUSE_AND_RESUME))
        assertEquals(MonitorVolume.DUCKED, MonitorVolume.of(mutedByUser = false, inCall = true, callBehavior = CallBehavior.DUCK))
        assertEquals(0f, MonitorVolume.of(mutedByUser = true, inCall = true, callBehavior = CallBehavior.DUCK))
        assertEquals(0f, MonitorVolume.of(mutedByUser = true, inCall = false, callBehavior = CallBehavior.DUCK))
        assertTrue(MonitorVolume.DUCKED > 0f && MonitorVolume.DUCKED < 1f)
    }

    @Test
    fun `the three choices decide when a noise is reported`() {
        for (call in listOf(false, true)) for (muted in listOf(false, true)) for (zero in listOf(false, true)) {
            assertTrue(NoiseReport.wanted(NoiseVibration.ALWAYS, call, muted, zero))
            assertFalse(NoiseReport.wanted(NoiseVibration.NEVER, call, muted, zero))
            assertEquals(call || muted || zero, NoiseReport.wanted(NoiseVibration.WHEN_INAUDIBLE, call, muted, zero))
        }
    }

    @Test
    fun `a noise is reported only while the sound cannot be heard`() {
        val alert = NoiseAlert()
        assertFalse(alert.update(0, active = false, loudestDbfs = -10.0))
        assertTrue(alert.update(1_000, active = true, loudestDbfs = -10.0))
    }

    @Test
    fun `a quiet room is no noise`() {
        val alert = NoiseAlert()
        assertFalse(alert.update(0, active = true, loudestDbfs = -69.0))
        assertFalse(alert.update(1_000, active = true, loudestDbfs = -40.1))
        assertFalse(alert.update(2_000, active = true, loudestDbfs = Double.NaN))
        assertFalse(alert.update(3_000, active = true, loudestDbfs = Double.NEGATIVE_INFINITY))
        assertTrue(alert.update(4_000, active = true, loudestDbfs = -40.0))
    }

    @Test
    fun `lasting crying does not vibrate without end`() {
        val alert = NoiseAlert(gapMs = 4_000)
        assertTrue(alert.update(0, active = true, loudestDbfs = -20.0))
        assertFalse(alert.update(1_000, active = true, loudestDbfs = -20.0))
        assertFalse(alert.update(3_999, active = true, loudestDbfs = -20.0))
        assertTrue(alert.update(4_000, active = true, loudestDbfs = -20.0))
    }

    @Test
    fun `a new call starts without a wait`() {
        val alert = NoiseAlert(gapMs = 4_000)
        assertTrue(alert.update(0, active = true, loudestDbfs = -20.0))
        assertFalse(alert.update(1_000, active = false, loudestDbfs = -20.0))
        assertTrue(alert.update(1_500, active = true, loudestDbfs = -20.0))
    }
}
