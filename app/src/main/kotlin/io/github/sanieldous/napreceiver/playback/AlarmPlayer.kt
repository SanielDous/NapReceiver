package io.github.sanieldous.napreceiver.playback

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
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
import io.github.sanieldous.napreceiver.Faults
import io.github.sanieldous.napreceiver.core.alarm.AlarmRamp
import io.github.sanieldous.napreceiver.core.alarm.AlarmSound
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck
import io.github.sanieldous.napreceiver.core.alarm.AlarmVibration
import io.github.sanieldous.napreceiver.core.alarm.ToneHandover

/**
 * F23: alarm sound on the alarm stream of the device, independent of the media volume, plus
 * vibration. Both run in the service and do not depend on a notification (G3).
 *
 * The sound is the one chosen in the app (14.2), else the alarm sound set on the phone, or its
 * ringtone or notification sound if no alarm sound is set. Whether the phone speaker sounds beside
 * headphones or Bluetooth is left to Android's routing of the alarm usage (E13, a device test).
 *
 * While the alarm sounds, [AlarmToneCheck] looks whether the tone really plays; a tone that does
 * not makes the phone vibrate and is started again (decision of 22.12.2026, issue #261). A new
 * start never silences the old tone before the new one is heard ([ToneHandover]). The vibration,
 * which Android ends when a mode silences alarms, is started again when the mode changes
 * ([modeChanged]).
 * Main thread only.
 */
class AlarmPlayer(private val context: Context) {

    /** A tone that was started, and the sound it plays. */
    private class Started(val ringtone: Ringtone, val uri: Uri)

    private val handover = ToneHandover(
        object : ToneHandover.Tones<Started> {
            override fun isPlaying(tone: Started) = runCatching { tone.ringtone.isPlaying }.getOrDefault(false)
            override fun stop(tone: Started) {
                runCatching { tone.ringtone.stop() }
            }
            override fun playAgain(tone: Started) {
                runCatching { tone.ringtone.volume = 1f }
                // The counter-proof's silent alarm stays silent here too, not only at its start.
                if (!Faults.alarmSilent) runCatching { tone.ringtone.play() }
            }
        },
    )
    private val ringtone: Ringtone?
        get() = handover.current?.ringtone
    private var warningTone: Ringtone? = null
    private val handler = Handler(Looper.getMainLooper())
    private var rampStartedAtMs = 0L
    private var rampOverSeconds: Int? = null
    private var ramping = false
    private var defaultUri: Uri? = null

    /** The tone that plays is the one chosen in the app, not the one of the phone. */
    private var ownSoundInUse = false
    private var defaultIsSet = false

    /** The sound the alarm plays or tries to play; a new start of the tone takes it again. */
    private var toneUri: Uri? = null

    /** An alarm runs, from [start] to [stop], whether its tone plays or not. */
    private var active = false
    private val toneCheck = AlarmToneCheck()
    private var reportedMissing = false
    private val vibration = AlarmVibration()
    private var modeReceiverRegistered = false

    /** The alarm volume of the phone before this alarm raised it; null if it did not. */
    private var volumeBefore: Int? = null
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator
    private val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    /** An alarm runs, also one whose tone could not be started. */
    val isActive: Boolean
        get() = active

    /** An alarm runs and its tone does not play now: the phone vibrates instead. */
    val toneMissing: Boolean
        get() = active && toneCheck.missing

    /** O12: a check has seen the tone of this alarm play; starting it does not count. */
    val tonePlayedOnce: Boolean
        get() = active && toneCheck.playedOnce

    /** Told on the main thread whenever [toneMissing] changes. */
    var onToneMissing: ((Boolean) -> Unit)? = null

    /**
     * Starts the alarm and returns false if no sound could be started. The alarm runs all the
     * same until [stop]: it vibrates, and its tone is tried again (see [AlarmToneCheck]).
     *
     * S5: sound and vibration are never both off. The phone therefore vibrates even with the
     * vibration switched off whenever the sound may not be heard: no sound is set on the phone
     * for alarms, ringing or notifications, it cannot be played, or the alarm volume is at zero.
     */
    fun start(vibrate: Boolean, rampSeconds: Int? = null, alwaysMaximum: Boolean = false, soundUri: String? = null): Boolean {
        if (active) return !toneCheck.missing
        active = true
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
        toneUri = if (ownSoundInUse) own else defaultUri
        handover.begin(tone?.let { started -> toneUri?.let { Started(started, it) } })
        if (playing && ramping) {
            rampStartedAtMs = SystemClock.elapsedRealtime()
            rampOverSeconds = rampSeconds
            handler.postDelayed(ramp, RAMP_STEP_MS)
        }
        val audible = playing && (ownSoundInUse || chosen != null) && audioManager.getStreamVolume(AudioManager.STREAM_ALARM) > 0
        if (vibration.started(settingOn = vibrate, soundDoubtful = !audible || ownFailed)) vibrate()
        if (!audible) {
            DiagnosticLog.add("Alarm", "alarm sound may not be audible (playing=$playing, sound set=${ownSoundInUse || chosen != null}), vibrating")
        }
        // Starting a sound does not tell whether it plays. A moment later the player knows, and
        // from then on the check comes back while the alarm runs, also when nothing started.
        volumeAtLastStart = alarmVolume()
        follow(toneCheck.started(playing, SystemClock.elapsedRealtime(), volumeZero = volumeAtLastStart == 0))
        // Last, so that nothing here can keep the tone, the vibration or the check from starting.
        listenForModes()
        return playing
    }

    /** Logs a verdict of [toneCheck], tells the screens and plans the next check. */
    private fun follow(verdict: AlarmToneCheck.Verdict) {
        verdict.log?.let { DiagnosticLog.add("Alarm", it) }
        if (verdict.missing != reportedMissing) {
            reportedMissing = verdict.missing
            onToneMissing?.invoke(verdict.missing)
        }
        handler.removeCallbacks(checkTone)
        handler.postDelayed(checkTone, verdict.nextCheckMs)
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
        if (debuggable && failingTonesForTests > 0) {
            failingTonesForTests--
            return null
        }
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
            if (!Faults.alarmSilent) tone.play()
            tone
        }.getOrNull()
    }

    private fun vibrate() {
        vibrator.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
        )
    }

    /**
     * Issue #183, device test of 2 Jan 2027: a mode that silences alarms ends the running vibration,
     * and Android does not bring it back when the mode ends. Nothing tells an app whether its
     * vibration still runs, and starting it at every check would make the pattern stutter. So it is
     * started again when Android says that the mode or its rules changed, and only then: with the
     * mode on Android refuses it, with the mode off it runs again. If nothing had ended it, the
     * pattern begins anew once.
     */
    private val modeChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // One change can come as several broadcasts; the last one counts.
            handler.removeCallbacks(vibrateAgain)
            handler.postDelayed(vibrateAgain, MODE_SETTLE_MS)
        }
    }

    private val vibrateAgain = Runnable {
        if (!active || !vibration.wanted || Faults.vibrationNotBack) return@Runnable
        DiagnosticLog.add("Alarm", "a mode changed during the alarm, starting the vibration again")
        vibrate()
    }

    private fun listenForModes() {
        if (modeReceiverRegistered) return
        val changes = IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED).apply {
            // From one mode to another the filter can stay the same while alarms come through again.
            addAction(NotificationManager.ACTION_NOTIFICATION_POLICY_CHANGED)
            addAction(ACTION_CONSOLIDATED_POLICY_CHANGED)
        }
        modeReceiverRegistered = runCatching { context.registerReceiver(modeChanged, changes, Context.RECEIVER_NOT_EXPORTED) }
            .onFailure { DiagnosticLog.add("Alarm", "changes of a mode cannot be followed: ${it.javaClass.simpleName}") }
            .isSuccess
    }

    private fun stopListeningForModes() {
        handler.removeCallbacks(vibrateAgain)
        if (!modeReceiverRegistered) return
        modeReceiverRegistered = false
        runCatching { context.unregisterReceiver(modeChanged) }
    }

    /**
     * S5 and the decision of 22.12.2026 (issue #261): while the alarm runs, its tone is checked
     * again and again. One that does not play vibrates, also with the vibration switched off, and
     * is started again as [AlarmToneCheck] says.
     */
    private val checkTone = Runnable {
        if (!active) return@Runnable
        // A tone started at the last check takes over only now, if it plays.
        val settled = handover.settle()
        if (settled.handedOver) settled.current?.let(::tookOver)
        val playing = settled.playing
        // A tone does not play at an alarm volume of zero; once the volume is up again, at once.
        val volume = alarmVolume()
        val newChance = volumeAtLastStart == 0 && volume > 0
        val verdict = toneCheck.checked(playing, SystemClock.elapsedRealtime(), newChance, volumeZero = volume == 0)
        if (vibration.toneChecked(playing)) vibrate()
        if (verdict.restart) {
            startToneAgain(volume)
            volumeAtLastStart = volume
        }
        follow(verdict)
    }

    /** The alarm volume when the tone was last started, to see it leave zero. */
    private var volumeAtLastStart = -1

    private fun alarmVolume(): Int = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_ALARM) }.getOrDefault(-1)

    /**
     * A new start of the tone, at full volume, beside the old one, which [handover] stops only once
     * the new one is seen playing at the next check. The sound chosen in the app may be gone: then
     * the sound of the phone, if one is set, is tried. Not at an alarm volume of zero, and not on
     * the first start after the volume left zero: there the chosen sound was never the reason.
     */
    private fun startToneAgain(volume: Int) {
        handler.removeCallbacks(ramp)
        val volumeWasTheReason = volume == 0 || volumeAtLastStart == 0
        val uri = if (ownSoundInUse && defaultIsSet && !volumeWasTheReason) defaultUri else toneUri ?: defaultUri
        handover.offer(uri?.let { sound -> play(sound, rampSeconds = null)?.let { Started(it, sound) } })
        // An alarm that began without any tone takes the first one at once.
        handover.current?.let(::tookOver)
    }

    /** A new tone took over; if it plays another sound, the chosen one is given up. */
    private fun tookOver(tone: Started) {
        if (tone.uri == toneUri) return
        if (ownSoundInUse) DiagnosticLog.add("Alarm", "the chosen alarm sound did not play, using the sound of the phone")
        ownSoundInUse = false
        toneUri = tone.uri
    }

    /** Tests: the tone stops as if its player had died; the alarm itself goes on. */
    @VisibleForTesting
    fun stopToneForTests() {
        if (!debuggable) return
        handler.removeCallbacks(ramp)
        ringtone?.let { runCatching { it.stop() } }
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
        handler.removeCallbacks(checkTone)
        runCatching { warningTone?.stop() }
        warningTone = null
        stopListeningForModes()
        vibration.ended()
        vibrator.cancel()
        handover.stopAll()
        toneUri = null
        active = false
        if (reportedMissing) {
            reportedMissing = false
            onToneMissing?.invoke(false)
        }
        // After the tone: putting the volume back must not be heard as a drop.
        restoreAlarmVolume()
    }

    companion object {
        private const val RAMP_STEP_MS = 250L

        /**
         * Between the word that a mode changed and the new start of the vibration. Android tells a
         * change of the rules before it lifts the block on vibrations (AOSP, `ZenModeHelper`).
         */
        private const val MODE_SETTLE_MS = 500L

        /** `NotificationManager.ACTION_CONSOLIDATED_NOTIFICATION_POLICY_CHANGED`, newer than minSdk; older phones never send it. */
        private const val ACTION_CONSOLIDATED_POLICY_CHANGED = "android.app.action.CONSOLIDATED_NOTIFICATION_POLICY_CHANGED"

        /**
         * Tests: so many of the next tones fail to start, as on a phone whose alarm sound cannot
         * be played. Only a debug build reads it.
         */
        @Volatile
        @VisibleForTesting
        var failingTonesForTests: Int = 0
    }
}
