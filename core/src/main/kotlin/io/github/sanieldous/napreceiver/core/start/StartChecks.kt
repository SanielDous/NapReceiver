package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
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

    /** Issue #93: with the alarm volume below half an outage is quiet and may not wake anybody. */
    ALARM_VOLUME_LOW(blocking = false, fixable = true),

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
        alarmVolumeProblem(state, settings)?.let(::add)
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
     * Below this share of its maximum the alarm volume counts as low (issue #93, decision of
     * 12.12.2026). The way out raises it further, to the level that wakes.
     */
    public const val LOW_ALARM_VOLUME_PERCENT: Int = 50

    /**
     * What the alarm volume of the phone means for an alarm, the same at the start and in the
     * setup: at zero the alarm only vibrates, whatever the settings say, because the app cannot
     * be sure to raise it (a phone may refuse). A low volume is no problem while the alarm is
     * always played at full volume (section 14.2): the app sets the maximum for every alarm then.
     */
    public fun alarmVolumeProblem(state: DeviceState, settings: AppSettings): StartProblem? = when {
        state.alarmVolumePercent <= 0 -> StartProblem.ALARM_VOLUME_OFF
        settings.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM -> null
        state.alarmVolumePercent < LOW_ALARM_VOLUME_PERCENT -> StartProblem.ALARM_VOLUME_LOW
        else -> null
    }

    /**
     * G3: worth saying only while notifications are allowed. Without them no notification shows
     * at all, and the problem with notifications already says that the alarm screen cannot open.
     */
    public fun fullScreenMissing(state: DeviceState): Boolean = state.notificationsAllowed && !state.fullScreenAllowed
}
