package io.github.sanieldous.napreceiver.device

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import io.github.sanieldous.napreceiver.core.audio.DoNotDisturb
import io.github.sanieldous.napreceiver.core.audio.InterruptionFilter
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import java.util.concurrent.atomic.AtomicBoolean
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
            bluetoothOutput = soundOnBluetooth(),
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
            alarmsSilencedByDnd = alarmsSilencedByDnd(),
        )
    }

    /**
     * F27: where the sound of the monitor really goes, not everything that is connected: a watch
     * or a car kit for calls alone is no reason to warn. Read before a start and, by the service,
     * once a second while monitoring runs (issue #261, point 4). Never from [fixedForTests].
     */
    fun soundOnBluetooth(): Boolean = audio.getAudioDevicesForAttributes(MEDIA).any { it.type in BLUETOOTH_OUTPUTS }

    /**
     * F23 (issue #261, point 2): "Do not disturb" silences alarms right now. All three readings
     * need no access to the notification policy (AOSP: neither `getCurrentInterruptionFilter`,
     * `getConsolidatedNotificationPolicy` nor `isStreamMute` checks for it). The consolidated
     * policy is the one in effect over all active modes; `getNotificationPolicy` would not do, as
     * for an app targeting Android 15 and later it returns the app's own implicit rule. Read before
     * a start and, by the service, once a second. Never from [fixedForTests].
     */
    fun alarmsSilencedByDnd(): Boolean {
        val filter = interruptionFilter()
        if (filter == InterruptionFilter.ALL) return false
        // A phone that refuses the policy is taken as one that lets alarms through: the muted
        // alarm stream still tells the effect.
        val allowsAlarms = runCatching {
            (notifications.consolidatedNotificationPolicy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS) != 0
        }.getOrDefault(true)
        return DoNotDisturb.silencesAlarms(filter, allowsAlarms, audio.isStreamMute(AudioManager.STREAM_ALARM))
    }

    /**
     * Owner decisions of 23.12.2026 (Issue #261): whether a media volume at zero is the work of
     * "Do not disturb" (total silence, or priority mode without media), so that the hint names it
     * instead of the volume.
     */
    fun cameraSilencedByDnd(mediaVolumeZero: Boolean): Boolean {
        val filter = interruptionFilter()
        val allowsMedia = filter != InterruptionFilter.PRIORITY || runCatching {
            (notifications.consolidatedNotificationPolicy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA) != 0
        }.getOrDefault(true)
        return DoNotDisturb.silencesTheCamera(filter, allowsMedia, mediaVolumeZero)
    }

    /**
     * The filter of "Do not disturb" in effect; reading it needs no access to the policy. A value
     * the app does not know is said once in the diagnostic log (review of #284, L1).
     */
    private fun interruptionFilter(): InterruptionFilter = when (val raw = notifications.currentInterruptionFilter) {
        NotificationManager.INTERRUPTION_FILTER_ALL -> InterruptionFilter.ALL
        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> InterruptionFilter.PRIORITY
        NotificationManager.INTERRUPTION_FILTER_ALARMS -> InterruptionFilter.ALARMS
        NotificationManager.INTERRUPTION_FILTER_NONE -> InterruptionFilter.NONE
        else -> {
            if (unknownFilterLogged.compareAndSet(false, true)) {
                DiagnosticLog.add("Checks", "do not disturb reports an unknown filter ($raw); the muted alarm stream decides")
            }
            InterruptionFilter.UNKNOWN
        }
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

        /** An unknown filter is logged once per process, not once a second. */
        private val unknownFilterLogged = AtomicBoolean(false)

        /**
         * Issue #261: where a mode that silences alarms is changed. The public action of the page
         * of "Do not disturb"; with the modes of Android 15 and later (Settings flag `modes_ui`),
         * the Settings app answers it with the list of all modes (AOSP, its manifest), which is
         * what is needed when the active mode is not "Do not disturb" itself (review of #284, S3).
         */
        fun doNotDisturbSettings(): Intent = Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)

        /** The emulator of the tests is not a phone on a bedside table; tests set what they need. */
        @Volatile
        @VisibleForTesting
        var fixedForTests: DeviceState? = null
    }
}
