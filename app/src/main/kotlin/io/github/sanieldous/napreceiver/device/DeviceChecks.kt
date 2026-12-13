package io.github.sanieldous.napreceiver.device

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import androidx.annotation.VisibleForTesting
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import kotlin.math.ceil

/** Reads from Android what the checks before a start need to know (F27 to F29, N5a). */
class DeviceChecks(private val context: Context) {

    private val audio = context.getSystemService(AudioManager::class.java)

    fun state(): DeviceState {
        // Only a debug build listens to the tests; a release always looks at the real phone.
        if (debuggable) fixedForTests?.let { return it }
        val battery = BatteryReader.read(context)
        return DeviceState(
            mediaVolumePercent = volumePercent(AudioManager.STREAM_MUSIC),
            alarmVolumePercent = volumePercent(AudioManager.STREAM_ALARM),
            // Where media sound really goes, not everything that is connected: a watch or a car
            // kit for calls alone is no reason to warn.
            bluetoothOutput = audio.getAudioDevicesForAttributes(MEDIA).any { it.type in BLUETOOTH_OUTPUTS },
            batteryOptimized = !context.getSystemService(PowerManager::class.java)
                .isIgnoringBatteryOptimizations(context.packageName),
            batteryPercent = battery.percent,
            charging = battery.onCharger,
            localNetworkAllowed = Build.VERSION.SDK_INT < SDK_LOCAL_NETWORK ||
                context.checkSelfPermission(PERMISSION_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED,
            notificationsAllowed = notifications.areNotificationsEnabled(),
            // Issue #93: the alarm has a channel of its own, which can be switched off alone.
            alarmChannelBlocked = NotificationChannels.alarmBlocked(context),
            noticeChannelsBlocked = NotificationChannels.blockedNoticeChannels(context).isNotEmpty(),
            // G3: the Play Store may take it away from apps without a call or alarm clock function.
            fullScreenAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
                notifications.canUseFullScreenIntent(),
            // Issue #93: then neither "turn up" nor "always at full volume" can raise the alarm.
            volumeFixed = audio.isVolumeFixed,
        )
    }

    private val notifications = context.getSystemService(NotificationManager::class.java)

    private val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun volumePercent(stream: Int): Int {
        val max = audio.getStreamMaxVolume(stream)
        if (max <= 0) return 100
        return audio.getStreamVolume(stream) * 100 / max
    }

    /** F27: raises the media volume to [percent] of its maximum and shows the volume bar of Android. */
    fun raiseMediaVolumeTo(percent: Int) = raise(AudioManager.STREAM_MUSIC, percent)

    /** Raises the alarm volume to a level that wakes. */
    fun raiseAlarmVolume() = raise(AudioManager.STREAM_ALARM, ALARM_VOLUME_PERCENT)

    private fun raise(stream: Int, percent: Int) {
        val max = audio.getStreamMaxVolume(stream)
        val wanted = ceil(max * percent / 100.0).toInt().coerceIn(1, max.coerceAtLeast(1))
        // A muted stream is silent at any volume.
        if (audio.isStreamMute(stream)) runCatching { audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) }
        if (audio.getStreamVolume(stream) >= wanted) return
        // A phone may refuse, for example with a fixed volume; then the warning simply stays.
        runCatching { audio.setStreamVolume(stream, wanted, AudioManager.FLAG_SHOW_UI) }
    }

    companion object {
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val SDK_LOCAL_NETWORK = 37

        private val BLUETOOTH_OUTPUTS = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST,
            AudioDeviceInfo.TYPE_HEARING_AID,
        )

        /** The same attributes the player of the monitor uses. */
        private val MEDIA = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        private const val ALARM_VOLUME_PERCENT = 70

        /** The emulator of the tests is not a phone on a bedside table; tests set what they need. */
        @Volatile
        @VisibleForTesting
        var fixedForTests: DeviceState? = null
    }
}
