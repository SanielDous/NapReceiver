package io.github.sanieldous.napreceiver.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import io.github.sanieldous.napreceiver.core.alarm.AlarmRamp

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
    private val handler = Handler(Looper.getMainLooper())
    private var rampStartedAtMs = 0L
    private var rampOverSeconds: Int? = null
    private var ramping = false

    /** The alarm volume of the phone before this alarm raised it; null if it did not. */
    private var volumeBefore: Int? = null
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator

    val isActive: Boolean
        get() = ringtone != null

    /**
     * Starts the alarm and returns false if no sound could be started.
     *
     * S5: sound and vibration are never both off. The phone therefore vibrates even with the
     * vibration switched off whenever the sound may not be heard: no sound is set on the phone
     * for alarms, ringing or notifications, it cannot be played, or the alarm volume is at zero.
     */
    fun start(vibrate: Boolean, rampSeconds: Int? = null, alwaysMaximum: Boolean = false): Boolean {
        if (ringtone != null) return true
        if (alwaysMaximum) raiseAlarmVolume()
        // The sound that is really set on the phone. The general address of "the default sound"
        // exists even when the user has chosen "none"; playing it may give silence. It is still
        // tried as the last resort, but then the phone vibrates as well, whatever the setting.
        val chosen = listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION)
            .firstNotNullOfOrNull { type -> runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, type) }.getOrNull() }
        val uri = chosen ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val tone = uri?.let { runCatching { RingtoneManager.getRingtone(context, it) }.getOrNull() }
        val playing = tone != null && runCatching {
            tone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            tone.isLooping = true
            // Section 14.3: the alarm grows to its full volume. A phone that does not let the
            // volume of the tone be set plays it at full volume, as it would without the ramp.
            ramping = rampSeconds != null && runCatching { tone.volume = AlarmRamp.volumeAt(0, rampSeconds) }.isSuccess
            tone.play()
        }.isSuccess
        if (playing) ringtone = tone
        if (playing && ramping) {
            rampStartedAtMs = SystemClock.elapsedRealtime()
            rampOverSeconds = rampSeconds
            handler.postDelayed(ramp, RAMP_STEP_MS)
        }
        val audible = playing && chosen != null && audioManager.getStreamVolume(AudioManager.STREAM_ALARM) > 0
        if (vibrate || !audible) {
            vibrator.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0),
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
            )
        }
        if (!audible) {
            DiagnosticLog.add("Alarm", "alarm sound may not be audible (playing=$playing, sound set on the phone=${chosen != null}), vibrating")
        }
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

    /** Raises the volume of the tone step by step until it is full. */
    private val ramp = object : Runnable {
        override fun run() {
            val tone = ringtone ?: return
            val volume = AlarmRamp.volumeAt(SystemClock.elapsedRealtime() - rampStartedAtMs, rampOverSeconds)
            if (runCatching { tone.volume = volume }.isFailure) {
                // Never stay quiet: one try for the full volume, then the ramp ends.
                DiagnosticLog.add("Alarm", "volume of the alarm sound could not be changed")
                runCatching { tone.volume = 1f }
                return
            }
            if (volume < 1f) handler.postDelayed(this, RAMP_STEP_MS)
        }
    }

    /**
     * Section 14.2, "immer maximal": the alarm volume of the phone is set to its maximum for the
     * time of the alarm and put back afterwards.
     */
    private fun raiseAlarmVolume() {
        val before = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
        val maximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        if (before >= maximum) return
        runCatching { audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maximum, 0) }
        // A phone may ignore the request, for example with a fixed volume or in "do not disturb".
        if (audioManager.getStreamVolume(AudioManager.STREAM_ALARM) > before) {
            volumeBefore = before
        } else {
            DiagnosticLog.add("Alarm", "alarm volume could not be raised")
        }
    }

    private fun restoreAlarmVolume() {
        val before = volumeBefore ?: return
        volumeBefore = null
        val maximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        // A volume the user has set during the alarm stays.
        if (audioManager.getStreamVolume(AudioManager.STREAM_ALARM) != maximum) return
        runCatching { audioManager.setStreamVolume(AudioManager.STREAM_ALARM, before, 0) }
    }

    fun stop() {
        handler.removeCallbacks(ramp)
        runCatching { warningTone?.stop() }
        warningTone = null
        vibrator.cancel()
        ringtone?.stop()
        ringtone = null
        // After the tone: putting the volume back must not be heard as a drop.
        restoreAlarmVolume()
    }

    private companion object {
        const val RAMP_STEP_MS = 250L
    }
}
