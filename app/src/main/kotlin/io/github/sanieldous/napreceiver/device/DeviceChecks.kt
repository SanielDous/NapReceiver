package io.github.sanieldous.napreceiver.device

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.annotation.VisibleForTesting
import io.github.sanieldous.napreceiver.core.start.DeviceState
import kotlin.math.ceil

/** Reads from Android what the checks before a start need to know (F27 to F29, N5a). */
class DeviceChecks(private val context: Context) {

    private val audio = context.getSystemService(AudioManager::class.java)

    fun state(): DeviceState {
        // Only a debug build listens to the tests; a release always looks at the real phone.
        if (debuggable) fixedForTests?.let { return it }
        val battery = context.getSystemService(BatteryManager::class.java)
        val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return DeviceState(
            mediaVolumePercent = volumePercent(AudioManager.STREAM_MUSIC),
            alarmVolumePercent = volumePercent(AudioManager.STREAM_ALARM),
            // Where media sound really goes, not everything that is connected: a watch or a car
            // kit for calls alone is no reason to warn.
            bluetoothOutput = audio.getAudioDevicesForAttributes(MEDIA).any { it.type in BLUETOOTH_OUTPUTS },
            batteryOptimized = !context.getSystemService(PowerManager::class.java)
                .isIgnoringBatteryOptimizations(context.packageName),
            // Android answers with a value outside 0 to 100 if it does not know.
            batteryPercent = percent.takeIf { it in 0..100 },
            // "Charging" in the strict sense of Android: the level is rising. A charger that
            // cannot keep up still warns, which is the safer reading of F28.
            charging = battery.isCharging,
            localNetworkAllowed = Build.VERSION.SDK_INT < SDK_LOCAL_NETWORK ||
                context.checkSelfPermission(PERMISSION_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED,
            notificationsAllowed = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled(),
        )
    }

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
