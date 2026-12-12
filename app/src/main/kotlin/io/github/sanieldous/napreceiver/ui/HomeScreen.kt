package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState

/**
 * F8: the screen for the night. Picture, state, sound level, and at the bottom, within reach of
 * the thumb, mute and start or stop.
 */
@Composable
fun HomeScreen(
    controller: Player?,
    camera: Camera?,
    cameraLoaded: Boolean,
    credentialsLost: Boolean,
    ui: MonitorUi,
    keepScreenOn: Boolean,
    onStart: (Camera) -> Unit,
    onStop: () -> Unit,
    onAcknowledge: () -> Unit,
    onDismissNotice: () -> Unit,
    onDismissEnded: () -> Unit,
    onOpenCamera: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDebug: () -> Unit,
    // F42: the hint is on the screen; a notice that rings has done its job.
    onEndedHintShown: () -> Unit = {},
    onRaiseVolume: () -> Unit = {},
) {
    // What the service says, not what the controller believes: a call has a word in it (F33).
    val muted = ui.silent
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            BottomActions(
                controller = controller,
                camera = camera,
                cameraLoaded = cameraLoaded,
                ui = ui,
                muted = muted,
                onStart = onStart,
                onStop = onStop,
                onAcknowledge = onAcknowledge,
                onOpenCamera = onOpenCamera,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = camera?.settings?.name ?: stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.testTag("home_title"),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onOpenCamera, modifier = Modifier.testTag("home_camera")) {
                    Text(stringResource(R.string.action_camera))
                }
                TextButton(onClick = onOpenSettings, modifier = Modifier.testTag("home_settings")) {
                    Text(stringResource(R.string.action_settings))
                }
                TextButton(onClick = onOpenDebug, modifier = Modifier.testTag("home_debug")) {
                    Text(stringResource(R.string.action_debug))
                }
            }

            // State and warnings stand above the picture, so that they stay visible in landscape.
            Text(
                text = if (ui.running) ui.stateText else stringResource(R.string.home_monitoring_off),
                style = MaterialTheme.typography.titleMedium,
                // F41: a resume before any alarm is said calmly.
                color = if (ui.alarm || ui.alarmSounding || (ui.state == WatchdogState.INTERRUPTED && !ui.resuming)) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                // O11: TalkBack says when the state changes, also when nobody looks.
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("home_state"),
            )

            // The same order as the media card (Hearing): the service sets volumeZero only when
            // neither the user's mute nor a call explains the silence, for example once the user
            // asked for the sound during a call.
            if (ui.running && ui.volumeZero) {
                // F11, F33: the media volume of the phone at zero is silence as well, and the app
                // can help with it: the same way out as in the checks before a start (F27).
                Text(
                    (stringResource(R.string.home_volume_zero_hint) + " " + ui.noiseHint).trim(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("home_volume_zero_hint"),
                )
                OutlinedButton(
                    onClick = onRaiseVolume,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("home_raise_volume"),
                ) {
                    Text(stringResource(R.string.action_raise_volume))
                }
            } else if (ui.running && ui.callHint.isNotEmpty()) {
                // F33: silence because of a call is said as such; it ends by itself.
                Text(ui.callHint, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("home_call_hint"))
            } else if (ui.running && muted) {
                Text(
                    (stringResource(R.string.home_muted_hint) + " " + ui.noiseHint).trim(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("home_muted_hint"),
                )
            }

            // F30: only while sound really arrives. The last level of a dead stream would lie.
            if (ui.state == WatchdogState.CONNECTED) SoundLevel(ui.levelDbfs)

            // F7: while the picture is on screen, unless switched off in the settings.
            VideoView(controller, keepScreenOn = ui.running && keepScreenOn)

            // F29a: a quiet hint in the normal text colour, not a warning.
            if (ui.silenceHint.isNotEmpty()) Text(ui.silenceHint)

            // F28: stays until the phone is on the charger or monitoring ends.
            if (ui.batteryWarning.isNotEmpty()) {
                Text(
                    text = ui.batteryWarning,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("home_battery_warning"),
                )
            }

            // F42: monitoring ended without a stop in the app (process died, force stop) and was not resumed.
            if (!ui.running && ui.endedUnexpectedly) {
                LaunchedEffect(Unit) { onEndedHintShown() }
                Text(
                    text = stringResource(R.string.home_ended_hint),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("home_ended_hint"),
                )
                OutlinedButton(onClick = onDismissEnded, modifier = Modifier.testTag("home_ended_dismiss")) {
                    Text(stringResource(R.string.action_dismiss))
                }
            }

            if (ui.notice.isNotEmpty()) {
                Text(
                    text = ui.notice,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("home_notice"),
                )
                OutlinedButton(onClick = onDismissNotice) { Text(stringResource(R.string.action_dismiss)) }
            }

            if (credentialsLost) {
                Text(stringResource(R.string.camera_credentials_lost), color = MaterialTheme.colorScheme.error)
            }

            Text(stringResource(R.string.home_disclaimer), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** F30: shows at a glance that sound arrives. */
@Composable
private fun SoundLevel(levelDbfs: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.audio_level, levelDbfs), style = MaterialTheme.typography.bodyMedium)
        val description = stringResource(R.string.sound_level_bar)
        LinearProgressIndicator(
            progress = { ((levelDbfs - QUIET_DBFS) / -QUIET_DBFS.toFloat()).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description }
                .testTag("home_level_bar"),
        )
    }
}

@Composable
private fun BottomActions(
    controller: Player?,
    camera: Camera?,
    cameraLoaded: Boolean,
    ui: MonitorUi,
    muted: Boolean,
    onStart: (Camera) -> Unit,
    onStop: () -> Unit,
    onAcknowledge: () -> Unit,
    onOpenCamera: () -> Unit,
) {
    val tall = Modifier.heightIn(min = 64.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (ui.alarmSounding) {
            Button(
                onClick = onAcknowledge,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = tall
                    .fillMaxWidth()
                    .testTag("home_acknowledge"),
            ) {
                Text(stringResource(R.string.action_acknowledge))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                ui.running -> {
                    OutlinedButton(
                        onClick = { controller?.volume = if (muted) 1f else 0f },
                        enabled = controller != null,
                        modifier = tall
                            .weight(1f)
                            .testTag("home_mute"),
                    ) {
                        Text(stringResource(if (muted) R.string.action_unmute else R.string.action_mute))
                    }
                    Button(
                        onClick = onStop,
                        modifier = tall
                            .weight(1f)
                            .testTag("home_stop"),
                    ) {
                        Text(stringResource(R.string.action_stop))
                    }
                }

                !cameraLoaded -> Unit

                camera == null || camera.problems().isNotEmpty() -> Button(
                    onClick = onOpenCamera,
                    modifier = tall
                        .weight(1f)
                        .testTag("home_setup_camera"),
                ) {
                    Text(stringResource(R.string.action_setup_camera))
                }

                else -> Button(
                    onClick = { onStart(camera) },
                    modifier = tall
                        .weight(1f)
                        .testTag("home_start"),
                ) {
                    Text(stringResource(R.string.action_start))
                }
            }
        }
    }
}

/** Level at which the bar is empty. The resting level of a camera lies around -70 dBFS. */
private const val QUIET_DBFS = -70
