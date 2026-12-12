package io.github.sanieldous.napreceiver.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import androidx.annotation.VisibleForTesting
import io.github.sanieldous.napreceiver.core.alarm.AlarmRamp
import io.github.sanieldous.napreceiver.core.alarm.AlarmSound

/**
 * F23, first part: alarm sound on the alarm stream of the device, independent of the media
 * volume, plus vibration. Both run in the service and do not depend on a notification (G3).
 *
 * Not built yet: forcing the phone speaker while headphones or Bluetooth are connected, and an
 * own sound file. Until then the alarm sound set on the phone is used, or its ringtone or
 * notification sound if no alarm sound is set.
 */
class AlarmPlayer(private val context: Context) {

    private var ringtone: Ringtone? = null
    private var alarmVibrating = false
    private val handler = Handler(Looper.getMainLooper())
    private var rampStartedAtMs = 0L
    private var rampOverSeconds: Int? = null
    private var ramping = false
    private var defaultUri: Uri? = null

    /** The tone that plays is the one chosen in the app, not the one of the phone. */
    private var ownSoundInUse = false
    private var defaultIsSet = false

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
    fun start(vibrate: Boolean, rampSeconds: Int? = null, alwaysMaximum: Boolean = false, soundUri: String? = null): Boolean {
        if (ringtone != null) return true
        if (alwaysMaximum) raiseAlarmVolume()
        // Which kind of sound is really set on the phone: the general address of "the default
        // sound" exists even when the user has chosen "none", and playing it gives silence.
        // The sound itself is always played through that general address, because the system
        // keeps a copy for it that plays even when the chosen file is gone. If no kind is set, the
        // alarm sound is still tried, and the phone vibrates as well, whatever the setting.
        val chosen = listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION)
            .firstOrNull { type -> runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, type) }.getOrNull() != null }
        defaultUri = RingtoneManager.getDefaultUri(chosen ?: RingtoneManager.TYPE_ALARM)
        // Section 14.2: a sound the user chose in the app comes first. Only sounds the phone itself
        // offers are played; anything else in the setting is ignored.
        val own = soundUri?.takeIf(AlarmSound::isPlayable)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        var tone = own?.let { play(it, rampSeconds) }
        ownSoundInUse = tone != null
        // The sound chosen in the app is not the one that plays: the phone vibrates as well.
        val ownFailed = soundUri != null && !ownSoundInUse
        if (ownFailed) DiagnosticLog.add("Alarm", "the chosen alarm sound cannot be played, using the sound of the phone")
        defaultIsSet = chosen != null
        if (tone == null) tone = defaultUri?.let { play(it, rampSeconds) }
        val playing = tone != null
        if (playing) ringtone = tone
        if (playing && ramping) {
            rampStartedAtMs = SystemClock.elapsedRealtime()
            rampOverSeconds = rampSeconds
            handler.postDelayed(ramp, RAMP_STEP_MS)
        }
        val audible = playing && (ownSoundInUse || chosen != null) && audioManager.getStreamVolume(AudioManager.STREAM_ALARM) > 0
        if (vibrate || !audible || ownFailed) vibrate()
        // Starting a sound does not tell whether it plays. A moment later the player knows.
        if (playing) handler.postDelayed(soundCheck, SOUND_CHECK_MS)
        if (!audible) {
            DiagnosticLog.add("Alarm", "alarm sound may not be audible (playing=$playing, sound set=${ownSoundInUse || chosen != null}), vibrating")
        }
        return playing
    }

    /**
     * F28, F22a: one short tone for a warning that is no alarm. It plays on the alarm stream, the
     * one volume the checks before a start look at and that "do not disturb" lets through by
     * default. It does not loop. [vibrate] adds a short buzz, sent as an alarm vibration like
     * [noiseBuzz]. While the alarm itself sounds it stays silent.
     *
     * The tone and the buzz end by themselves and outlive [stop] and this player: a failed start
     * (F22a) warns at the moment the service ends.
     */
    fun warn(vibrate: Boolean = false) {
        if (isActive) return
        warnings++
        if (vibrate) {
            vibrator.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400), -1),
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
            )
        }
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) ?: return
        runCatching {
            warningTone?.stop()
            warningTone = RingtoneManager.getRingtone(context.applicationContext, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                isLooping = false
                play()
            }
        }
    }

    /**
     * F33a: a short double buzz for a noise from the camera. It is no alarm, and while the alarm
     * itself runs it stays away. It is sent as an alarm vibration all the same, so that the silent
     * mode of the phone does not swallow it: a child that cries must get through.
     */
    fun noiseBuzz() {
        if (isActive) return
        vibrator.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 250, 150, 250), -1),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
        )
    }

    /** Starts [uri] as the looping alarm sound. Null if it cannot be played. */
    private fun play(uri: Uri, rampSeconds: Int?): Ringtone? {
        val tone = runCatching { RingtoneManager.getRingtone(context, uri) }.getOrNull() ?: return null
        return runCatching {
            tone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            tone.isLooping = true
            // Section 14.3: the alarm grows to its full volume. A phone that does not let the
            // volume of the tone be set plays it at full volume, as it would without the ramp.
            ramping = rampSeconds != null && runCatching { tone.volume = AlarmRamp.volumeAt(0, rampSeconds) }.isSuccess
            tone.play()
            tone
        }.getOrNull()
    }

    private fun vibrate() {
        alarmVibrating = true
        vibrator.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
        )
    }

    /** S5: an alarm whose sound did not start vibrates, also with the vibration switched off. */
    private val soundCheck = Runnable {
        val tone = ringtone ?: return@Runnable
        if (runCatching { tone.isPlaying }.getOrDefault(false)) return@Runnable
        DiagnosticLog.add("Alarm", "alarm sound is not playing (own sound=$ownSoundInUse), vibrating")
        vibrate()
        if (ownSoundInUse && defaultIsSet) {
            // The sound chosen in the app may be gone. The sound of the phone, at full volume;
            // the chosen one is only given up once the other has started.
            handler.removeCallbacks(ramp)
            val replacement = defaultUri?.let { play(it, rampSeconds = null) }
            if (replacement != null) {
                ownSoundInUse = false
                runCatching { tone.stop() }
                ringtone = replacement
            } else {
                runCatching { tone.volume = 1f }
                runCatching { tone.play() }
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

    /** Ends the alarm. A warning (see [warn]) ends by itself. */
    fun stop() {
        handler.removeCallbacks(ramp)
        handler.removeCallbacks(soundCheck)
        // Cancelling stops every vibration of the app, also the buzz of a warning: only the
        // vibration of this alarm is a reason to.
        if (alarmVibrating) {
            alarmVibrating = false
            vibrator.cancel()
        }
        ringtone?.stop()
        ringtone = null
        // After the tone: putting the volume back must not be heard as a drop.
        restoreAlarmVolume()
    }

    companion object {
        private const val RAMP_STEP_MS = 250L
        private const val SOUND_CHECK_MS = 2_000L

        /**
         * The tone of the latest warning. Held here and not by the player, so that it plays to its
         * end also when the service that asked for it ends at that moment (F22a).
         */
        private var warningTone: Ringtone? = null

        /** How many warnings were given in this process, for the tests (T4). */
        @Volatile
        @VisibleForTesting
        var warnings: Int = 0
            private set
    }
}
