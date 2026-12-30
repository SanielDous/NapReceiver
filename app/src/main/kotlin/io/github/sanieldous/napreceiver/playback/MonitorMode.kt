package io.github.sanieldous.napreceiver.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.sanieldous.napreceiver.core.alarm.TestAlarm
import io.github.sanieldous.napreceiver.core.audio.Hearing
import io.github.sanieldous.napreceiver.core.settings.SettingsSpec
import io.github.sanieldous.napreceiver.core.view.StateWords
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.device.BatteryNow

/**
 * Tells the service whether the picture is wanted right now. Activity and service live in the
 * same process, so a plain object is enough. Main thread only.
 */
object MonitorMode {

    var foreground: Boolean = false
        private set

    var listener: (() -> Unit)? = null

    /** The level meter of the running service, for the level display on screen. */
    @Volatile
    var levelMeter: LevelMeter? = null

    /**
     * T1: state of the watchdog for the end-to-end tests. It lives in the main source set for now;
     * it is a plain field inside the process and costs nothing in a release build.
     */
    @Volatile
    var state: WatchdogState = WatchdogState.OFF

    /**
     * State of the watchdog in words, for the screens: state and cause apart for the home card,
     * their one text for the rest. [StateWords.NONE] while monitoring is off. One object, so that
     * a reader never gets the state of one moment with the cause of another.
     */
    @Volatile
    var stateWords: StateWords = StateWords.NONE

    /** State of the watchdog as one text. Empty while monitoring is off. */
    val watchdogText: String get() = stateWords.text

    /**
     * The connection stands, but the user does not hear the monitor, and [watchdogText] says why
     * (issue #93). The home screen shows the state in the warning colour then.
     */
    @Volatile
    var hearingInState: Boolean = false

    /** Cause of the current outage as text, empty while the stream is healthy. */
    @Volatile
    var causeText: String = ""

    /** True while the watchdog is in the alarm state, sounding or acknowledged. */
    @Volatile
    var alarm: Boolean = false

    /**
     * True while an alarm of monitoring is on and not acknowledged: its sound is meant to play, and
     * the alarm screen closes when this ends. Whether the tone really plays says [alarmToneMissing];
     * the phone vibrates in any case while the tone is missing.
     */
    @Volatile
    var alarmSounding: Boolean = false

    /**
     * Decision of 22.12.2026 (issue #261): an alarm (of monitoring or a test alarm) runs, and its
     * tone does not play now, because it could not be started or stopped by itself. The phone
     * vibrates, the app starts the tone again, and the alarm screen says so. Set by the alarm player.
     */
    @Volatile
    var alarmToneMissing: Boolean = false

    /** Title of the alarm that sounds, empty for the usual one (no connection to the camera). */
    @Volatile
    var alarmTitle: String = ""

    /**
     * F41: the alarm is about an interruption of monitoring, not about an outage going on now: the
     * alarm screen neither counts the time nor promises another attempt.
     */
    @Volatile
    var alarmOfInterruption: Boolean = false

    /** F41: monitoring is being resumed after an interruption and no alarm is due yet. */
    @Volatile
    var resuming: Boolean = false

    /**
     * F22a: the run has not connected yet and its grace period runs. It is still the start, said
     * as "connecting", not as an outage.
     */
    @Volatile
    var starting: Boolean = false

    /**
     * F42: monitoring ended without anybody ending it, and nothing runs now. The home screen says
     * so until the user has seen it or starts monitoring again.
     */
    @Volatile
    var endedUnexpectedly: Boolean = false

    /** Start of the current outage on the clock of SystemClock.elapsedRealtime(). */
    @Volatile
    var outageSinceMs: Long = 0

    /**
     * The latest message for the user (failed start, connection back, new address, resumed) and
     * whether it says that monitoring did not start, in one value: a screen that reads it while the
     * service writes never gets the text of one message with the kind of another.
     */
    class Notice(val text: String = "", val startFailed: Boolean = false)

    /** See [Notice]. Read it once and take both parts from what was read. */
    @Volatile
    var currentNotice: Notice = Notice()
        private set

    /**
     * The text of [currentNotice], shown in the app. Setting it makes it an information;
     * [tellStartFailed] makes it a warning.
     */
    var notice: String
        get() = currentNotice.text
        set(value) {
            currentNotice = Notice(value)
        }

    /**
     * F22a: [notice] says that monitoring did not start. Only then does "monitoring is off" stand
     * in the warning tone; an information that stays after a stop leaves it calm.
     */
    val noticeStartFailed: Boolean
        get() = currentNotice.startFailed

    /** F22a: the notice that monitoring did not start, a warning until it is dismissed. */
    fun tellStartFailed(text: String) {
        currentNotice = Notice(text, startFailed = true)
    }

    /**
     * O12: the test alarm of the service sounds. It is no alarm of monitoring: [alarmSounding]
     * stays false, so that no screen gives way to it and no start waits for it (decision of
     * 12.12.2026, issues #92 and #93).
     */
    @Volatile
    var testAlarmSounding: Boolean = false

    /**
     * O12: how the last test alarm ended, or why it did not start; null before the first. [number]
     * counts the ends, so that a screen sees a new end of the same kind. [tone]: whether its tone
     * played when it ended (F23); the screens add a line when it did not.
     */
    data class TestAlarmEnded(
        val how: TestAlarm.End,
        val number: Int,
        val tone: TestAlarm.ToneAtEnd = TestAlarm.ToneAtEnd.PLAYING,
    )

    @Volatile
    var testAlarmEnded: TestAlarmEnded? = null
        private set

    /** O12: a test alarm ended, or did not start. Only the service and the screen that starts it write it. */
    @Synchronized
    fun testAlarmEndedNow(how: TestAlarm.End, tone: TestAlarm.ToneAtEnd = TestAlarm.ToneAtEnd.PLAYING) {
        testAlarmEnded = TestAlarmEnded(how, (testAlarmEnded?.number ?: 0) + 1, tone)
    }

    /**
     * F5a, issue #180: since the last frame on the screen the video decoder failed or gave up, and
     * the app tries a new one now and then. With [pictureOld] the home screen says that the picture
     * is stuck. Set by the video renderer, from the playback thread.
     */
    @Volatile
    var videoDecoderFailing: Boolean = false

    /**
     * F5a: no new picture on the screen for [GatedVideoRenderer.PICTURE_OLD_AFTER_MS]
     * while the sound plays; the home screen says so over the picture, until a frame comes. Set by
     * the video renderer, from the playback thread.
     */
    @Volatile
    var pictureOld: Boolean = false

    /**
     * F8, issue #323: the stream of the session has no picture track this phone can play (sound
     * only, a picture in a format Media3's RTSP leaves out, or one no decoder of the phone takes),
     * so no picture can come while it is connected; the home screen says so in place of the picture. Not
     * for a picture track that is there but switched off on purpose (sound only in the background,
     * F10b) or whose frames do not come (connecting, F5a). Set by the service from the tracks the
     * camera described, from the main thread.
     */
    @Volatile
    var noPictureTrack: Boolean = false

    /**
     * F5a, issue #280: the session has a picture track and no frame of it came yet; the sound does
     * not wait for it, and the home screen says that there is no picture yet. Set by the video
     * renderer, from the playback thread.
     */
    @Volatile
    var pictureAwaited: Boolean = false

    /**
     * Issue #356: with [noPictureTrack], the stream does describe a picture track, but no decoder of
     * this phone takes it; the home screen says so in words of its own. Set with [noPictureTrack].
     */
    @Volatile
    var pictureUnplayable: Boolean = false

    /**
     * F5a, issue #140: the guard of the RTP sequence numbers ahead of their wrap. On by default;
     * Settings, Diagnose, Erweitert can switch it off, should it ever do harm with a camera. Not
     * stored: on again with each start of the app. Read at each connect.
     */
    @Volatile
    var rtpWrapGuard: Boolean = true

    /**
     * F5b, issue #150: the renewal of a connection before Media3's video times fall back after
     * 13 h 15 min 22 s. On by default; Settings, Diagnose, Erweitert can switch it off, should a
     * camera take the renewal badly. Not stored: on again with each start of the app. Read at each
     * tick.
     */
    @Volatile
    var sessionRenewal: Boolean = true

    /** F26: minutes until an acknowledged alarm returns, as set for the running monitoring. */
    @Volatile
    var alarmRepeatMinutes: Int = SettingsSpec.alarmRepeatMinutes.default

    /** F38: counts the changes the service made to the stored camera; the screens read it again. */
    @Volatile
    var storedCameraVersion: Int = 0

    /**
     * Issue #250, F1a: the id of the camera the running monitoring plays, empty while it is off. The
     * screens show this camera while monitoring runs, not the one chosen, should the two differ.
     */
    @Volatile
    var runCameraId: String = ""

    /** F28: warning that the phone's own battery is low, empty if there is none. */
    @Volatile
    var batteryText: String = ""

    /** F33: says that a call pauses the monitor or turns it down, empty if none does. */
    @Volatile
    var callText: String = ""

    /** F33a: what happens on a noise from the camera while the sound is off, in words. */
    @Volatile
    var noiseText: String = ""

    /** How loud the monitor plays on this phone, from 0 to 1. */
    @Volatile
    var volume: Float = 1f

    /**
     * F11, F33: the media volume of the phone is at zero while monitoring runs, and nothing the
     * app set itself (mute, call) already explains the silence.
     */
    @Volatile
    var mediaVolumeZero: Boolean = false

    /**
     * F23, F27 (issue #261, point 2): "Do not disturb" silences alarms while monitoring runs. A
     * note of its own beside what is heard; no alarm.
     */
    @Volatile
    var alarmSilencedByDnd: Boolean = false

    /**
     * F27 (issue #261, point 4): the sound of the monitor goes to a Bluetooth device while
     * monitoring runs, and the warning about it is switched on (14.3). A note; no alarm.
     */
    @Volatile
    var soundOnBluetooth: Boolean = false

    /**
     * Owner decision of 23.12.2026 (issue #261): [mediaVolumeZero] is the work of a mode of "Do not
     * disturb" (total silence, or priority mode that leaves media out), so turning up the volume
     * cannot help.
     */
    @Volatile
    var volumeZeroByDnd: Boolean = false

    /**
     * F11, F33: whether the user hears the monitor on this phone, and if not, why, as the state on
     * the screens says it. [Hearing.HEARD] while monitoring is off. Read by the hint when the app is
     * left (F9a).
     */
    @Volatile
    var hearing: Hearing = Hearing.HEARD

    /**
     * F22a: this monitoring has had a working connection, or was resumed after the death of the
     * process (F41), as the watchdog counts it. False while monitoring is off. Read by the hint
     * when the app is left (F9a).
     */
    @Volatile
    var connectedOnce: Boolean = false

    /** F33: a call is going on, also one the user asked to hear. False while monitoring is off. */
    @Volatile
    var inCall: Boolean = false

    /** F29a: hint that the camera has been silent for a long time, empty if there is none. */
    @Volatile
    var silenceText: String = ""

    /**
     * F18b: the background stream failed in this run and the main stream runs in its place, in
     * words for the home screen; empty if not.
     */
    @Volatile
    var streamText: String = ""

    /**
     * N3, issue #301: the sound stays behind and no reconnect for it is left in the bound, in words
     * for the home screen; empty if not.
     */
    @Volatile
    var delayText: String = ""

    /**
     * F18b: the id of the camera whose background stream failed in the running monitoring, empty if
     * none. Observable, so that a camera page that is open shows the note when it comes and goes.
     * Written on the main thread.
     */
    var backgroundFallbackCamera: String by mutableStateOf("")

    /**
     * Issue #114: whole minutes without sound from the camera, by the same count as the hint
     * (F29a), while the connection stands and the level can be measured; 0 otherwise.
     */
    @Volatile
    var quietMinutes: Int = 0

    /**
     * Issue #114: the battery of this phone as the check for the battery warning last read it
     * (F28), null while monitoring is off or before the first reading. The home screen shows it.
     */
    @Volatile
    var battery: BatteryNow? = null

    fun set(foreground: Boolean) {
        if (this.foreground == foreground) return
        this.foreground = foreground
        listener?.invoke()
    }
}
