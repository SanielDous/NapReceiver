package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    // F42: the hint is on the screen; a notice that rings has done its job.
    onEndedHintShown: () -> Unit = {},
    onRaiseVolume: () -> Unit = {},
) {
    // What the service says, not what the controller believes: a call has a word in it (F33).
    val muted = ui.silent
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .semantics { isTraversalGroup = true },
        // Issue #114, navigation B: the home screen is the one main screen. The camera screen and the
        // settings open above it from the top bar and lead back to it.
        topBar = { HomeTopBar(alarmSounding = ui.alarmSounding, onOpenCamera = onOpenCamera, onOpenSettings = onOpenSettings) },
        // Edge to edge: the bars keep clear of the system bars and of a cutout themselves, the
        // content keeps clear of them through the padding of the scaffold.
        contentWindowInsets = WindowInsets.safeDrawing,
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
                .verticalScroll(rememberScrollState())
                // O11: TalkBack reads the state first (below), wherever it stands on the screen; the
                // content comes before the buttons at the bottom and the top bar (issue #114).
                .semantics {
                    isTraversalGroup = true
                    traversalIndex = -1f
                },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Issue #93, decision of 12.12.2026: the state is the one thing this screen is for. It is
            // the largest line, the name of the camera stands small above it, and the reasons for
            // not hearing the camera follow below. TalkBack reads the state first, then the name.
            // All of it stands above the picture, so that it stays visible in landscape.
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.semantics {
                    isTraversalGroup = true
                    traversalIndex = -1f
                },
            ) {
                Text(
                    text = camera?.settings?.name ?: stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("home_title"),
                )
                StateLine(ui)
                HearingHints(ui, muted, onRaiseVolume)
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
                    // F22a: a failed start is a warning; "connection back" and the like inform.
                    color = if (ui.noticeStartFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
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

/**
 * Issue #114, navigation B: the name of the app, and the ways to the camera screen and the settings
 * as symbols at the top right. While an alarm sounds the settings cannot be opened: they have no
 * button to acknowledge it (issue #93). The camera screen has one and stays within reach. With a
 * large font the name gets smaller instead of pushing the symbols off the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeTopBar(alarmSounding: Boolean, onOpenCamera: () -> Unit, onOpenSettings: () -> Unit) {
    val titleSize = MaterialTheme.typography.titleLarge.fontSize
    TopAppBar(
        title = {
            Text(
                text = stringResource(R.string.app_name),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = MIN_TITLE_SP.sp, maxFontSize = titleSize),
                modifier = Modifier
                    .semantics { heading() }
                    .testTag("home_bar_title"),
            )
        },
        actions = {
            BarAction(
                icon = R.drawable.ic_videocam,
                label = stringResource(R.string.action_camera),
                onClick = onOpenCamera,
                tag = "home_camera",
            )
            BarAction(
                icon = R.drawable.ic_settings,
                label = stringResource(R.string.action_settings),
                onClick = onOpenSettings,
                tag = "home_settings",
                enabled = !alarmSounding,
                lockedReason = stringResource(R.string.home_settings_locked),
            )
        },
        // The top of the screen and, in landscape, a cutout at the side.
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        // O11: TalkBack reads the state and the rest of the screen first, the bar last.
        modifier = Modifier
            .semantics { traversalIndex = 1f }
            .testTag("home_top_bar"),
    )
}

/**
 * A symbol in the top bar: 48 dp to tap, a name for TalkBack, and the name as a tooltip on a long
 * press. A locked one says why, to TalkBack and in the tooltip.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BarAction(
    icon: Int,
    label: String,
    onClick: () -> Unit,
    tag: String,
    enabled: Boolean = true,
    lockedReason: String? = null,
) {
    val why = lockedReason?.takeIf { !enabled }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(if (why == null) label else "$label. $why") } },
        state = rememberTooltipState(),
    ) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .semantics { if (why != null) stateDescription = why }
                .testTag(tag),
        ) {
            Icon(painterResource(icon), contentDescription = label)
        }
    }
}

/** How the state line of the home screen looks. */
enum class StateTone {
    /** Monitoring is off: set apart from every state of a running monitor (issue #93). */
    OFF,

    /** Monitoring runs, and nothing is wrong that the user has to know about. */
    CALM,

    /** An alarm, an outage, or a connection the user does not hear (issue #93). */
    WARNING,
}

/**
 * Issue #93: the tone of the state line. Only for tests, which check that "off" looks different
 * from a running monitor; TalkBack reads the words, which differ anyway. It stands on a node of its
 * own around the line, not on the line that TalkBack announces.
 */
val HomeStateTone = SemanticsPropertyKey<StateTone>("HomeStateTone")
var SemanticsPropertyReceiver.homeStateTone by HomeStateTone

/**
 * F41: a resume before any alarm is said calmly. F22a: so is a start that has not connected yet,
 * "connecting" until its grace period ends, and a change of mode (F22c) is no warning either.
 * Issue #93: a connection the user does not hear is a warning as well. An alarm that sounds after
 * monitoring has ended (F41) is a warning, not "off", and so is "off" after monitoring ended by
 * itself (F42) or a start failed (F22a), until that is dismissed: the hint that says so may be out
 * of view. A notice that only informs (connection back, new address) leaves "off" as it is.
 */
internal fun stateTone(ui: MonitorUi): StateTone = when {
    ui.alarm || ui.alarmSounding -> StateTone.WARNING
    !ui.running && (ui.endedUnexpectedly || (ui.noticeStartFailed && ui.notice.isNotEmpty())) -> StateTone.WARNING
    !ui.running -> StateTone.OFF
    ui.hearingInState || (ui.state == WatchdogState.INTERRUPTED && !ui.resuming && !ui.starting) -> StateTone.WARNING
    else -> StateTone.CALM
}

/** The state of the monitor: the largest line of the home screen, and a heading for TalkBack. */
@Composable
private fun StateLine(ui: MonitorUi) {
    val tone = stateTone(ui)
    // The tone for the tests stands on a node of its own, so that the line TalkBack announces
    // carries only what TalkBack reads.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                traversalIndex = -1f
                homeStateTone = tone
            }
            .testTag("home_state_tone"),
    ) {
        StateText(ui, tone)
    }
}

@Composable
private fun StateText(ui: MonitorUi, tone: StateTone) {
    val off = tone == StateTone.OFF
    // F22a: "Connecting…" during the grace period of a start names the cause of its failed attempt
    // on a second line. The state stays the largest line; the cause follows smaller, like a reason.
    val text = if (ui.running) ui.stateText else stringResource(R.string.home_monitoring_off)
    val state = text.substringBefore('\n')
    val detail = text.substringAfter('\n', "")
    val color = when (tone) {
        StateTone.OFF -> MaterialTheme.colorScheme.onSurfaceVariant
        StateTone.CALM -> MaterialTheme.colorScheme.onSurface
        StateTone.WARNING -> MaterialTheme.colorScheme.error
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        // O11: TalkBack hears the cause with the state, in the one announcement of the line. The
        // second line appears and goes with the cause; a live region of its own would not be
        // announced as it appears, or the cause twice.
        StateHeadline(state, color, off, spoken = if (detail.isEmpty()) state else "$state. $detail")
        if (detail.isNotEmpty()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyLarge,
                color = color,
                modifier = Modifier
                    .semantics { hideFromAccessibility() }
                    .testTag("home_state_detail"),
            )
        }
    }
}

@Composable
private fun StateHeadline(text: String, color: Color, off: Boolean, spoken: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall,
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            // "Off" stands on a surface of its own, so that it never looks like a running monitor.
            .then(
                if (off) {
                    Modifier.background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.medium)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = if (off) 12.dp else 0.dp, vertical = if (off) 8.dp else 0.dp)
            // O11: TalkBack says when the state changes, also when nobody looks; it reads the
            // state first, before the name of the camera above it.
            .semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
                traversalIndex = -1f
                contentDescription = spoken
            }
            .testTag("home_state"),
    )
}

/**
 * Why the user does not hear the camera, right below the state. The same order as the media card
 * (Hearing): the service sets volumeZero only when neither the user's mute nor a call explains the
 * silence, for example once the user asked for the sound during a call.
 */
@Composable
private fun HearingHints(ui: MonitorUi, muted: Boolean, onRaiseVolume: () -> Unit) {
    if (ui.running && ui.volumeZero) {
        // F11, F33: the media volume of the phone at zero is silence as well, and the app can help
        // with it: the same way out as in the checks before a start (F27).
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
}

/**
 * F30: shows at a glance that sound arrives. Issue #93: in words a parent understands at night,
 * without a number in dBFS; the debug screen keeps the number.
 */
@Composable
private fun SoundLevel(levelDbfs: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.home_sound_from_camera),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("home_level_label"),
        )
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
    // Issue #114: mute, the confirmed stop and the acknowledge are felt in the dark. Android leaves
    // it out while touch feedback is switched off on the phone.
    val haptics = LocalHapticFeedback.current
    // F12, issue #93: "stop" asks first. A thumb that wanted "mute" must not end the night.
    var askStop by rememberSaveable { mutableStateOf(false) }
    // Nothing to ask once monitoring has ended some other way. And an alarm that begins while the
    // question is open must not hide behind it: its button is the one that matters then. Asked
    // during an alarm, the question stays until it is answered.
    LaunchedEffect(ui.running, ui.alarmSounding) {
        if (!ui.running || ui.alarmSounding) askStop = false
    }
    if (askStop) {
        AlertDialog(
            onDismissRequest = { askStop = false },
            title = { Text(stringResource(R.string.stop_question_title)) },
            text = { Text(stringResource(R.string.stop_question_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        askStop = false
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        onStop()
                    },
                    modifier = Modifier.testTag("home_stop_confirm"),
                ) {
                    Text(stringResource(R.string.action_stop))
                }
            },
            dismissButton = {
                TextButton(onClick = { askStop = false }, modifier = Modifier.testTag("home_stop_keep")) {
                    Text(stringResource(R.string.action_keep_monitoring))
                }
            },
            modifier = Modifier.testTag("home_stop_question"),
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // Edge to edge: the buttons end above the gesture bar or the buttons of Android.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(16.dp)
            .testTag("home_bottom_actions"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // O12: the test alarm is acknowledged with the same button; it is no alarm, so nothing
        // else on this screen gives way to it.
        if (ui.alarmSounding || ui.testAlarmSounding) {
            Button(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    onAcknowledge()
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = tall
                    .fillMaxWidth()
                    .testTag("home_acknowledge"),
            ) {
                Text(stringResource(R.string.action_acknowledge))
            }
        }
        // Room between mute and stop, so that a thumb on its way to one does not hit the other.
        Row(horizontalArrangement = Arrangement.spacedBy(if (ui.running) 32.dp else 12.dp)) {
            when {
                ui.running -> {
                    // Issue #93: the words on the button are what a tap does; TalkBack says the
                    // state as well.
                    val soundState = stringResource(if (muted) R.string.state_sound_off else R.string.state_sound_on)
                    OutlinedButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            controller?.volume = if (muted) 1f else 0f
                        },
                        enabled = controller != null,
                        modifier = tall
                            .weight(1f)
                            .semantics { stateDescription = soundState }
                            .testTag("home_mute"),
                    ) {
                        Text(stringResource(if (muted) R.string.action_unmute else R.string.action_mute))
                    }
                    // Outlined like mute: while all is well, ending the night is not the action the
                    // screen offers first.
                    OutlinedButton(
                        onClick = { askStop = true },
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

                // F41: while the alarm that says monitoring ended sounds, it is acknowledged first.
                // A start would end it unacknowledged, or do nothing at all behind a check.
                else -> Button(
                    onClick = { onStart(camera) },
                    enabled = !ui.alarmSounding,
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

/** The smallest size of the name in the top bar, with a large font on a narrow phone. */
private const val MIN_TITLE_SP = 12

/** Level at which the bar is empty. The resting level of a camera lies around -70 dBFS. */
private const val QUIET_DBFS = -70
