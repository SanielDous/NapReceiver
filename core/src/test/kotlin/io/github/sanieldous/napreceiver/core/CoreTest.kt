package io.github.sanieldous.napreceiver.core

import io.github.sanieldous.napreceiver.core.audio.AudioLevel
import io.github.sanieldous.napreceiver.core.gate.AlwaysAllowedGate
import io.github.sanieldous.napreceiver.core.gate.GateDecision
import io.github.sanieldous.napreceiver.core.reconnect.ReconnectPolicy
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CallBehavior
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.settings.NoiseVibration
import io.github.sanieldous.napreceiver.core.settings.OtherAudioBehavior
import io.github.sanieldous.napreceiver.core.settings.SettingsSpec
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogConfig
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ReconnectPolicyTest {

    @Test
    fun `F16 delays are 1 2 4 8 and then 10 seconds forever`() {
        val policy = ReconnectPolicy()
        assertEquals(
            listOf(1, 2, 4, 8, 10, 10, 10).map { it.seconds },
            (1..7).map(policy::delayBefore),
        )
        assertEquals(10.seconds, policy.delayBefore(1_000_000))
    }

    @Test
    fun `longest delay follows the setting`() {
        assertEquals(listOf(1, 2, 4, 5, 5).map { it.seconds }, (1..5).map(ReconnectPolicy(5.seconds)::delayBefore))
        assertEquals(60.seconds, ReconnectPolicy(60.seconds).delayBefore(8))
    }

    @Test
    fun `F18a hint needs repeated failures and a reachable camera`() {
        val policy = ReconnectPolicy()
        assertFalse(policy.suggestsConnectionLimit(failedAttempts = 2, cameraReachable = true))
        assertTrue(policy.suggestsConnectionLimit(failedAttempts = 3, cameraReachable = true))
        assertFalse(policy.suggestsConnectionLimit(failedAttempts = 50, cameraReachable = false))
    }
}

/** S8: pins defaults and limits to spec section 14. Change the spec first, then this test. */
class SettingsDefaultsTest {

    @Test
    fun `14_2 basic defaults`() {
        val s = AppSettings()
        assertEquals(30, s.gracePeriodSeconds)
        assertNull(s.alarmSoundUri)
        assertEquals(AlarmVolume.SYSTEM, s.alarmVolume)
        assertTrue(s.alarmVibration)
        assertEquals(OtherAudioBehavior.PLAY_ALONGSIDE, s.otherAudioBehavior)
        assertEquals(15, s.lowBatteryPercent)
        assertEquals(Theme.DARK, s.theme)
    }

    @Test
    fun `14_3 advanced defaults`() {
        val s = AppSettings()
        assertEquals(5, s.detectionTimeSeconds)
        assertTrue(s.silenceAlarmOnReconnect)
        assertEquals(5, s.alarmRampSeconds)
        assertEquals(5, s.alarmRepeatMinutes)
        assertEquals(10, s.maxReconnectDelaySeconds)
        assertEquals(30, s.lowMediaVolumePercent)
        assertEquals(30, s.silenceHintMinutes)
        assertTrue(s.warnOnBluetoothOutput)
        assertEquals(CallBehavior.PAUSE_AND_RESUME, s.callBehavior)
        assertEquals(NoiseVibration.WHEN_INAUDIBLE, s.noiseVibration)
        assertTrue(s.keepScreenOnWithVideo)
        assertTrue(s.levelInNotification)
        assertFalse(s.startAfterBoot)
        assertFalse(s.diagnosticLog)
        assertFalse(s.notificationPicture)
        assertFalse(s.pictureOnLockScreen)
        assertTrue(s.pictureFollowsZoom)
        assertFalse(s.pictureInPicture)
        assertFalse(s.vpnOverMobileData)
    }

    @Test
    fun `camera defaults`() {
        val c = CameraSettings(name = "Camera", mainUrl = "rtsp://192.0.2.10:554/stream1")
        assertEquals("", c.backgroundUrl)
        assertEquals("rtsp://192.0.2.10:554/stream1", c.effectiveBackgroundUrl)
        assertFalse(c.audioOnlyInBackground)
        assertNull(c.noiseGateDbfs)
        assertEquals(0, c.gainDb)
        assertEquals("rtsp://192.0.2.10:554/stream2", c.copy(backgroundUrl = "rtsp://192.0.2.10:554/stream2").effectiveBackgroundUrl)
    }

    @Test
    fun `limits match the specification`() {
        fun range(min: Int, max: Int) = min to max
        assertEquals(range(10, 120), SettingsSpec.gracePeriodSeconds.run { min to max })
        assertEquals(range(-60, -20), SettingsSpec.noiseGateDbfs.run { min to max })
        assertEquals(range(0, 20), SettingsSpec.gainDb.run { min to max })
        assertEquals(range(5, 30), SettingsSpec.lowBatteryPercent.run { min to max })
        assertEquals(range(3, 15), SettingsSpec.detectionTimeSeconds.run { min to max })
        assertEquals(range(5, 30), SettingsSpec.alarmRampSeconds.run { min to max })
        assertEquals(range(1, 30), SettingsSpec.alarmRepeatMinutes.run { min to max })
        assertEquals(range(5, 60), SettingsSpec.maxReconnectDelaySeconds.run { min to max })
        assertEquals(range(10, 50), SettingsSpec.lowMediaVolumePercent.run { min to max })
        assertEquals(range(10, 240), SettingsSpec.silenceHintMinutes.run { min to max })
    }

    @Test
    fun `F29a the silence hint setting stays within its limits`() {
        assertEquals(10, AppSettings(silenceHintMinutes = 0).coerced().silenceHintMinutes)
        assertEquals(240, AppSettings(silenceHintMinutes = 999).coerced().silenceHintMinutes)
        assertNull(AppSettings(silenceHintMinutes = null).coerced().silenceHintMinutes)
        assertEquals(30.minutes, AppSettings().silenceHintAfter)
        assertEquals(10.minutes, AppSettings(silenceHintMinutes = 0).silenceHintAfter)
        assertNull(AppSettings(silenceHintMinutes = null).silenceHintAfter)
    }

    @Test
    fun `S5 values outside the limits are forced back`() {
        val s = AppSettings(gracePeriodSeconds = 100_000, detectionTimeSeconds = 0, lowBatteryPercent = null).coerced()
        assertEquals(120, s.gracePeriodSeconds)
        assertEquals(3, s.detectionTimeSeconds)
        assertNull(s.lowBatteryPercent)
        assertEquals(20, CameraSettings("c", "rtsp://192.0.2.10/s", gainDb = 99).coerced().gainDb)
    }

    @Test
    fun `default settings produce the default watchdog timings`() {
        assertEquals(WatchdogConfig(), AppSettings().toWatchdogConfig())
        assertEquals(
            WatchdogConfig(3.seconds, 120.seconds, 1.minutes, false),
            AppSettings(
                detectionTimeSeconds = 1,
                gracePeriodSeconds = 500,
                alarmRepeatMinutes = 0,
                silenceAlarmOnReconnect = false,
            ).toWatchdogConfig(),
        )
    }
}

class AudioLevelTest {

    private fun sine(frequency: Double, amplitude: Double, sampleRate: Int = 8000, samples: Int = 8000) =
        ShortArray(samples) { (amplitude * sin(2 * PI * frequency * it / sampleRate)).roundToInt().toShort() }

    @Test
    fun `silence reads the floor value`() {
        assertEquals(AudioLevel.SILENCE_DBFS, AudioLevel.rmsDbfs(ShortArray(800)))
        assertEquals(AudioLevel.SILENCE_DBFS, AudioLevel.rmsDbfs(ShortArray(0)))
    }

    @Test
    fun `F30 sine level is measured in dBFS`() {
        assertEquals(0.0, AudioLevel.rmsDbfs(sine(440.0, 32767.0)), 0.05)
        assertEquals(-20.0, AudioLevel.rmsDbfs(sine(440.0, 3276.8)), 0.05)
    }

    @Test
    fun `T2 tone detector finds the test tone and not its neighbours`() {
        val tone = sine(1000.0, 3276.8)
        assertEquals(-20.0, AudioLevel.toneDbfs(tone, 8000, 1000.0), 0.1)
        assertTrue(AudioLevel.toneDbfs(tone, 8000, 1500.0) < -60.0)
        assertTrue(AudioLevel.toneDbfs(ShortArray(8000), 8000, 1000.0) <= -90.0)
    }

    @Test
    fun `F32 gain amplifies and clips`() {
        val quiet = sine(440.0, 1000.0)
        AudioLevel.applyGain(quiet, 20.0)
        assertEquals(10_000.0, quiet.max().toDouble(), 2.0)
        val loud = shortArrayOf(30_000, -30_000)
        AudioLevel.applyGain(loud, 20.0)
        assertEquals(listOf(Short.MAX_VALUE, Short.MIN_VALUE), loud.toList())
    }
}

class MonitoringGateTest {
    @Test
    fun `M9 version 1 always allows monitoring`() {
        assertEquals(GateDecision.Allowed, AlwaysAllowedGate.mayStartMonitoring())
    }
}
