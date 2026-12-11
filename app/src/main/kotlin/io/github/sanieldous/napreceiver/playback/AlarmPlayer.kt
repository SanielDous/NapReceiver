package io.github.sanieldous.napreceiver.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager

/**
 * F23, first part: alarm sound on the alarm stream of the device, independent of the media
 * volume, plus vibration. Both run in the service and do not depend on a notification (G3).
 *
 * Not built yet: forcing the phone speaker while headphones or Bluetooth are connected, and an
 * own sound file. Until then the alarm sound configured on the device is used.
 */
class AlarmPlayer(private val context: Context) {

    private var ringtone: Ringtone? = null
    private val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator

    val isActive: Boolean
        get() = ringtone != null

    /**
     * Returns false if the device offers no sound to play. S5: sound and vibration are never both
     * off, so without a sound the phone vibrates even if the vibration is switched off.
     */
    fun start(vibrate: Boolean): Boolean {
        if (ringtone != null) return true
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val tone = uri?.let { RingtoneManager.getRingtone(context, it) }
        if (vibrate || tone == null) {
            vibrator.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0),
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
            )
        }
        if (tone == null) return false
        tone.audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        tone.isLooping = true
        tone.play()
        ringtone = tone
        return true
    }

    fun stop() {
        vibrator.cancel()
        ringtone?.stop()
        ringtone = null
    }
}
