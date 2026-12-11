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
    fun `the state says whether the monitor is heard, and the user's mute wins over a call`() {
        assertEquals(Hearing.HEARD, Hearing.of(mutedByUser = false, callHolds = false, volume = 1f))
        assertEquals(Hearing.MUTED, Hearing.of(mutedByUser = true, callHolds = false, volume = 0f))
        assertEquals(Hearing.MUTED, Hearing.of(mutedByUser = true, callHolds = true, volume = 0f))
        assertEquals(Hearing.PAUSED_FOR_CALL, Hearing.of(mutedByUser = false, callHolds = true, volume = 0f))
        assertEquals(Hearing.QUIETER_FOR_CALL, Hearing.of(mutedByUser = false, callHolds = true, volume = MonitorVolume.DUCKED))
    }

    @Test
    fun `a silent player is never called heard`() {
        // Whatever made the player silent, it is said.
        assertEquals(Hearing.MUTED, Hearing.of(mutedByUser = false, callHolds = false, volume = 0f))
        // The user asked for the sound during a call: the monitor plays.
        assertEquals(Hearing.HEARD, Hearing.of(mutedByUser = false, callHolds = false, volume = 1f))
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
    fun `nothing is reported while it is not wanted`() {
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

    @Test
    fun `a noise that lasts buzzes three times and then once a minute`() {
        val alert = NoiseAlert(gapMs = 4_000, burst = 3, longGapMs = 60_000, quietMs = 10_000)
        val buzzes = (0..200).map { it * 1_000L }.filter { alert.update(it, active = true, loudestDbfs = -20.0) }
        assertEquals(listOf(0L, 4_000L, 8_000L, 68_000L, 128_000L, 188_000L), buzzes)
    }

    @Test
    fun `after a quiet while a new noise is reported at once and in full`() {
        val alert = NoiseAlert(gapMs = 4_000, burst = 3, longGapMs = 60_000, quietMs = 10_000)
        (0..20).forEach { alert.update(it * 1_000L, active = true, loudestDbfs = -20.0) }
        // Quiet from second 21 on; ten seconds after the last noise the count starts again.
        (21..29).forEach { assertFalse(alert.update(it * 1_000L, active = true, loudestDbfs = -60.0)) }
        val buzzes = (30..45).map { it * 1_000L }.filter { alert.update(it, active = true, loudestDbfs = -20.0) }
        assertEquals(listOf(30_000L, 34_000L, 38_000L), buzzes)
    }

    @Test
    fun `short breaks in crying do not start the count again`() {
        val alert = NoiseAlert(gapMs = 4_000, burst = 3, longGapMs = 60_000, quietMs = 10_000)
        val buzzes = (0..80).map { it * 1_000L }.filter { second ->
            // Five seconds of noise, five of quiet, again and again.
            alert.update(second, active = true, loudestDbfs = if ((second / 5_000) % 2 == 0L) -20.0 else -60.0)
        }
        assertEquals(listOf(0L, 4_000L, 10_000L, 70_000L), buzzes)
    }
}
