package io.github.sanieldous.napreceiver.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.net.TrafficStats
import android.os.Process
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import kotlinx.coroutines.delay

private data class PlayerStatus(
    val playbackState: Int = Player.STATE_IDLE,
    val playing: Boolean = false,
    val error: String? = null,
    val tracks: List<String> = emptyList(),
)

/**
 * The debug screen, kept from the prototype until the first public release. It is a measuring tool:
 * enter a stream, start it, watch state, tracks and the received data rate.
 */
@Composable
fun PrototypeScreen(
    controller: Player?,
    initialUrl: String,
    initialBackgroundUrl: String,
    initialUser: String,
    initialPassword: String,
    onStart: (url: String, backgroundUrl: String, user: String, password: String) -> Unit,
    onStop: () -> Unit,
    onVideoWanted: (Boolean) -> Unit,
    detailedLog: Boolean,
    onDetailedLog: (Boolean) -> Unit,
    // Issue #114: it opens from the settings, under "Diagnostics", and leads back there.
    onBack: () -> Unit = {},
) {
    var url by rememberSaveable { mutableStateOf(initialUrl) }
    var backgroundUrl by rememberSaveable { mutableStateOf(initialBackgroundUrl) }
    // F4: credentials do not go into the saved state of the screen.
    var user by remember { mutableStateOf(initialUser) }
    var password by remember { mutableStateOf(initialPassword) }
    var videoWanted by rememberSaveable { mutableStateOf(true) }
    val status = rememberPlayerStatus(controller)
    val receiveRate = rememberReceiveRateKbit()

    NapTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = { ScreenTopBar(title = stringResource(R.string.action_debug), onBack = onBack, backTag = "debug_back") },
            // Edge to edge: clear of the system bars, a cutout and the keyboard.
            contentWindowInsets = WindowInsets.safeDrawing,
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("debug_screen"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VideoView(controller, keepScreenOn = true)

                Text(stringResource(R.string.status_line, stateText(status)))
                Text(stringResource(R.string.receive_rate, receiveRate))
                Text(stringResource(R.string.audio_level, rememberAudioLevelDbfs()))
                WatchdogStatus()
                status.tracks.forEach { Text(it) }
                status.error?.let { Text(it, color = NapTheme.extended.warning) }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = videoWanted,
                        onCheckedChange = {
                            videoWanted = it
                            onVideoWanted(it)
                        },
                    )
                    Text(stringResource(R.string.video_switch), modifier = Modifier.padding(start = 12.dp))
                }

                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.field_url)) },
                    placeholder = { Text("rtsp://192.0.2.10:554/stream1") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = backgroundUrl,
                    onValueChange = { backgroundUrl = it },
                    label = { Text(stringResource(R.string.field_background_url)) },
                    placeholder = { Text("rtsp://192.0.2.10:554/stream2") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = user,
                    onValueChange = { user = it },
                    label = { Text(stringResource(R.string.field_user)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.field_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = { onStart(url, backgroundUrl, user, password) },
                        enabled = RtspUrl.isRtsp(url) && (backgroundUrl.isBlank() || RtspUrl.isRtsp(backgroundUrl)),
                    ) {
                        Text(stringResource(R.string.action_start))
                    }
                    OutlinedButton(onClick = onStop) {
                        Text(stringResource(R.string.action_stop))
                    }
                }

                Text(
                    stringResource(R.string.prototype_notice),
                    style = MaterialTheme.typography.bodySmall,
                )

                DiagnosticSection(detailedLog, onDetailedLog)
            }
        }
    }
}

@Composable
private fun stateText(status: PlayerStatus): String = when {
    status.error != null -> stringResource(R.string.state_error)
    status.playbackState == Player.STATE_IDLE -> stringResource(R.string.state_off)
    status.playbackState == Player.STATE_BUFFERING -> stringResource(R.string.state_connecting)
    status.playbackState == Player.STATE_READY && status.playing -> stringResource(R.string.state_connected)
    status.playbackState == Player.STATE_ENDED -> stringResource(R.string.state_ended)
    else -> stringResource(R.string.state_paused)
}

@OptIn(UnstableApi::class)
private fun readStatus(player: Player): PlayerStatus = PlayerStatus(
    playbackState = player.playbackState,
    playing = player.isPlaying,
    // Error messages may quote the address, so strip credentials before showing them (F4).
    error = player.playerError?.let { "${it.errorCodeName}: ${DiagnosticLog.redact(it.message.orEmpty())}" },
    tracks = player.currentTracks.groups.map { group ->
        val format = group.getTrackFormat(0)
        val selected = if (group.isSelected) "on" else "off"
        when (group.type) {
            C.TRACK_TYPE_VIDEO -> "video ${format.sampleMimeType} ${format.width}x${format.height} [$selected]"
            C.TRACK_TYPE_AUDIO -> "audio ${format.sampleMimeType} ${format.sampleRate} Hz [$selected]"
            else -> "track ${format.sampleMimeType} [$selected]"
        }
    },
)

@Composable
private fun rememberPlayerStatus(player: Player?): PlayerStatus {
    var status by remember { mutableStateOf(PlayerStatus()) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                status = readStatus(player)
            }
        }
        status = player?.let(::readStatus) ?: PlayerStatus()
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    return status
}

/**
 * P1: received data rate of this app in kbit/s, averaged over five seconds because the system
 * updates its counters in steps. Audio alone is about 64 to 100, video many times more.
 */
@Composable
private fun rememberReceiveRateKbit(): Int {
    var rate by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        val uid = Process.myUid()
        val samples = ArrayDeque<Long>()
        samples.addLast(TrafficStats.getUidRxBytes(uid))
        while (true) {
            delay(1_000)
            samples.addLast(TrafficStats.getUidRxBytes(uid))
            if (samples.size > 6) samples.removeFirst()
            val seconds = samples.size - 1
            rate = ((samples.last() - samples.first()) * 8 / 1000 / seconds).toInt()
        }
    }
    return rate
}

/** State of the watchdog and, during an alarm, the button to acknowledge it (F25). */
@Composable
private fun WatchdogStatus() {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var alarm by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var silence by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            silence = MonitorMode.silenceText
            text = MonitorMode.watchdogText
            alarm = MonitorMode.alarm
            notice = MonitorMode.notice
            delay(250)
        }
    }
    if (text.isNotEmpty()) {
        Text(
            text = stringResource(R.string.watchdog_line, text),
            color = if (alarm) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
    // F29a: a quiet hint in the normal text colour, not a warning.
    if (silence.isNotEmpty()) {
        Text(text = silence)
    }
    if (alarm) {
        Button(onClick = { context.startService(MonitorService.acknowledgeIntent(context)) }) {
            Text(stringResource(R.string.action_acknowledge))
        }
    }
    if (notice.isNotEmpty()) {
        Text(text = notice, color = NapTheme.extended.warning, style = MaterialTheme.typography.titleMedium)
        OutlinedButton(
            onClick = {
                MonitorMode.notice = ""
                notice = ""
            },
        ) {
            Text(stringResource(R.string.action_dismiss))
        }
    }
}

/** F30: current audio level in dBFS, refreshed a few times per second. */
@Composable
private fun rememberAudioLevelDbfs(): Int {
    var level by remember { mutableIntStateOf(-96) }
    LaunchedEffect(Unit) {
        while (true) {
            level = MonitorMode.levelMeter?.currentDbfs?.toInt() ?: -96
            delay(250)
        }
    }
    return level
}

/**
 * The in-memory diagnostic log with a button to copy it, e.g. into an issue. N4: what is copied is
 * the same limited and redacted text as the share action in the settings. The switch for the
 * verbose log is the stored setting "Diagnose-Log" itself, so the two can never disagree.
 */
@Composable
private fun DiagnosticSection(detailedLog: Boolean, onDetailedLog: (Boolean) -> Unit) {
    val context = LocalContext.current
    var log by remember { mutableStateOf(DiagnosticLog.text()) }
    LaunchedEffect(Unit) {
        var seen = -1
        while (true) {
            val version = DiagnosticLog.version
            if (version != seen) {
                seen = version
                log = DiagnosticLog.text()
            }
            delay(500)
        }
    }
    Text(stringResource(R.string.diagnostic_title), style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(
            onClick = {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(ClipData.newPlainText("NapReceiver log", DiagnosticLog.sharedText()))
            },
        ) {
            Text(stringResource(R.string.action_copy_log))
        }
        OutlinedButton(onClick = { DiagnosticLog.clear() }) {
            Text(stringResource(R.string.action_clear_log))
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = detailedLog, onCheckedChange = onDetailedLog)
        Text(stringResource(R.string.verbose_log_switch), modifier = Modifier.padding(start = 12.dp))
    }
    var shortHint by remember { mutableStateOf(MonitorMode.shortSilenceHint) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(
            checked = shortHint,
            onCheckedChange = {
                shortHint = it
                MonitorMode.shortSilenceHint = it
            },
        )
        Text(stringResource(R.string.short_silence_hint_switch), modifier = Modifier.padding(start = 12.dp))
    }
    var skipVideo by remember { mutableStateOf(MonitorMode.skipVideoDecodeInBackground) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(
            checked = skipVideo,
            onCheckedChange = {
                skipVideo = it
                MonitorMode.skipVideoDecodeInBackground = it
            },
        )
        Text(stringResource(R.string.skip_video_decode_switch), modifier = Modifier.padding(start = 12.dp))
    }
    var wrapGuard by remember { mutableStateOf(MonitorMode.rtpWrapGuard) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(
            checked = wrapGuard,
            onCheckedChange = {
                wrapGuard = it
                MonitorMode.rtpWrapGuard = it
            },
        )
        Text(stringResource(R.string.rtp_wrap_guard_switch), modifier = Modifier.padding(start = 12.dp))
    }
    Text(
        text = log.lines().takeLast(60).joinToString("\n"),
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
    )
}
