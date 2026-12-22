package io.github.sanieldous.napreceiver.core.settings

/**
 * Turns the settings of the app into plain text values and back. The same form serves the storage
 * on the device and the settings file (S7). It holds no credentials.
 *
 * Reading is forgiving: a missing or unreadable value becomes the default, and every number is
 * forced into its limits (S5). A file from a newer version with unknown entries is still read.
 */
public object SettingsCodec {

    /** Stands for "switched off" where a number can be switched off. */
    public const val OFF: String = "off"

    public fun toMap(settings: AppSettings): Map<String, String> = buildMap {
        put(GRACE_PERIOD, settings.gracePeriodSeconds.toString())
        settings.alarmSoundUri?.let { put(ALARM_SOUND, it) }
        put(ALARM_VOLUME, settings.alarmVolume.name)
        put(ALARM_VIBRATION, settings.alarmVibration.toString())
        put(OTHER_AUDIO, settings.otherAudioBehavior.name)
        put(LOW_BATTERY, settings.lowBatteryPercent.orOff())
        put(THEME, settings.theme.name)
        put(DETECTION_TIME, settings.detectionTimeSeconds.toString())
        put(SILENCE_ALARM_ON_RECONNECT, settings.silenceAlarmOnReconnect.toString())
        put(ALARM_RAMP, settings.alarmRampSeconds.orOff())
        put(ALARM_REPEAT, settings.alarmRepeatMinutes.toString())
        put(MAX_RECONNECT_DELAY, settings.maxReconnectDelaySeconds.toString())
        put(LOW_MEDIA_VOLUME, settings.lowMediaVolumePercent.orOff())
        put(SILENCE_HINT, settings.silenceHintMinutes.orOff())
        put(WARN_BLUETOOTH, settings.warnOnBluetoothOutput.toString())
        put(WARN_LOW_ALARM_VOLUME, settings.warnOnLowAlarmVolume.toString())
        put(CALL_BEHAVIOR, settings.callBehavior.name)
        put(NOISE_VIBRATION, settings.noiseVibration.name)
        put(KEEP_SCREEN_ON, settings.keepScreenOnWithVideo.toString())
        put(LEVEL_IN_NOTIFICATION, settings.levelInNotification.toString())
        put(START_AFTER_BOOT, settings.startAfterBoot.toString())
        put(DIAGNOSTIC_LOG, settings.diagnosticLog.toString())
        put(NOTIFICATION_PICTURE, settings.notificationPicture.toString())
        put(PICTURE_ON_LOCK_SCREEN, settings.pictureOnLockScreen.toString())
        put(PICTURE_FOLLOWS_ZOOM, settings.pictureFollowsZoom.toString())
        put(PICTURE_IN_PICTURE, settings.pictureInPicture.toString())
        put(VPN_OVER_MOBILE_DATA, settings.vpnOverMobileData.toString())
    }

    public fun fromMap(map: Map<String, String>): AppSettings {
        val default = AppSettings()
        return AppSettings(
            gracePeriodSeconds = map.int(GRACE_PERIOD, default.gracePeriodSeconds),
            alarmSoundUri = map[ALARM_SOUND]?.takeIf { it.isNotBlank() },
            alarmVolume = map.enum(ALARM_VOLUME, default.alarmVolume),
            alarmVibration = map.boolean(ALARM_VIBRATION, default.alarmVibration),
            otherAudioBehavior = map.enum(OTHER_AUDIO, default.otherAudioBehavior),
            lowBatteryPercent = map.optionalInt(LOW_BATTERY, default.lowBatteryPercent),
            theme = map.enum(THEME, default.theme),
            detectionTimeSeconds = map.int(DETECTION_TIME, default.detectionTimeSeconds),
            silenceAlarmOnReconnect = map.boolean(SILENCE_ALARM_ON_RECONNECT, default.silenceAlarmOnReconnect),
            alarmRampSeconds = map.optionalInt(ALARM_RAMP, default.alarmRampSeconds),
            alarmRepeatMinutes = map.int(ALARM_REPEAT, default.alarmRepeatMinutes),
            maxReconnectDelaySeconds = map.int(MAX_RECONNECT_DELAY, default.maxReconnectDelaySeconds),
            lowMediaVolumePercent = map.optionalInt(LOW_MEDIA_VOLUME, default.lowMediaVolumePercent),
            silenceHintMinutes = map.optionalInt(SILENCE_HINT, default.silenceHintMinutes),
            warnOnBluetoothOutput = map.boolean(WARN_BLUETOOTH, default.warnOnBluetoothOutput),
            warnOnLowAlarmVolume = map.boolean(WARN_LOW_ALARM_VOLUME, default.warnOnLowAlarmVolume),
            callBehavior = map.enum(CALL_BEHAVIOR, default.callBehavior),
            // Until the three choices came, this was a switch; "off" there still means never.
            noiseVibration = map.enum(
                NOISE_VIBRATION,
                if (map.boolean(VIBRATE_ON_NOISE, true)) default.noiseVibration else NoiseVibration.NEVER,
            ),
            keepScreenOnWithVideo = map.boolean(KEEP_SCREEN_ON, default.keepScreenOnWithVideo),
            levelInNotification = map.boolean(LEVEL_IN_NOTIFICATION, default.levelInNotification),
            startAfterBoot = map.boolean(START_AFTER_BOOT, default.startAfterBoot),
            diagnosticLog = map.boolean(DIAGNOSTIC_LOG, default.diagnosticLog),
            notificationPicture = map.boolean(NOTIFICATION_PICTURE, default.notificationPicture),
            pictureOnLockScreen = map.boolean(PICTURE_ON_LOCK_SCREEN, default.pictureOnLockScreen),
            pictureFollowsZoom = map.boolean(PICTURE_FOLLOWS_ZOOM, default.pictureFollowsZoom),
            pictureInPicture = map.boolean(PICTURE_IN_PICTURE, default.pictureInPicture),
            // Only an explicit "true" switches it on; anything else, or nothing, leaves it off.
            vpnOverMobileData = map.boolean(VPN_OVER_MOBILE_DATA, default.vpnOverMobileData),
        ).coerced()
    }

    private fun Int?.orOff(): String = this?.toString() ?: OFF

    private fun Map<String, String>.int(key: String, default: Int): Int = this[key]?.trim()?.toIntOrNull() ?: default

    private fun Map<String, String>.optionalInt(key: String, default: Int?): Int? {
        val text = this[key]?.trim() ?: return default
        return if (text == OFF) null else text.toIntOrNull() ?: default
    }

    private fun Map<String, String>.boolean(key: String, default: Boolean): Boolean =
        when (this[key]?.trim()) {
            "true" -> true
            "false" -> false
            else -> default
        }

    private inline fun <reified T : Enum<T>> Map<String, String>.enum(key: String, default: T): T {
        val name = this[key]?.trim() ?: return default
        return enumValues<T>().firstOrNull { it.name == name } ?: default
    }

    private const val GRACE_PERIOD = "gracePeriodSeconds"
    internal const val ALARM_SOUND: String = "alarmSoundUri"
    private const val ALARM_VOLUME = "alarmVolume"
    private const val ALARM_VIBRATION = "alarmVibration"
    private const val OTHER_AUDIO = "otherAudioBehavior"
    private const val LOW_BATTERY = "lowBatteryPercent"
    private const val THEME = "theme"
    private const val DETECTION_TIME = "detectionTimeSeconds"
    private const val SILENCE_ALARM_ON_RECONNECT = "silenceAlarmOnReconnect"
    private const val ALARM_RAMP = "alarmRampSeconds"
    private const val ALARM_REPEAT = "alarmRepeatMinutes"
    private const val MAX_RECONNECT_DELAY = "maxReconnectDelaySeconds"
    private const val LOW_MEDIA_VOLUME = "lowMediaVolumePercent"
    private const val SILENCE_HINT = "silenceHintMinutes"
    private const val WARN_BLUETOOTH = "warnOnBluetoothOutput"
    private const val WARN_LOW_ALARM_VOLUME = "warnOnLowAlarmVolume"
    private const val CALL_BEHAVIOR = "callBehavior"
    private const val VIBRATE_ON_NOISE = "vibrateOnNoiseWhenInaudible"
    private const val NOISE_VIBRATION = "noiseVibration"
    private const val KEEP_SCREEN_ON = "keepScreenOnWithVideo"
    private const val LEVEL_IN_NOTIFICATION = "levelInNotification"
    private const val START_AFTER_BOOT = "startAfterBoot"
    private const val DIAGNOSTIC_LOG = "diagnosticLog"
    private const val NOTIFICATION_PICTURE = "notificationPicture"
    private const val PICTURE_ON_LOCK_SCREEN = "pictureOnLockScreen"
    private const val PICTURE_FOLLOWS_ZOOM = "pictureFollowsZoom"
    private const val PICTURE_IN_PICTURE = "pictureInPicture"

    /** N4a: not in a settings file, in either direction (S7). */
    internal const val VPN_OVER_MOBILE_DATA: String = "vpnOverMobileData"
}
