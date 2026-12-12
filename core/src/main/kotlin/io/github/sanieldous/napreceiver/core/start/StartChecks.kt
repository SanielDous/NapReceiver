package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.settings.AppSettings

/** What the phone looks like at the moment monitoring is about to start. */
public data class DeviceState(
    /** Media volume in percent of its maximum. */
    val mediaVolumePercent: Int,
    /** Alarm volume in percent of its maximum. The alarm on connection loss plays at this volume. */
    val alarmVolumePercent: Int,
    /** Media sound goes to a Bluetooth device. */
    val bluetoothOutput: Boolean,
    /** Android may put the app to sleep to save battery. */
    val batteryOptimized: Boolean,
    /** Null if the phone does not tell. */
    val batteryPercent: Int?,
    val charging: Boolean,
    /** N5a: always true before Android 17. */
    val localNetworkAllowed: Boolean,
    val notificationsAllowed: Boolean,
    /**
     * G3: Android lets the alarm screen open over the lock screen (full-screen notifications).
     * Always true before Android 14.
     */
    val fullScreenAllowed: Boolean = true,
)

/**
 * Something the user should know before monitoring starts. [blocking] problems make monitoring
 * impossible; with the others the user may start anyway. [fixable] ones have a way out that the
 * app can open.
 */
public enum class StartProblem(public val blocking: Boolean, public val fixable: Boolean) {
    /** N5a: without it the camera cannot be reached at all. */
    LOCAL_NETWORK_DENIED(blocking = true, fixable = true),

    /** With the alarm volume at zero an outage only vibrates. */
    ALARM_VOLUME_OFF(blocking = false, fixable = true),

    /** Without notifications the state and the alarm screen cannot be shown. */
    NOTIFICATIONS_DENIED(blocking = false, fixable = true),

    /**
     * G3: the alarm still sounds, but on the lock screen only a notification appears instead of
     * the alarm screen.
     */
    FULL_SCREEN_DENIED(blocking = false, fixable = true),

    /** F27 */
    MEDIA_VOLUME_LOW(blocking = false, fixable = true),

    /** F27 */
    BLUETOOTH_OUTPUT(blocking = false, fixable = false),

    /** F29 */
    BATTERY_OPTIMIZED(blocking = false, fixable = true),

    /** F28, at the start. */
    BATTERY_LOW(blocking = false, fixable = false),
}

/** F27 to F29 and N5a: the checks before monitoring starts, most severe first. */
public object StartChecks {

    public fun problems(state: DeviceState, settings: AppSettings): List<StartProblem> = buildList {
        if (!state.localNetworkAllowed) add(StartProblem.LOCAL_NETWORK_DENIED)
        if (state.alarmVolumePercent <= 0) add(StartProblem.ALARM_VOLUME_OFF)
        if (!state.notificationsAllowed) add(StartProblem.NOTIFICATIONS_DENIED)
        if (fullScreenMissing(state)) add(StartProblem.FULL_SCREEN_DENIED)
        if (state.batteryOptimized) add(StartProblem.BATTERY_OPTIMIZED)
        val lowVolume = settings.lowMediaVolumePercent
        if (lowVolume != null && state.mediaVolumePercent < lowVolume) add(StartProblem.MEDIA_VOLUME_LOW)
        if (settings.warnOnBluetoothOutput && state.bluetoothOutput) add(StartProblem.BLUETOOTH_OUTPUT)
        val lowBattery = settings.lowBatteryPercent
        val battery = state.batteryPercent
        if (lowBattery != null && battery != null && battery < lowBattery && !state.charging) {
            add(StartProblem.BATTERY_LOW)
        }
    }

    /**
     * G3: worth saying only while notifications are allowed. Without them no notification shows
     * at all, and the problem with notifications already says that the alarm screen cannot open.
     */
    public fun fullScreenMissing(state: DeviceState): Boolean = state.notificationsAllowed && !state.fullScreenAllowed
}
