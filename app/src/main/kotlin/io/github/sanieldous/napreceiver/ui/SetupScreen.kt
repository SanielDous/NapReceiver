package io.github.sanieldous.napreceiver.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.FirstStart
import io.github.sanieldous.napreceiver.core.start.SetupSituation
import io.github.sanieldous.napreceiver.core.start.SetupStep
import io.github.sanieldous.napreceiver.core.start.StartChecks
import io.github.sanieldous.napreceiver.core.start.StartProblem
import io.github.sanieldous.napreceiver.playback.MonitorMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * O8: the guided first start, one thing per screen, in the order of the spec. Each step says in
 * one sentence why it is there. Only the safety note (O13) has to be acknowledged; every other
 * step can be skipped, and what is still missing shows up in the checks before a start.
 */
@Composable
fun SetupScreen(
    step: SetupStep,
    situation: SetupSituation,
    camera: Camera?,
    settings: AppSettings,
    monitoring: Boolean,
    deviceState: () -> DeviceState,
    onTest: suspend (String) -> ConnectionTestResult,
    onFixStartProblem: (StartProblem) -> Unit,
    onOpenCamera: () -> Unit,
    onNext: () -> Unit,
    onBack: (() -> Unit)?,
    testAlarmSounding: Boolean = false,
    testAlarmEnded: MonitorMode.TestAlarmEnded? = null,
    onTestAlarm: () -> Unit = {},
    onAcknowledgeTestAlarm: () -> Unit = {},
) {
    // The way out of a step often leads through Android; coming back, the screen is current again.
    var device by remember { mutableStateOf(deviceState()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(DEVICE_REFRESH_MS)
            device = deviceState()
        }
    }
    var tested by rememberSaveable(camera) { mutableStateOf(false) }
    var alarmTried by rememberSaveable { mutableStateOf(false) }
    // While the test alarm sounds, its red button is the one that matters.
    val alarmSounding = testAlarmSounding && step == SetupStep.TEST_ALARM
    // Whether the thing of the step is done; until then the button says "Skip".
    val done = when (step) {
        SetupStep.SAFETY_NOTE -> true
        SetupStep.LOCAL_NETWORK -> device.localNetworkAllowed
        SetupStep.CAMERA -> camera != null
        SetupStep.CONNECTION_TEST -> tested
        SetupStep.NOTIFICATIONS ->
            device.notificationsAllowed && !StartChecks.fullScreenMissing(device) && !StartChecks.alarmChannelOff(device) &&
                !device.noticeChannelsBlocked
        SetupStep.BATTERY -> !device.batteryOptimized
        SetupStep.TEST_ALARM -> alarmTried
    }
    val last = FirstStart.next(step, situation) == null

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("setup"),
        topBar = { ScreenTopBar(title = stringResource(R.string.settings_setup_title), onBack = onBack, backTag = "setup_back") },
        bottomBar = {
            // Issue #93: one filled button per screen, and it does the thing of the step. Until the
            // step is done that button stands in the step itself, and the way on is a quiet "Skip"
            // that a tired thumb does not take for "Next".
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(16.dp),
            ) {
                val wide = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                val filled = wide.semantics { filledButton = true }
                when {
                    // O13: the one step that cannot be skipped.
                    step == SetupStep.SAFETY_NOTE -> Button(onClick = onNext, modifier = filled.testTag("setup_acknowledge")) {
                        Text(stringResource(R.string.action_understood))
                    }

                    !done -> TextButton(
                        onClick = onNext,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { filledButton = false }
                            .testTag("setup_skip"),
                    ) {
                        Text(stringResource(R.string.action_skip))
                    }

                    // The test alarm sounds: "Acknowledge alarm" above is the one filled button.
                    alarmSounding -> OutlinedButton(
                        onClick = onNext,
                        modifier = wide
                            .semantics { filledButton = false }
                            .testTag("setup_next"),
                    ) {
                        Text(stringResource(if (last) R.string.action_done else R.string.action_continue))
                    }

                    else -> Button(onClick = onNext, modifier = filled.testTag("setup_next")) {
                        Text(stringResource(if (last) R.string.action_done else R.string.action_continue))
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // O8: the connection test always counts, with or without a camera, so the total stays.
            Text(
                stringResource(R.string.setup_step_count, FirstStart.number(step, situation), FirstStart.steps(situation).size),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("setup_step_count"),
            )
            when (step) {
                SetupStep.SAFETY_NOTE -> {
                    Heading(R.string.setup_safety_title)
                    SafetyNoteText(vpnOverMobileData = settings.vpnOverMobileData)
                }

                SetupStep.LOCAL_NETWORK -> PermissionStep(
                    title = R.string.setup_network_title,
                    why = R.string.setup_network_why,
                    detail = R.string.setup_network_detail,
                    allowed = device.localNetworkAllowed,
                    ifRefused = R.string.setup_network_if_refused,
                    onAllow = { onFixStartProblem(StartProblem.LOCAL_NETWORK_DENIED) },
                )

                SetupStep.CAMERA -> {
                    Heading(R.string.setup_camera_title)
                    Text(stringResource(R.string.setup_camera_why))
                    Text(
                        if (camera == null) {
                            stringResource(R.string.setup_camera_none)
                        } else {
                            stringResource(R.string.setup_camera_stored, camera.settings.name)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.testTag("setup_camera_state"),
                    )
                    // The camera screen of the app, with its search (F40) and its test (F3).
                    StepAction(
                        primary = camera == null,
                        onClick = onOpenCamera,
                        tag = "setup_open_camera",
                        text = if (camera == null) R.string.action_setup_camera else R.string.action_change_camera,
                    )
                }

                SetupStep.CONNECTION_TEST -> ConnectionTestStep(
                    camera = camera,
                    monitoring = monitoring,
                    tested = tested,
                    onTest = onTest,
                    onAllowLocalNetwork = { onFixStartProblem(StartProblem.LOCAL_NETWORK_DENIED) },
                    onOpenCamera = onOpenCamera,
                    onPassed = { tested = true },
                )

                SetupStep.NOTIFICATIONS -> {
                    PermissionStep(
                        title = R.string.setup_notifications_title,
                        why = R.string.setup_notifications_why,
                        detail = null,
                        allowed = device.notificationsAllowed,
                        ifRefused = R.string.setup_notifications_if_refused,
                        onAllow = { onFixStartProblem(StartProblem.NOTIFICATIONS_DENIED) },
                    )
                    // Issue #93: the alarm has a channel of its own, which can be switched off alone.
                    if (StartChecks.alarmChannelOff(device)) {
                        Text(
                            stringResource(R.string.start_problem_alarm_channel_title),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.testTag("setup_alarm_channel"),
                        )
                        Text(stringResource(R.string.start_problem_alarm_channel_text), style = MaterialTheme.typography.bodySmall)
                        StepAction(
                            primary = true,
                            onClick = { onFixStartProblem(StartProblem.ALARM_CHANNEL_BLOCKED) },
                            tag = "setup_alarm_channel_open",
                            text = R.string.action_open_setting,
                        )
                    }
                    // A channel of safety notices that is switched off, said like the alarm channel.
                    if (device.notificationsAllowed && device.noticeChannelsBlocked) {
                        Text(
                            stringResource(R.string.start_problem_notice_channels_title),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.testTag("setup_notice_channels"),
                        )
                        Text(stringResource(R.string.start_problem_notice_channels_text), style = MaterialTheme.typography.bodySmall)
                        StepAction(
                            // Issue #93: one filled button; the alarm screen comes first.
                            primary = !StartChecks.alarmChannelOff(device) && !StartChecks.fullScreenMissing(device),
                            onClick = { onFixStartProblem(StartProblem.NOTICE_CHANNELS_BLOCKED) },
                            tag = "setup_notice_channels_open",
                            text = R.string.action_open_setting,
                        )
                    }
                    // G3: notifications alone do not open the alarm screen over the lock screen.
                    if (StartChecks.fullScreenMissing(device)) {
                        Text(
                            stringResource(R.string.start_problem_full_screen_title),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.testTag("setup_full_screen"),
                        )
                        Text(stringResource(R.string.start_problem_full_screen_text), style = MaterialTheme.typography.bodySmall)
                        // The thing left to do once notifications are allowed; until then "Allow" is.
                        StepAction(
                            primary = device.notificationsAllowed,
                            onClick = { onFixStartProblem(StartProblem.FULL_SCREEN_DENIED) },
                            tag = "setup_full_screen_open",
                            text = R.string.action_open_setting,
                        )
                    }
                }

                SetupStep.BATTERY -> {
                    Heading(R.string.setup_battery_title)
                    Text(stringResource(R.string.setup_battery_why))
                    StateLine(
                        if (device.batteryOptimized) R.string.setup_battery_on else R.string.setup_battery_off,
                    )
                    if (device.batteryOptimized) {
                        Text(stringResource(R.string.setup_battery_how), style = MaterialTheme.typography.bodySmall)
                        // G4: the list of Android. Whatever the answer there, the next step follows.
                        StepAction(
                            primary = true,
                            onClick = { onFixStartProblem(StartProblem.BATTERY_OPTIMIZED) },
                            tag = "setup_battery_open",
                            text = R.string.action_open_setting,
                        )
                    }
                }

                SetupStep.TEST_ALARM -> {
                    TestAlarmStep(
                        settings = settings,
                        tried = alarmTried,
                        // The same rule as the check before a start, with the settings of the user.
                        alarmVolume = StartChecks.alarmVolumeProblem(device, settings),
                        monitoring = monitoring,
                        sounding = testAlarmSounding,
                        ended = testAlarmEnded,
                        onFixStartProblem = onFixStartProblem,
                        onStart = {
                            alarmTried = true
                            onTestAlarm()
                        },
                        onAcknowledge = onAcknowledgeTestAlarm,
                    )
                    // Issue #93: the last thing to know before the first night.
                    Text(stringResource(R.string.setup_media_card), modifier = Modifier.testTag("setup_media_card"))
                }
            }
        }
    }
}

/**
 * The thing a step is for. Filled while it is still to do, so that it is the one filled button on
 * the screen; once it is done the filled button is the way on, and this one steps back.
 */
@Composable
private fun StepAction(primary: Boolean, onClick: () -> Unit, tag: String, text: Int, enabled: Boolean = true) {
    val modifier = Modifier
        .heightIn(min = 48.dp)
        .semantics { filledButton = primary }
        .testTag(tag)
    if (primary) {
        Button(onClick = onClick, enabled = enabled, modifier = modifier) { Text(stringResource(text)) }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier) { Text(stringResource(text)) }
    }
}

/**
 * O13: the same words at the first start and in the settings. N4a: with the way through a VPN app
 * over mobile data allowed, the note does not say that the app never uses mobile data.
 */
@Composable
fun SafetyNoteText(vpnOverMobileData: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("safety_note")) {
        Text(stringResource(R.string.setup_safety_medical), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.setup_safety_supervision))
        Text(stringResource(R.string.setup_safety_alarm_meaning))
        Text(
            stringResource(if (vpnOverMobileData) R.string.setup_safety_unencrypted_vpn else R.string.setup_safety_unencrypted),
            modifier = Modifier.testTag("safety_note_network"),
        )
        Text(stringResource(R.string.setup_safety_no_alarm))
    }
}

/** The title of a step. It is announced when the step changes, so that TalkBack users notice. */
@Composable
private fun Heading(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics {
            heading()
            liveRegion = LiveRegionMode.Polite
        },
    )
}

/** The state of a step in words, never by colour alone, and announced when it changes. */
@Composable
private fun StateLine(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("setup_state"),
    )
}

/**
 * N5a and notifications: says why, then lets Android ask, the same way the checks before a start
 * do. Once Android no longer asks, that way opens the settings of the app instead.
 */
@Composable
private fun PermissionStep(
    title: Int,
    why: Int,
    detail: Int?,
    allowed: Boolean,
    ifRefused: Int,
    onAllow: () -> Unit,
) {
    Heading(title)
    Text(stringResource(why))
    detail?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
    StateLine(if (allowed) R.string.setup_allowed else R.string.setup_not_allowed)
    if (allowed) return
    StepAction(primary = true, onClick = onAllow, tag = "setup_allow", text = R.string.action_allow)
    Text(stringResource(ifRefused), style = MaterialTheme.typography.bodySmall)
}

/** F3 for the camera just set up, with the result view of the camera screen. */
@Composable
private fun ConnectionTestStep(
    camera: Camera?,
    monitoring: Boolean,
    tested: Boolean,
    onTest: suspend (String) -> ConnectionTestResult,
    onAllowLocalNetwork: () -> Unit,
    onOpenCamera: () -> Unit,
    onPassed: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var results by remember(camera) { mutableStateOf(emptyList<Pair<Int, ConnectionTestResult>>()) }
    Heading(R.string.setup_test_title)
    Text(stringResource(R.string.setup_test_why))
    if (camera == null) {
        // The step stays in its place, so that the count of the steps does not jump (issue #93).
        Text(
            stringResource(R.string.setup_test_no_camera),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("setup_test_no_camera"),
        )
        StepAction(primary = true, onClick = onOpenCamera, tag = "setup_open_camera", text = R.string.action_setup_camera)
        return
    }
    fun runTest() {
        testing = true
        results = emptyList()
        scope.launch {
            try {
                val found = mutableListOf(R.string.camera_test_main to connectionTest(onTest, camera.mainStreamUrl))
                val background = camera.backgroundStreamUrl
                if (background.isNotEmpty() && background != camera.mainStreamUrl) {
                    // One after the other: many cameras allow few connections.
                    found += R.string.camera_test_background to connectionTest(onTest, background)
                }
                results = found
            } finally {
                testing = false
            }
        }
    }
    val testModifier = Modifier
        .heightIn(min = 48.dp)
        .semantics { filledButton = !tested }
        .testTag("setup_test")
    // F15: never a second connection beside monitoring.
    val canTest = !testing && !monitoring
    val buttonText = stringResource(if (testing) R.string.camera_test_running else R.string.action_test_connection)
    // Once the test passed, the way on is the filled button.
    if (tested) {
        OutlinedButton(onClick = ::runTest, enabled = canTest, modifier = testModifier) { Text(buttonText) }
    } else {
        Button(onClick = ::runTest, enabled = canTest, modifier = testModifier) { Text(buttonText) }
    }
    if (monitoring) {
        Text(stringResource(R.string.setup_test_not_while_monitoring), modifier = Modifier.testTag("setup_test_locked"))
        return
    }
    results.forEach { (label, result) -> TestResult(label, result, onAllowLocalNetwork) }
    val passed = results.isNotEmpty() &&
        results.all { (_, result) -> result is ConnectionTestResult.Reachable && result.hasAudio }
    LaunchedEffect(passed) { if (passed) onPassed() }
    if (results.isNotEmpty() && !passed) {
        Text(stringResource(R.string.setup_test_failed), style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * O8, O12 (decision of 12.12.2026, issues #92 and #93): the test alarm of the service, the way of
 * a real alarm, with the alarm settings of the user, its notification and the alarm screen, said
 * as a test. It goes on when the step or the app is left, so that the alarm screen can be seen
 * over the lock screen, and ends with "acknowledge", when monitoring starts, and after a minute by
 * itself. It cannot start while monitoring runs, so that it can never cover or be taken for a real
 * alarm.
 */
@Composable
private fun TestAlarmStep(
    settings: AppSettings,
    tried: Boolean,
    alarmVolume: StartProblem?,
    monitoring: Boolean,
    sounding: Boolean,
    ended: MonitorMode.TestAlarmEnded?,
    onFixStartProblem: (StartProblem) -> Unit,
    onStart: () -> Unit,
    onAcknowledge: () -> Unit,
) {
    Heading(R.string.setup_alarm_title)
    Text(stringResource(R.string.setup_alarm_why))
    if (alarmVolume != null) {
        // The same words as the check before a start.
        Text(
            stringResource(startProblemTitle(alarmVolume)),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("setup_alarm_volume_title"),
        )
        Text(
            stringResource(startProblemText(alarmVolume, settings.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM)),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("setup_alarm_volume_text"),
        )
        if (alarmVolume in RAISES_ALARM_VOLUME) {
            OutlinedButton(
                onClick = { onFixStartProblem(alarmVolume) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("setup_alarm_volume"),
            ) {
                Text(stringResource(R.string.action_raise_volume))
            }
            Text(
                stringResource(R.string.start_problem_alarm_volume_raise_note),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("setup_alarm_volume_note"),
            )
        }
    }
    // Once it was tried, "Done" is the filled button and this one can be tried again.
    TestAlarmControls(
        sounding = sounding,
        ended = ended,
        monitoring = monitoring,
        repeatMinutes = settings.alarmRepeatMinutes,
        primary = !tried,
        tag = "setup_alarm",
        onStart = onStart,
        onAcknowledge = onAcknowledge,
    )
    if (!sounding) {
        Text(stringResource(R.string.setup_alarm_settings_hint), style = MaterialTheme.typography.bodySmall)
    }
}

private const val DEVICE_REFRESH_MS = 500L
