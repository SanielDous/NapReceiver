package io.github.sanieldous.napreceiver.playback

import io.github.sanieldous.napreceiver.core.settings.SettingsSpec
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState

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

    /** State of the watchdog as text, for the screen. Empty while monitoring is off. */
    @Volatile
    var watchdogText: String = ""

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

    /** True while the alarm sound is playing. The alarm screen closes when this ends. */
    @Volatile
    var alarmSounding: Boolean = false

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
     * The latest message for the user (failed start, connection back, new address, resumed), shown
     * in the app. Setting it makes it an information; [tellStartFailed] makes it a warning.
     */
    @Volatile
    var notice: String = ""
        set(value) {
            field = value
            noticeStartFailed = false
        }

    /**
     * F22a: [notice] says that monitoring did not start. Only then does "monitoring is off" stand
     * in the warning tone; an information that stays after a stop leaves it calm.
     */
    @Volatile
    var noticeStartFailed: Boolean = false
        private set

    /** F22a: the notice that monitoring did not start, a warning until it is dismissed. */
    fun tellStartFailed(text: String) {
        notice = text
        noticeStartFailed = true
    }

    /**
     * F10c: the video decoder is released while the app is not visible. The prototype can switch
     * this off to compare the battery use.
     */
    @Volatile
    var skipVideoDecodeInBackground: Boolean = true

    /** F26: minutes until an acknowledged alarm returns, as set for the running monitoring. */
    @Volatile
    var alarmRepeatMinutes: Int = SettingsSpec.alarmRepeatMinutes.default

    /** F38: counts the changes the service made to the stored camera; the screens read it again. */
    @Volatile
    var storedCameraVersion: Int = 0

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

    /** F29a: hint that the camera has been silent for a long time, empty if there is none. */
    @Volatile
    var silenceText: String = ""

    /** Prototype only: the silence hint comes after two minutes instead of the setting. */
    @Volatile
    var shortSilenceHint: Boolean = false

    fun set(foreground: Boolean) {
        if (this.foreground == foreground) return
        this.foreground = foreground
        listener?.invoke()
    }
}
