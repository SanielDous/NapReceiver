package io.github.sanieldous.napreceiver.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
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
    private var warningTone: Ringtone? = null
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator

    val isActive: Boolean
        get() = ringtone != null

    /**
     * Starts the alarm and returns false if no sound could be started.
     *
     * S5: sound and vibration are never both off. The phone therefore vibrates even with the
     * vibration switched off whenever the sound cannot be heard: there is no alarm sound, it
     * cannot be played, or the alarm volume of the phone is at zero.
     */
    fun start(vibrate: Boolean): Boolean {
        if (ringtone != null) return true
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val tone = uri?.let { runCatching { RingtoneManager.getRingtone(context, it) }.getOrNull() }
        val playing = tone != null && runCatching {
            tone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            tone.isLooping = true
            tone.play()
        }.isSuccess
        val audible = playing && audioManager.getStreamVolume(AudioManager.STREAM_ALARM) > 0
        if (vibrate || !audible) {
            vibrator.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0),
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
            )
        }
        if (!audible) DiagnosticLog.add("Alarm", "alarm sound not audible (playing=$playing), vibrating instead")
        if (playing) ringtone = tone
        return playing
    }

    /**
     * F28: one short tone for a warning that is no alarm. It plays on the alarm stream, the one
     * volume the checks before a start look at and that "do not disturb" lets through by default.
     * It does not loop and does not vibrate. While the alarm itself sounds it stays silent.
     */
    fun warn() {
        if (isActive) return
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) ?: return
        runCatching {
            warningTone?.stop()
            warningTone = RingtoneManager.getRingtone(context, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                isLooping = false
                play()
            }
        }
    }

    fun stop() {
        runCatching { warningTone?.stop() }
        warningTone = null
        vibrator.cancel()
        ringtone?.stop()
        ringtone = null
    }
}
