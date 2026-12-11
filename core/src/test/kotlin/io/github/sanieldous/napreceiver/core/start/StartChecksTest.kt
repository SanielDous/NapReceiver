package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.settings.AppSettings
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun `a missing permission for the local network blocks the start`() {
        val problems = StartChecks.problems(fine.copy(localNetworkAllowed = false), settings)
        assertEquals(listOf(StartProblem.LOCAL_NETWORK_DENIED), problems)
        assertTrue(problems.single().blocking)
    }

    @Test
    fun `an alarm volume of zero warns`() {
        assertEquals(listOf(StartProblem.ALARM_VOLUME_OFF), StartChecks.problems(fine.copy(alarmVolumePercent = 0), settings))
        assertEquals(emptyList(), StartChecks.problems(fine.copy(alarmVolumePercent = 1), settings))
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
