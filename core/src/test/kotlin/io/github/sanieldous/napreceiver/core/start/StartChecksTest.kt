package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StartChecksTest {

    private val fine = DeviceState(
        mediaVolumePercent = 80,
        alarmVolumePercent = 70,
        bluetoothOutput = false,
        batteryOptimized = false,
        batteryPercent = 90,
        charging = false,
        localNetworkAllowed = true,
        notificationsAllowed = true,
    )
    private val settings = AppSettings()

    @Test
    fun `a phone that is ready has no problems`() {
        assertEquals(emptyList(), StartChecks.problems(fine, settings))
    }

    @Test
    fun `the battery is low below the limit and off the charger only`() {
        assertTrue(StartChecks.batteryLow(percent = 14, charging = false, lowBatteryPercent = 15))
        assertFalse(StartChecks.batteryLow(percent = 15, charging = false, lowBatteryPercent = 15))
        assertFalse(StartChecks.batteryLow(percent = 14, charging = true, lowBatteryPercent = 15))
        assertFalse(StartChecks.batteryLow(percent = 14, charging = false, lowBatteryPercent = null))
        assertFalse(StartChecks.batteryLow(percent = null, charging = false, lowBatteryPercent = 15))
        // The check before a start follows the same rule.
        assertEquals(listOf(StartProblem.BATTERY_LOW), StartChecks.problems(fine.copy(batteryPercent = 14), settings))
        assertEquals(emptyList(), StartChecks.problems(fine.copy(batteryPercent = 14, charging = true), settings))
    }

    @Test
    fun `a missing permission for the local network blocks the start`() {
        val problems = StartChecks.problems(fine.copy(localNetworkAllowed = false), settings)
        assertEquals(listOf(StartProblem.LOCAL_NETWORK_DENIED), problems)
        assertTrue(problems.single().blocking)
    }

    @Test
    fun `an alarm volume of zero warns`() {
        assertEquals(listOf(StartProblem.ALARM_VOLUME_OFF), StartChecks.problems(fine.copy(alarmVolumePercent = 0), settings))
        // Zero keeps its own, stronger warning, not the one for a low volume as well.
        assertEquals(StartProblem.ALARM_VOLUME_OFF, StartChecks.alarmVolumeProblem(fine.copy(alarmVolumePercent = 0), settings))
    }

    @Test
    fun `an alarm volume below half warns that it is low, half itself does not`() {
        assertEquals(listOf(StartProblem.ALARM_VOLUME_LOW), StartChecks.problems(fine.copy(alarmVolumePercent = 1), settings))
        assertEquals(listOf(StartProblem.ALARM_VOLUME_LOW), StartChecks.problems(fine.copy(alarmVolumePercent = 49), settings))
        assertEquals(emptyList(), StartChecks.problems(fine.copy(alarmVolumePercent = 50), settings))
        assertEquals(emptyList(), StartChecks.problems(fine.copy(alarmVolumePercent = 100), settings))
        val low = StartProblem.ALARM_VOLUME_LOW
        assertFalse(low.blocking)
        assertTrue(low.fixable)
    }

    @Test
    fun `with the alarm always at full volume a low alarm volume does not warn, zero still does`() {
        val maximum = settings.copy(alarmVolume = AlarmVolume.ALWAYS_MAXIMUM)
        assertEquals(emptyList(), StartChecks.problems(fine.copy(alarmVolumePercent = 1), maximum))
        assertEquals(emptyList(), StartChecks.problems(fine.copy(alarmVolumePercent = 49), maximum))
        assertEquals(null, StartChecks.alarmVolumeProblem(fine.copy(alarmVolumePercent = 1), maximum))
        assertEquals(listOf(StartProblem.ALARM_VOLUME_OFF), StartChecks.problems(fine.copy(alarmVolumePercent = 0), maximum))
        // The setting of the phone itself warns as before.
        assertEquals(
            StartProblem.ALARM_VOLUME_LOW,
            StartChecks.alarmVolumeProblem(fine.copy(alarmVolumePercent = 1), settings.copy(alarmVolume = AlarmVolume.SYSTEM)),
        )
    }

    @Test
    fun `the warning about a low alarm volume can be switched off, the one about zero cannot`() {
        val quiet = settings.copy(warnOnLowAlarmVolume = false)
        assertEquals(emptyList(), StartChecks.problems(fine.copy(alarmVolumePercent = 20), quiet))
        assertEquals(listOf(StartProblem.ALARM_VOLUME_OFF), StartChecks.problems(fine.copy(alarmVolumePercent = 0), quiet))
        assertTrue(settings.warnOnLowAlarmVolume, "on by default")
    }

    @Test
    fun `on a phone with a fixed volume full volume cannot help, and nothing can be fixed`() {
        val fixed = fine.copy(volumeFixed = true)
        val maximum = settings.copy(alarmVolume = AlarmVolume.ALWAYS_MAXIMUM)
        assertEquals(listOf(StartProblem.ALARM_VOLUME_FIXED), StartChecks.problems(fixed.copy(alarmVolumePercent = 20), maximum))
        assertEquals(listOf(StartProblem.ALARM_VOLUME_FIXED), StartChecks.problems(fixed.copy(alarmVolumePercent = 20), settings))
        assertEquals(listOf(StartProblem.ALARM_VOLUME_FIXED), StartChecks.problems(fixed.copy(alarmVolumePercent = 0), maximum))
        assertEquals(emptyList(), StartChecks.problems(fixed.copy(alarmVolumePercent = 50), maximum))
        // Switched off, only zero still warns.
        val quiet = settings.copy(warnOnLowAlarmVolume = false)
        assertEquals(emptyList(), StartChecks.problems(fixed.copy(alarmVolumePercent = 20), quiet))
        assertEquals(listOf(StartProblem.ALARM_VOLUME_FIXED), StartChecks.problems(fixed.copy(alarmVolumePercent = 0), quiet))
        assertFalse(StartProblem.ALARM_VOLUME_FIXED.fixable)
        assertFalse(StartProblem.ALARM_VOLUME_FIXED.blocking)
    }

    @Test
    fun `a low alarm volume stands where the alarm volume at zero stands`() {
        val state = fine.copy(alarmVolumePercent = 20, notificationsAllowed = false, localNetworkAllowed = false)
        assertEquals(
            listOf(StartProblem.LOCAL_NETWORK_DENIED, StartProblem.ALARM_VOLUME_LOW, StartProblem.NOTIFICATIONS_DENIED),
            StartChecks.problems(state, settings),
        )
    }

    @Test
    fun `a missing permission for full-screen notifications warns and can be fixed`() {
        val problems = StartChecks.problems(fine.copy(fullScreenAllowed = false), settings)
        assertEquals(listOf(StartProblem.FULL_SCREEN_DENIED), problems)
        assertFalse(problems.single().blocking)
        assertTrue(problems.single().fixable)
        assertTrue(StartChecks.fullScreenMissing(fine.copy(fullScreenAllowed = false)))
        assertFalse(StartChecks.fullScreenMissing(fine))
    }

    @Test
    fun `without notifications only the notifications are named, not the full-screen permission`() {
        val state = fine.copy(notificationsAllowed = false, fullScreenAllowed = false)
        assertEquals(listOf(StartProblem.NOTIFICATIONS_DENIED), StartChecks.problems(state, settings))
        assertFalse(StartChecks.fullScreenMissing(state))
    }

    @Test
    fun `the full-screen permission comes after the notifications and before the battery`() {
        val state = fine.copy(alarmVolumePercent = 0, fullScreenAllowed = false, batteryOptimized = true)
        assertEquals(
            listOf(StartProblem.ALARM_VOLUME_OFF, StartProblem.FULL_SCREEN_DENIED, StartProblem.BATTERY_OPTIMIZED),
            StartChecks.problems(state, settings),
        )
    }

    @Test
    fun `a blocked channel of the alarm warns, can be fixed, and stands for the missing alarm screen`() {
        val state = fine.copy(alarmChannelBlocked = true, fullScreenAllowed = false)
        val problems = StartChecks.problems(state, settings)
        assertEquals(listOf(StartProblem.ALARM_CHANNEL_BLOCKED), problems)
        assertFalse(problems.single().blocking)
        assertTrue(problems.single().fixable)
        assertTrue(StartChecks.alarmChannelOff(state))
        assertFalse(StartChecks.fullScreenMissing(state))
    }

    @Test
    fun `without notifications a blocked channel of the alarm is not named on its own`() {
        val state = fine.copy(notificationsAllowed = false, alarmChannelBlocked = true)
        assertEquals(listOf(StartProblem.NOTIFICATIONS_DENIED), StartChecks.problems(state, settings))
        assertFalse(StartChecks.alarmChannelOff(state))
    }

    @Test
    fun `blocked channels of safety notices warn after the alarm channel, and not without notifications`() {
        val state = fine.copy(alarmChannelBlocked = true, noticeChannelsBlocked = true)
        assertEquals(
            listOf(StartProblem.ALARM_CHANNEL_BLOCKED, StartProblem.NOTICE_CHANNELS_BLOCKED),
            StartChecks.problems(state, settings),
        )
        assertFalse(StartProblem.NOTICE_CHANNELS_BLOCKED.blocking)
        assertTrue(StartProblem.NOTICE_CHANNELS_BLOCKED.fixable)
        assertEquals(
            listOf(StartProblem.NOTIFICATIONS_DENIED),
            StartChecks.problems(fine.copy(notificationsAllowed = false, noticeChannelsBlocked = true), settings),
        )
    }

    @Test
    fun `do not disturb that silences alarms warns without blocking and offers the setting`() {
        val problems = StartChecks.problems(fine.copy(alarmsSilencedByDnd = true), settings)
        assertEquals(listOf(StartProblem.ALARMS_SILENCED_BY_DND), problems)
        assertFalse(problems.single().blocking)
        assertTrue(problems.single().fixable)
        // No setting switches it off: a silent alarm is never wanted, also with every other warning off.
        val quiet = settings.copy(lowMediaVolumePercent = null, warnOnBluetoothOutput = false, lowBatteryPercent = null, warnOnLowAlarmVolume = false)
        assertEquals(listOf(StartProblem.ALARMS_SILENCED_BY_DND), StartChecks.problems(fine.copy(alarmsSilencedByDnd = true), quiet))
    }

    @Test
    fun `do not disturb that silences alarms stands in place of the alarm volume`() {
        // Android reports a silenced alarm stream as volume zero; the volume is not the cause then.
        val silenced = fine.copy(alarmVolumePercent = 0, alarmsSilencedByDnd = true, localNetworkAllowed = false)
        assertEquals(
            listOf(StartProblem.LOCAL_NETWORK_DENIED, StartProblem.ALARMS_SILENCED_BY_DND),
            StartChecks.problems(silenced, settings),
        )
        assertEquals(StartProblem.ALARMS_SILENCED_BY_DND, StartChecks.alarmProblem(silenced, settings))
        assertEquals(StartProblem.ALARMS_SILENCED_BY_DND, StartChecks.alarmProblem(silenced.copy(volumeFixed = true), settings))
        // Without it the alarm volume speaks for itself.
        assertEquals(StartProblem.ALARM_VOLUME_OFF, StartChecks.alarmProblem(silenced.copy(alarmsSilencedByDnd = false), settings))
    }

    @Test
    fun `only the local network blocks`() {
        assertEquals(listOf(StartProblem.LOCAL_NETWORK_DENIED), StartProblem.entries.filter { it.blocking })
    }

    @Test
    fun `media volume below the limit warns and the limit itself does not`() {
        assertEquals(
            listOf(StartProblem.MEDIA_VOLUME_LOW),
            StartChecks.problems(fine.copy(mediaVolumePercent = 29), settings),
        )
        assertEquals(emptyList(), StartChecks.problems(fine.copy(mediaVolumePercent = 30), settings))
    }

    @Test
    fun `warnings that are switched off stay away`() {
        val risky = fine.copy(mediaVolumePercent = 0, bluetoothOutput = true, batteryPercent = 3)
        val quiet = settings.copy(lowMediaVolumePercent = null, warnOnBluetoothOutput = false, lowBatteryPercent = null)
        assertEquals(emptyList(), StartChecks.problems(risky, quiet))
        assertEquals(
            listOf(StartProblem.MEDIA_VOLUME_LOW, StartProblem.BLUETOOTH_OUTPUT, StartProblem.BATTERY_LOW),
            StartChecks.problems(risky, settings),
        )
    }

    @Test
    fun `a low battery is no problem on the charger or when the level is unknown`() {
        assertEquals(listOf(StartProblem.BATTERY_LOW), StartChecks.problems(fine.copy(batteryPercent = 14), settings))
        assertEquals(emptyList(), StartChecks.problems(fine.copy(batteryPercent = 15), settings))
        assertEquals(emptyList(), StartChecks.problems(fine.copy(batteryPercent = 5, charging = true), settings))
        assertEquals(emptyList(), StartChecks.problems(fine.copy(batteryPercent = null), settings))
    }

    @Test
    fun `problems come most severe first`() {
        val everything = DeviceState(
            mediaVolumePercent = 0,
            alarmVolumePercent = 0,
            bluetoothOutput = true,
            batteryOptimized = true,
            batteryPercent = 1,
            charging = false,
            localNetworkAllowed = false,
            notificationsAllowed = false,
        )
        assertEquals(
            listOf(
                StartProblem.LOCAL_NETWORK_DENIED,
                StartProblem.ALARM_VOLUME_OFF,
                StartProblem.NOTIFICATIONS_DENIED,
                StartProblem.BATTERY_OPTIMIZED,
                StartProblem.MEDIA_VOLUME_LOW,
                StartProblem.BLUETOOTH_OUTPUT,
                StartProblem.BATTERY_LOW,
            ),
            StartChecks.problems(everything, settings),
        )
    }
}
