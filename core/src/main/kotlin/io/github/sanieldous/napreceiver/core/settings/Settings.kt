package io.github.sanieldous.napreceiver.core.settings

import io.github.sanieldous.napreceiver.core.watchdog.WatchdogConfig
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** An adjustable number with its default and its fixed limits (S2, S5). */
public data class IntSetting(val default: Int, val min: Int, val max: Int) {
    init {
        require(default in min..max)
    }

    public fun coerce(value: Int): Int = value.coerceIn(min, max)
}

/** A number that can also be switched off. `null` means off. */
public data class OptionalIntSetting(val default: Int?, val min: Int, val max: Int) {
    init {
        require(default == null || default in min..max)
    }

    public fun coerce(value: Int?): Int? = value?.coerceIn(min, max)
}

/**
 * S8: the one place where defaults and limits of spec section 14 live.
 * `SettingsDefaultsTest` pins every value to the specification.
 */
public object SettingsSpec {
    // 14.2 basic settings
    public val gracePeriodSeconds: IntSetting = IntSetting(default = 30, min = 10, max = 120)
    public val noiseGateDbfs: OptionalIntSetting = OptionalIntSetting(default = null, min = -60, max = -20)
    public val gainDb: IntSetting = IntSetting(default = 0, min = 0, max = 20)
    public val lowBatteryPercent: OptionalIntSetting = OptionalIntSetting(default = 15, min = 5, max = 30)

    // 14.3 advanced settings
    public val detectionTimeSeconds: IntSetting = IntSetting(default = 5, min = 3, max = 15)
    public val alarmRampSeconds: OptionalIntSetting = OptionalIntSetting(default = 5, min = 5, max = 30)
    public val alarmRepeatMinutes: IntSetting = IntSetting(default = 5, min = 1, max = 30)
    public val maxReconnectDelaySeconds: IntSetting = IntSetting(default = 10, min = 5, max = 60)
    public val lowMediaVolumePercent: OptionalIntSetting = OptionalIntSetting(default = 30, min = 10, max = 50)
    public val silenceHintMinutes: OptionalIntSetting = OptionalIntSetting(default = 30, min = 10, max = 240)
}

public enum class AlarmVolume { SYSTEM, ALWAYS_MAXIMUM }

public enum class OtherAudioBehavior { PLAY_ALONGSIDE, DUCK_OTHER_AUDIO, PAUSE_MONITOR_AUDIO }

public enum class CallBehavior { PAUSE_AND_RESUME, DUCK }

/** F33a: when a noise from the camera makes the phone vibrate. */
public enum class NoiseVibration { ALWAYS, WHEN_INAUDIBLE, NEVER }

public enum class Theme { DARK, FOLLOW_SYSTEM }

/** Settings that apply to the whole app (S6). */
public data class AppSettings(
    val gracePeriodSeconds: Int = SettingsSpec.gracePeriodSeconds.default,
    /** `null` means the default alarm sound of the system. */
    val alarmSoundUri: String? = null,
    val alarmVolume: AlarmVolume = AlarmVolume.SYSTEM,
    val alarmVibration: Boolean = true,
    val otherAudioBehavior: OtherAudioBehavior = OtherAudioBehavior.PLAY_ALONGSIDE,
    val lowBatteryPercent: Int? = SettingsSpec.lowBatteryPercent.default,
    val theme: Theme = Theme.DARK,
    val detectionTimeSeconds: Int = SettingsSpec.detectionTimeSeconds.default,
    val silenceAlarmOnReconnect: Boolean = true,
    val alarmRampSeconds: Int? = SettingsSpec.alarmRampSeconds.default,
    val alarmRepeatMinutes: Int = SettingsSpec.alarmRepeatMinutes.default,
    val maxReconnectDelaySeconds: Int = SettingsSpec.maxReconnectDelaySeconds.default,
    val lowMediaVolumePercent: Int? = SettingsSpec.lowMediaVolumePercent.default,
    /** F29a: `null` switches the hint off. */
    val silenceHintMinutes: Int? = SettingsSpec.silenceHintMinutes.default,
    val warnOnBluetoothOutput: Boolean = true,
    val callBehavior: CallBehavior = CallBehavior.PAUSE_AND_RESUME,
    val noiseVibration: NoiseVibration = NoiseVibration.WHEN_INAUDIBLE,
    val keepScreenOnWithVideo: Boolean = true,
    val levelInNotification: Boolean = true,
    val startAfterBoot: Boolean = false,
    val diagnosticLog: Boolean = false,
    /** F27, issue #93: warn before a start when the alarm volume is below half. At zero it always warns. */
    val warnOnLowAlarmVolume: Boolean = true,
    /** F11a, issue #17: a still picture of the camera in the notification, about once a minute. */
    val notificationPicture: Boolean = false,
    /** F11a: the picture also stands on the lock screen. Off, it is only shown while the phone is unlocked. */
    val pictureOnLockScreen: Boolean = false,
    /** F11a, issue #241: the picture shows the section the app's picture was zoomed to last. */
    val pictureFollowsZoom: Boolean = true,
    /**
     * F8a, issue #242: leaving the app from the home screen while monitoring runs shows the picture
     * in a small window above other apps (picture-in-picture). On by default since issue #267;
     * a store from before keeps only an "on" ([StoredSettings]).
     */
    val pictureInPicture: Boolean = true,
    /**
     * N4a, issue #131: the camera may also be reached through a VPN app over mobile data. Off by
     * default; switched on only after a confirmation, and never by a settings file (S7).
     */
    val vpnOverMobileData: Boolean = false,
) {
    /** Forces every number back into its limits, e.g. after importing a settings file (S7). */
    public fun coerced(): AppSettings = copy(
        gracePeriodSeconds = SettingsSpec.gracePeriodSeconds.coerce(gracePeriodSeconds),
        lowBatteryPercent = SettingsSpec.lowBatteryPercent.coerce(lowBatteryPercent),
        detectionTimeSeconds = SettingsSpec.detectionTimeSeconds.coerce(detectionTimeSeconds),
        alarmRampSeconds = SettingsSpec.alarmRampSeconds.coerce(alarmRampSeconds),
        alarmRepeatMinutes = SettingsSpec.alarmRepeatMinutes.coerce(alarmRepeatMinutes),
        maxReconnectDelaySeconds = SettingsSpec.maxReconnectDelaySeconds.coerce(maxReconnectDelaySeconds),
        lowMediaVolumePercent = SettingsSpec.lowMediaVolumePercent.coerce(lowMediaVolumePercent),
        silenceHintMinutes = SettingsSpec.silenceHintMinutes.coerce(silenceHintMinutes),
    )

    /** F29a: the silence after which the hint is due, within the limits; `null` means off. */
    public val silenceHintAfter: Duration?
        get() = SettingsSpec.silenceHintMinutes.coerce(silenceHintMinutes)?.minutes

    public fun toWatchdogConfig(): WatchdogConfig = coerced().run {
        WatchdogConfig(
            detectionTime = detectionTimeSeconds.seconds,
            gracePeriod = gracePeriodSeconds.seconds,
            alarmRepeat = alarmRepeatMinutes.minutes,
            silenceAlarmOnReconnect = silenceAlarmOnReconnect,
        )
    }
}

/**
 * Settings that belong to one camera (S6). Credentials are stored separately (F4, S7). There is no
 * choice of transport: the stream always comes over TCP (#67).
 */
public data class CameraSettings(
    val name: String,
    val mainUrl: String,
    /** F2: empty means the main URL is used in the background as well. */
    val backgroundUrl: String = "",
    /** F10b: off by default, because not every camera delivers audio alone. */
    val audioOnlyInBackground: Boolean = false,
    val noiseGateDbfs: Int? = SettingsSpec.noiseGateDbfs.default,
    val gainDb: Int = SettingsSpec.gainDb.default,
    /** F38: identifier that survives an address change (ONVIF device id), if known. */
    val deviceId: String? = null,
) {
    public val effectiveBackgroundUrl: String get() = backgroundUrl.ifBlank { mainUrl }

    public fun coerced(): CameraSettings = copy(
        noiseGateDbfs = SettingsSpec.noiseGateDbfs.coerce(noiseGateDbfs),
        gainDb = SettingsSpec.gainDb.coerce(gainDb),
    )
}
