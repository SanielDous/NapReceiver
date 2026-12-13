package io.github.sanieldous.napreceiver.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.Player
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.device.BatteryNow
import io.github.sanieldous.napreceiver.device.BatteryReader
import io.github.sanieldous.napreceiver.playback.MonitorMode
import kotlinx.coroutines.delay

/** What the screens show of the running service. */
data class MonitorUi(
    val state: WatchdogState = WatchdogState.OFF,
    val stateText: String = "",
    /** The connection stands, and [stateText] says why the user does not hear the monitor (issue #93). */
    val hearingInState: Boolean = false,
    val alarm: Boolean = false,
    /** True while the alarm sound plays, that is until the user acknowledges it. */
    val alarmSounding: Boolean = false,
    val notice: String = "",
    /** F22a: [notice] says that monitoring did not start; any other notice is an information. */
    val noticeStartFailed: Boolean = false,
    val silenceHint: String = "",
    val callHint: String = "",
    val noiseHint: String = "",
    /** F11, F33: no sound of the monitor on this phone, by the user's mute or by a call. */
    val silent: Boolean = false,
    /** F11, F33: the media volume of the phone is at zero, and nothing else explains the silence. */
    val volumeZero: Boolean = false,
    val batteryWarning: String = "",
    val storedCameraVersion: Int = 0,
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
    /** Issue #114: the battery of this phone, as the checks before a start read it; null until read. */
    val battery: BatteryNow? = null,
    /** Issue #114: whole minutes without sound from the camera (F29a), 0 without sound data. */
    val quietMinutes: Int = 0,
) {
    val running: Boolean get() = state != WatchdogState.OFF

    companion object {
        const val SILENT_DBFS = -96
    }
}

/** Reads the state of the service a few times per second. Activity and service share a process. */
@Composable
fun rememberMonitorUi(): MonitorUi {
    val context = LocalContext.current.applicationContext
    var ui by remember { mutableStateOf(readMonitorUi(battery = null)) }
    LaunchedEffect(context) {
        // The battery changes slowly, and reading it asks Android: a few times a minute is enough.
        var battery: BatteryNow? = null
        var tick = 0
        while (true) {
            if (tick++ % BATTERY_EVERY_TICKS == 0) battery = BatteryReader.read(context)
            ui = readMonitorUi(battery)
            delay(REFRESH_MS)
        }
    }
    return ui
}

private fun readMonitorUi(battery: BatteryNow?): MonitorUi {
    // Text and kind of the notice from one read: never the text of one with the kind of another.
    val notice = MonitorMode.currentNotice
    return readMonitorUi(notice, battery)
}

private fun readMonitorUi(notice: MonitorMode.Notice, battery: BatteryNow?) = MonitorUi(
    state = MonitorMode.state,
    stateText = MonitorMode.watchdogText,
    hearingInState = MonitorMode.hearingInState,
    alarm = MonitorMode.alarm,
    alarmSounding = MonitorMode.alarmSounding,
    notice = notice.text,
    noticeStartFailed = notice.startFailed,
    silenceHint = MonitorMode.silenceText,
    callHint = MonitorMode.callText,
    noiseHint = MonitorMode.noiseText,
    silent = MonitorMode.volume == 0f,
    volumeZero = MonitorMode.mediaVolumeZero,
    batteryWarning = MonitorMode.batteryText,
    storedCameraVersion = MonitorMode.storedCameraVersion,
    levelDbfs = MonitorMode.levelMeter?.currentDbfs?.toInt() ?: MonitorUi.SILENT_DBFS,
    endedUnexpectedly = MonitorMode.endedUnexpectedly,
    resuming = MonitorMode.resuming,
    starting = MonitorMode.starting,
    testAlarmSounding = MonitorMode.testAlarmSounding,
    testAlarmEnded = MonitorMode.testAlarmEnded,
    battery = battery,
    quietMinutes = MonitorMode.quietMinutes,
)

/** True while the sound of the monitor is muted on this phone. */
@Composable
fun rememberMuted(player: Player?): Boolean {
    var muted by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVolumeChanged(volume: Float) {
                muted = volume == 0f
            }
        }
        muted = player?.volume == 0f
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    return muted
}

private const val REFRESH_MS = 250L

/** The battery is read every 20th time, that is every 5 seconds. */
private const val BATTERY_EVERY_TICKS = 20
