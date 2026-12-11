package io.github.sanieldous.napreceiver.device

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import io.github.sanieldous.napreceiver.core.start.DeviceState
import kotlin.math.ceil

/** Reads from Android what the checks before a start need to know (F27 to F29, N5a). */
class DeviceChecks(private val context: Context) {

    private val audio = context.getSystemService(AudioManager::class.java)

    fun state(): DeviceState {
        fixedForTests?.let { return it }
        val battery = context.getSystemService(BatteryManager::class.java)
        val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return DeviceState(
            mediaVolumePercent = mediaVolumePercent(),
            bluetoothOutput = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in BLUETOOTH_OUTPUTS },
            batteryOptimized = !context.getSystemService(PowerManager::class.java)
                .isIgnoringBatteryOptimizations(context.packageName),
            // Android answers with a value outside 0 to 100 if it does not know.
            batteryPercent = percent.takeIf { it in 0..100 },
            charging = battery.isCharging,
            localNetworkAllowed = Build.VERSION.SDK_INT < SDK_LOCAL_NETWORK ||
                context.checkSelfPermission(PERMISSION_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED,
            notificationsAllowed = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled(),
        )
    }

    private fun mediaVolumePercent(): Int {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return 100
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
    }

    /** F27: raises the media volume to [percent] of its maximum and shows the volume bar of Android. */
    fun raiseMediaVolumeTo(percent: Int) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val wanted = ceil(max * percent / 100.0).toInt().coerceIn(1, max.coerceAtLeast(1))
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) >= wanted) return
        // A phone in "do not disturb" may refuse; then the warning simply stays.
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, wanted, AudioManager.FLAG_SHOW_UI) }
    }

    companion object {
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val SDK_LOCAL_NETWORK = 37

        private val BLUETOOTH_OUTPUTS = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID,
        )

        /** The emulator of the tests is not a phone on a bedside table; tests set what they need. */
        @Volatile
        var fixedForTests: DeviceState? = null
    }
}
