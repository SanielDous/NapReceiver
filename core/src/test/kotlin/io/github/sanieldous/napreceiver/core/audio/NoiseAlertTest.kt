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
    fun `a silent player counts as muted also without the user's mute or a call`() {
        assertEquals(Hearing.MUTED, Hearing.of(mutedByUser = false, callHolds = false, volume = 0f))
    }

    @Test
    fun `a media volume of zero is not heard, and what the app set itself is said first`() {
        assertEquals(Hearing.VOLUME_ZERO, Hearing.of(mutedByUser = false, callHolds = false, volume = 1f, mediaVolumeZero = true))
        assertEquals(Hearing.MUTED, Hearing.of(mutedByUser = true, callHolds = false, volume = 0f, mediaVolumeZero = true))
        assertEquals(Hearing.PAUSED_FOR_CALL, Hearing.of(mutedByUser = false, callHolds = true, volume = 0f, mediaVolumeZero = true))
        assertEquals(Hearing.HEARD, Hearing.of(mutedByUser = false, callHolds = false, volume = 1f, mediaVolumeZero = false))
    }

    @Test
    fun `sound asked for during a call is not promised as heard, and a media volume of zero comes first`() {
        assertEquals(
            Hearing.SOUND_ON_DURING_CALL,
            Hearing.of(mutedByUser = false, callHolds = false, volume = 1f, inCall = true),
        )
        assertEquals(
            Hearing.VOLUME_ZERO,
            Hearing.of(mutedByUser = false, callHolds = false, volume = 1f, mediaVolumeZero = true, inCall = true),
        )
        assertEquals(Hearing.MUTED, Hearing.of(mutedByUser = true, callHolds = false, volume = 0f, inCall = true))
        assertEquals(Hearing.PAUSED_FOR_CALL, Hearing.of(mutedByUser = false, callHolds = true, volume = 0f, inCall = true))
        // After the call the sound counts as heard again.
        assertEquals(Hearing.HEARD, Hearing.of(mutedByUser = false, callHolds = false, volume = 1f, inCall = false))
    }

    @Test
    fun `a call that only turns the monitor down gives way to a media volume of zero`() {
        // Turned down to a fifth of nothing is nothing: the state says the volume and offers to raise it.
        assertEquals(
            Hearing.VOLUME_ZERO,
            Hearing.of(mutedByUser = false, callHolds = true, volume = MonitorVolume.DUCKED, mediaVolumeZero = true, inCall = true),
        )
        assertEquals(
            Hearing.QUIETER_FOR_CALL,
            Hearing.of(mutedByUser = false, callHolds = true, volume = MonitorVolume.DUCKED, mediaVolumeZero = false, inCall = true),
        )
        // A call that pauses the monitor keeps it silent first, and the user's own mute comes before all.
        assertEquals(
            Hearing.PAUSED_FOR_CALL,
            Hearing.of(mutedByUser = false, callHolds = true, volume = 0f, mediaVolumeZero = true, inCall = true),
        )
        assertEquals(
            Hearing.MUTED,
            Hearing.of(mutedByUser = true, callHolds = true, volume = 0f, mediaVolumeZero = true, inCall = true),
        )
    }

    @Test
    fun `whenever the media volume is at zero, the default setting reports a noise by a vibration`() {
        // The card and the app say "vibrates on a noise" from the same check (section 8.1).
        assertTrue(
            NoiseReport.active(
                NoiseVibration.WHEN_INAUDIBLE,
                inCall = false,
                mutedByUser = false,
                mediaVolumeZero = true,
                connected = true,
                measurable = true,
                alarm = false,
            ),
        )
    }

    @Test
    fun `a noise vibrates only while connected, measurable, without an alarm, and as the setting says`() {
        val modes = NoiseVibration.entries
        val bools = listOf(false, true)
        for (mode in modes) for (call in bools) for (muted in bools) for (zero in bools)
            for (connected in bools) for (measurable in bools) for (alarm in bools) {
                val expected = connected && measurable && !alarm && when (mode) {
                    NoiseVibration.ALWAYS -> true
                    NoiseVibration.NEVER -> false
                    NoiseVibration.WHEN_INAUDIBLE -> call || muted || zero
                }
                assertEquals(
                    expected,
                    NoiseReport.active(mode, call, muted, zero, connected, measurable, alarm),
                    "mode $mode, call $call, muted $muted, volume zero $zero, connected $connected, " +
                        "measurable $measurable, alarm $alarm",
                )
            }
    }

    @Test
    fun `a mode of do not disturb that silences alarms drops the vibration, so none is promised`() {
        // Review of #284, M1: Android drops every vibration with the usage of an alarm then.
        for (mode in NoiseVibration.entries) {
            assertFalse(
                NoiseReport.active(
                    mode,
                    inCall = false,
                    mutedByUser = false,
                    mediaVolumeZero = true,
                    connected = true,
                    measurable = true,
                    alarm = false,
                    vibrationSilenced = true,
                ),
                mode.name,
            )
        }
    }

    @Test
    fun `while muted and connected the setting alone decides`() {
        fun active(mode: NoiseVibration) = NoiseReport.active(
            mode, inCall = false, mutedByUser = true, mediaVolumeZero = false,
            connected = true, measurable = true, alarm = false,
        )
        assertTrue(active(NoiseVibration.ALWAYS))
        assertTrue(active(NoiseVibration.WHEN_INAUDIBLE))
        assertFalse(active(NoiseVibration.NEVER))
    }

    @Test
    fun `nothing vibrates while the alarm sounds, during an outage or without a measurable level`() {
        val base = { connected: Boolean, measurable: Boolean, alarm: Boolean ->
            NoiseReport.active(NoiseVibration.ALWAYS, true, true, true, connected, measurable, alarm)
        }
        assertTrue(base(true, true, false))
        assertFalse(base(true, true, true))
        assertFalse(base(false, true, false))
        assertFalse(base(true, false, false))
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
