package io.github.sanieldous.napreceiver.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.sanieldous.napreceiver.core.view.StateWords
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.device.BatteryNow
import io.github.sanieldous.napreceiver.playback.MonitorMode
import kotlinx.coroutines.delay

/** What the screens show of the running service. */
data class MonitorUi(
    val state: WatchdogState = WatchdogState.OFF,
    /** The state alone, the large line of the home card ("Interrupted", "Alarm", "Connecting…"). */
    val stateText: String = "",
    /** Why, on the smaller line below the state; empty where the state has no reason to say. */
    val stateCause: String = "",
    /** The connection stands, and [stateText] says why the user does not hear the monitor (issue #93). */
    val hearingInState: Boolean = false,
    val alarm: Boolean = false,
    /** True while the alarm sound plays, that is until the user acknowledges it. */
    val alarmSounding: Boolean = false,
    val notice: String = "",
    /** F22a: [notice] says that monitoring did not start; any other notice is an information. */
    val noticeStartFailed: Boolean = false,
    val silenceHint: String = "",
    /** F18b: the main stream runs in place of the background stream that failed; empty if not. */
    val streamHint: String = "",
    /** N3, issue #301: the sound stays behind and the app no longer reconnects for it; empty if not. */
    val delayHint: String = "",
    val callHint: String = "",
    val noiseHint: String = "",
    /** F11, F33: no sound of the monitor on this phone, by the user's mute or by a call. */
    val silent: Boolean = false,
    /** F11, F33: the media volume of the phone is at zero, and nothing else explains the silence. */
    val volumeZero: Boolean = false,
    /**
     * Owner decision of 23.12.2026 (issue #261): [volumeZero] comes from a mode of "Do not disturb"
     * (total silence, or priority mode that leaves media out).
     */
    val volumeZeroByDnd: Boolean = false,
    /** Issue #261, point 2: "Do not disturb" silences alarms; a note of its own, no alarm. */
    val alarmSilencedByDnd: Boolean = false,
    /** Issue #261, point 4: the sound goes to a Bluetooth device; a note of its own, no alarm. */
    val soundOnBluetooth: Boolean = false,
    val batteryWarning: String = "",
    val storedCameraVersion: Int = 0,
    /** Issue #250: the camera of the running monitoring, empty while it is off. */
    val runCameraId: String = "",
    val levelDbfs: Int = SILENT_DBFS,
    /** F42: monitoring ended without anybody ending it, and nothing runs. */
    val endedUnexpectedly: Boolean = false,
    /** F41: monitoring is being resumed after an interruption, no alarm due yet. */
    val resuming: Boolean = false,
    /** F22a: the run has not connected yet and its grace period runs. */
    val starting: Boolean = false,
    /** O12: the test alarm of the service sounds. It is no alarm: [alarmSounding] stays false. */
    val testAlarmSounding: Boolean = false,
    /** O12: how the last test alarm ended, or why it did not start. */
    val testAlarmEnded: MonitorMode.TestAlarmEnded? = null,
    /** Issue #114: the battery of this phone, as the service last read it (F28); null until read. */
    val battery: BatteryNow? = null,
    /** Issue #114: whole minutes without sound from the camera (F29a), 0 without sound data. */
    val quietMinutes: Int = 0,
    /** F5a, issue #180: the video decoder failed or gave up, and the app keeps trying a new one. */
    val videoOff: Boolean = false,
    /** F5a: no new picture on the screen for a while although the sound plays; the picture stands. */
    val pictureOld: Boolean = false,
    /** F8, issue #323: the stream has no picture track at all (sound only); no picture can come. */
    val noPictureTrack: Boolean = false,
    /** F5a, issue #280: the session has a picture track and no frame of it came yet; the sound plays. */
    val pictureAwaited: Boolean = false,
    /** Issue #356: with [noPictureTrack], a picture track is described but no decoder takes it. */
    val pictureUnplayable: Boolean = false,
) {
    val running: Boolean get() = state != WatchdogState.OFF

    /** Issue #261: a note about the phone stands while monitoring runs. */
    val deviceNote: Boolean get() = running && (alarmSilencedByDnd || soundOnBluetooth)

    companion object {
        const val SILENT_DBFS = -96
    }
}

/**
 * Reads the state of the service a few times per second. Activity and service share a process.
 * The battery comes from the service as well, which reads it for the battery warning (F28).
 */
@Composable
fun rememberMonitorUi(): MonitorUi {
    var ui by remember { mutableStateOf(readMonitorUi()) }
    LaunchedEffect(Unit) {
        while (true) {
            ui = readMonitorUi()
            delay(REFRESH_MS)
        }
    }
    return ui
}

private fun readMonitorUi(): MonitorUi {
    // Text and kind of the notice from one read: never the text of one with the kind of another.
    val notice = MonitorMode.currentNotice
    return readMonitorUi(notice)
}

private fun readMonitorUi(notice: MonitorMode.Notice, words: StateWords = MonitorMode.stateWords) = MonitorUi(
    state = MonitorMode.state,
    // State and cause from one read: never the state of one moment with the cause of another.
    stateText = words.headline,
    stateCause = words.cause,
    hearingInState = MonitorMode.hearingInState,
    alarm = MonitorMode.alarm,
    alarmSounding = MonitorMode.alarmSounding,
    notice = notice.text,
    noticeStartFailed = notice.startFailed,
    silenceHint = MonitorMode.silenceText,
    streamHint = MonitorMode.streamText,
    delayHint = MonitorMode.delayText,
    callHint = MonitorMode.callText,
    noiseHint = MonitorMode.noiseText,
    silent = MonitorMode.volume == 0f,
    volumeZero = MonitorMode.mediaVolumeZero,
    volumeZeroByDnd = MonitorMode.volumeZeroByDnd,
    alarmSilencedByDnd = MonitorMode.alarmSilencedByDnd,
    soundOnBluetooth = MonitorMode.soundOnBluetooth,
    batteryWarning = MonitorMode.batteryText,
    storedCameraVersion = MonitorMode.storedCameraVersion,
    runCameraId = MonitorMode.runCameraId,
    levelDbfs = MonitorMode.levelMeter?.currentDbfs?.toInt() ?: MonitorUi.SILENT_DBFS,
    endedUnexpectedly = MonitorMode.endedUnexpectedly,
    resuming = MonitorMode.resuming,
    starting = MonitorMode.starting,
    testAlarmSounding = MonitorMode.testAlarmSounding,
    testAlarmEnded = MonitorMode.testAlarmEnded,
    battery = MonitorMode.battery,
    quietMinutes = MonitorMode.quietMinutes,
    videoOff = MonitorMode.videoDecoderFailing,
    pictureOld = MonitorMode.pictureOld,
    noPictureTrack = MonitorMode.noPictureTrack,
    pictureAwaited = MonitorMode.pictureAwaited,
    pictureUnplayable = MonitorMode.pictureUnplayable,
)

private const val REFRESH_MS = 250L
