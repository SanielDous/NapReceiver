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
    /**
     * The phone does not let apps change its volume (Android's `isVolumeFixed`): neither "turn up"
     * nor "always at full volume" can raise the alarm volume then.
     */
    val volumeFixed: Boolean = false,
    /**
     * The user switched off the notification channel of the alarm in Android's settings, or turned
     * it below high importance, while notifications as a whole are allowed: the alarm still sounds,
     * but the alarm screen does not appear.
     */
    val alarmChannelBlocked: Boolean = false,
    /**
     * A channel with a message that matters for safety is switched off: that monitoring did not
     * start (notices), or the notice that rings when monitoring ended and the app cannot sound the
     * alarm (turned down so that it no longer rings, or off).
     */
    val noticeChannelsBlocked: Boolean = false,
    /**
     * Issue #261, point 2: "Do not disturb", as it stands now, silences alarms (total silence, or
     * priority mode without alarms), see `DoNotDisturb.silencesAlarms`.
     */
    val alarmsSilencedByDnd: Boolean = false,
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

    /**
     * Issue #93: the alarm volume is below half or at zero, and the phone does not let the app
     * change it, neither now nor for an alarm.
     */
    ALARM_VOLUME_FIXED(blocking = false, fixable = false),

    /** Without notifications the state and the alarm screen cannot be shown. */
    NOTIFICATIONS_DENIED(blocking = false, fixable = true),

    /**
     * The notifications of the alarm are switched off or turned down on their own: the alarm still
     * sounds, but the alarm screen does not appear.
     */
    ALARM_CHANNEL_BLOCKED(blocking = false, fixable = true),

    /**
     * A channel with a message that matters for safety is switched off: "monitoring did not start"
     * (F22a), or the notice that rings when monitoring ended without the app (F41).
     */
    NOTICE_CHANNELS_BLOCKED(blocking = false, fixable = true),

    /**
     * G3: the alarm still sounds, but on the lock screen only a notification appears instead of
     * the alarm screen.
     */
    FULL_SCREEN_DENIED(blocking = false, fixable = true),

    /**
     * F23, F27 (issue #261, point 2): "Do not disturb" silences alarms, the alarm on connection
     * loss among them, its tone and its vibration. Not blocking: the user may have set it so on purpose, and a schedule may end
     * it before night. The way out is the page of "Do not disturb" in Android's settings.
     */
    ALARMS_SILENCED_BY_DND(blocking = false, fixable = true),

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
        alarmProblem(state, settings)?.let(::add)
        if (!state.notificationsAllowed) add(StartProblem.NOTIFICATIONS_DENIED)
        if (alarmChannelOff(state)) add(StartProblem.ALARM_CHANNEL_BLOCKED)
        if (state.notificationsAllowed && state.noticeChannelsBlocked) add(StartProblem.NOTICE_CHANNELS_BLOCKED)
        if (fullScreenMissing(state)) add(StartProblem.FULL_SCREEN_DENIED)
        if (state.batteryOptimized) add(StartProblem.BATTERY_OPTIMIZED)
        val lowVolume = settings.lowMediaVolumePercent
        if (lowVolume != null && state.mediaVolumePercent < lowVolume) add(StartProblem.MEDIA_VOLUME_LOW)
        if (settings.warnOnBluetoothOutput && state.bluetoothOutput) add(StartProblem.BLUETOOTH_OUTPUT)
        if (batteryLow(state.batteryPercent, state.charging, settings.lowBatteryPercent)) add(StartProblem.BATTERY_LOW)
    }

    /**
     * F28: the battery of the phone is below the limit of the settings and the phone is not on the
     * charger. The same rule warns before a start and gives the battery on the home screen its
     * warning look (issue #114). False while the warning is switched off or the phone does not
     * tell its level.
     */
    public fun batteryLow(percent: Int?, charging: Boolean, lowBatteryPercent: Int?): Boolean =
        lowBatteryPercent != null && percent != null && percent < lowBatteryPercent && !charging

    /**
     * Below this share of its maximum the alarm volume counts as low (issue #93, decision of
     * 12.12.2026). The way out raises it further, to the level that wakes.
     */
    public const val LOW_ALARM_VOLUME_PERCENT: Int = 50

    /**
     * What the alarm volume of the phone means for an alarm, the same at the start and in the
     * setup. At zero it always warns, whatever the settings say, because a phone may refuse to
     * raise it. Below half it warns unless the warning is switched off, or the alarm always plays
     * at full volume (section 14.2): the app sets the maximum for every alarm then. That needs a
     * phone that lets apps change the volume; on one that does not, nothing can raise it, and the
     * warning has no way out.
     */
    public fun alarmVolumeProblem(state: DeviceState, settings: AppSettings): StartProblem? {
        val percent = state.alarmVolumePercent
        val zero = percent <= 0
        return when {
            percent >= LOW_ALARM_VOLUME_PERCENT -> null
            !zero && !settings.warnOnLowAlarmVolume -> null
            state.volumeFixed -> StartProblem.ALARM_VOLUME_FIXED
            zero -> StartProblem.ALARM_VOLUME_OFF
            settings.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM -> null
            else -> StartProblem.ALARM_VOLUME_LOW
        }
    }

    /**
     * What decides whether the alarm is heard at all, the same at the start and in the setup's
     * test alarm. A mode of "Do not disturb" that silences alarms comes first and stands alone
     * (review of #284, S1): Android then reports the alarm volume as zero and refuses to raise it,
     * so "the alarm volume is off, the phone only vibrates" with "turn up" would be wrong twice.
     */
    public fun alarmProblem(state: DeviceState, settings: AppSettings): StartProblem? =
        if (state.alarmsSilencedByDnd) StartProblem.ALARMS_SILENCED_BY_DND else alarmVolumeProblem(state, settings)

    /**
     * G3: worth saying only while notifications are allowed. Without them no notification shows
     * at all, and the problem with notifications already says that the alarm screen cannot open.
     */
    public fun fullScreenMissing(state: DeviceState): Boolean =
        state.notificationsAllowed && !state.alarmChannelBlocked && !state.fullScreenAllowed

    /**
     * Worth saying only while notifications as a whole are allowed: otherwise the problem with
     * notifications says it already. A blocked channel opens no alarm screen either, so the missing
     * full-screen permission is not said beside it.
     */
    public fun alarmChannelOff(state: DeviceState): Boolean = state.notificationsAllowed && state.alarmChannelBlocked
}
