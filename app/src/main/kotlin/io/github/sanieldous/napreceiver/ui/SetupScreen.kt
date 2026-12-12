package io.github.sanieldous.napreceiver.ui

import androidx.activity.ComponentActivity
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.playback.AlarmPlayer
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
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
    // Whether the thing of the step is done; until then the button says "Skip".
    val done = when (step) {
        SetupStep.SAFETY_NOTE -> true
        SetupStep.LOCAL_NETWORK -> device.localNetworkAllowed
        SetupStep.CAMERA -> camera != null
        SetupStep.CONNECTION_TEST -> tested
        SetupStep.NOTIFICATIONS -> device.notificationsAllowed && !StartChecks.fullScreenMissing(device)
        SetupStep.BATTERY -> !device.batteryOptimized
        SetupStep.TEST_ALARM -> alarmTried
    }
    val last = FirstStart.next(step, situation) == null
    // Large fonts: the buttons go one below the other, so that no word breaks in two.
    val stacked = LocalDensity.current.fontScale >= LARGE_FONT_SCALE

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("setup"),
        bottomBar = {
            BottomButtons(stacked) { modifier ->
                if (step == SetupStep.SAFETY_NOTE) {
                    // O13: the one step that cannot be skipped.
                    Button(onClick = onNext, modifier = modifier.testTag("setup_acknowledge")) {
                        Text(stringResource(R.string.action_understood))
                    }
                } else {
                    if (onBack != null) {
                        OutlinedButton(onClick = onBack, modifier = modifier.testTag("setup_back")) {
                            Text(stringResource(R.string.action_back))
                        }
                    }
                    Button(onClick = onNext, modifier = modifier.testTag("setup_next")) {
                        Text(
                            stringResource(
                                when {
                                    !done -> R.string.action_skip
                                    last -> R.string.action_done
                                    else -> R.string.action_continue
                                },
                            ),
                        )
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
            Text(
                stringResource(R.string.setup_step_count, FirstStart.number(step, situation), FirstStart.steps(situation).size),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("setup_step_count"),
            )
            when (step) {
                SetupStep.SAFETY_NOTE -> {
                    Heading(R.string.setup_safety_title)
                    SafetyNoteText()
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
                    Button(
                        onClick = onOpenCamera,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("setup_open_camera"),
                    ) {
                        Text(stringResource(if (camera == null) R.string.action_setup_camera else R.string.action_change_camera))
                    }
                }

                SetupStep.CONNECTION_TEST -> ConnectionTestStep(
                    camera = camera,
                    monitoring = monitoring,
                    onTest = onTest,
                    onAllowLocalNetwork = { onFixStartProblem(StartProblem.LOCAL_NETWORK_DENIED) },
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
                    // G3: notifications alone do not open the alarm screen over the lock screen.
                    if (StartChecks.fullScreenMissing(device)) {
                        Text(
                            stringResource(R.string.start_problem_full_screen_title),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.testTag("setup_full_screen"),
                        )
                        Text(stringResource(R.string.start_problem_full_screen_text), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(
                            onClick = { onFixStartProblem(StartProblem.FULL_SCREEN_DENIED) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("setup_full_screen_open"),
                        ) {
                            Text(stringResource(R.string.action_open_setting))
                        }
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
                        Button(
                            onClick = { onFixStartProblem(StartProblem.BATTERY_OPTIMIZED) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("setup_battery_open"),
                        ) {
                            Text(stringResource(R.string.action_open_setting))
                        }
                    }
                }

                SetupStep.TEST_ALARM -> TestAlarmStep(
                    settings = settings,
                    alarmVolumeOff = device.alarmVolumePercent <= 0,
                    onRaiseAlarmVolume = { onFixStartProblem(StartProblem.ALARM_VOLUME_OFF) },
                    onStarted = { alarmTried = true },
                )
            }
        }
    }
}

/** Side by side, or one below the other with large fonts. */
@Composable
private fun BottomButtons(stacked: Boolean, content: @Composable (Modifier) -> Unit) {
    if (stacked) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            content(Modifier.fillMaxWidth().heightIn(min = 48.dp))
        }
    } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            content(Modifier.weight(1f).heightIn(min = 48.dp))
        }
    }
}

/** O13: the same words at the first start and in the settings. */
@Composable
fun SafetyNoteText() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("safety_note")) {
        Text(stringResource(R.string.setup_safety_medical), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.setup_safety_supervision))
        Text(stringResource(R.string.setup_safety_alarm_meaning))
        Text(stringResource(R.string.setup_safety_unencrypted))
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
    Button(
        onClick = onAllow,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag("setup_allow"),
    ) {
        Text(stringResource(R.string.action_allow))
    }
    Text(stringResource(ifRefused), style = MaterialTheme.typography.bodySmall)
}

/** F3 for the camera just set up, with the result view of the camera screen. */
@Composable
private fun ConnectionTestStep(
    camera: Camera?,
    monitoring: Boolean,
    onTest: suspend (String) -> ConnectionTestResult,
    onAllowLocalNetwork: () -> Unit,
    onPassed: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var results by remember(camera) { mutableStateOf(emptyList<Pair<Int, ConnectionTestResult>>()) }
    Heading(R.string.setup_test_title)
    Text(stringResource(R.string.setup_test_why))
    if (camera == null) return
    Button(
        onClick = {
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
        },
        // F15: never a second connection beside monitoring.
        enabled = !testing && !monitoring,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag("setup_test"),
    ) {
        Text(stringResource(if (testing) R.string.camera_test_running else R.string.action_test_connection))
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
 * O8, O12: the real alarm sound of the app, with the alarm settings of the user: sound, volume,
 * growing louder and vibration. It plays here on this screen only. It is no alarm of the service:
 * no notification, no alarm screen, nothing in the media card, and it is refused while monitoring
 * runs, so that it can never cover or be taken for a real alarm. It ends with the button, when
 * the step or the app is left, when monitoring starts, and after a minute by itself.
 */
@Composable
private fun TestAlarmStep(
    settings: AppSettings,
    alarmVolumeOff: Boolean,
    onRaiseAlarmVolume: () -> Unit,
    onStarted: () -> Unit,
) {
    val context = LocalContext.current
    val player = remember { AlarmPlayer(context.applicationContext) }
    var sounding by remember { mutableStateOf(false) }
    var note by rememberSaveable { mutableStateOf<Int?>(null) }
    var monitoring by remember { mutableStateOf(MonitorMode.state != WatchdogState.OFF) }

    fun stop(reason: Int) {
        if (!sounding) return
        player.stop()
        sounding = false
        note = reason
        DiagnosticLog.add(LOG_TAG, "test alarm ended")
    }

    val lifecycle = (context as? ComponentActivity)?.lifecycle
    DisposableEffect(lifecycle) {
        // Nobody would see the button to stop it.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stop(R.string.setup_alarm_left)
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            // Only a test that sounds is stopped: stopping cancels every vibration of the app,
            // the one of a real alarm included.
            if (sounding) {
                player.stop()
                DiagnosticLog.add(LOG_TAG, "test alarm ended")
            }
        }
    }
    LaunchedEffect(sounding) {
        if (!sounding) return@LaunchedEffect
        delay(TEST_ALARM_MS)
        stop(R.string.setup_alarm_ended_by_itself)
    }
    LaunchedEffect(Unit) {
        while (true) {
            monitoring = MonitorMode.state != WatchdogState.OFF
            // A test must never sound beside monitoring.
            if (monitoring) stop(R.string.setup_alarm_not_while_monitoring)
            delay(DEVICE_REFRESH_MS)
        }
    }

    Heading(R.string.setup_alarm_title)
    Text(stringResource(R.string.setup_alarm_why))
    if (alarmVolumeOff) {
        Text(stringResource(R.string.start_problem_alarm_volume_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.start_problem_alarm_volume_text), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(
            onClick = onRaiseAlarmVolume,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("setup_alarm_volume"),
        ) {
            Text(stringResource(R.string.action_raise_volume))
        }
    }
    if (sounding) {
        Text(
            stringResource(R.string.setup_alarm_sounding),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("setup_alarm_sounding"),
        )
        // The button of the home screen during a real alarm, with the same words.
        Button(
            onClick = { stop(R.string.setup_alarm_acknowledged) },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .testTag("setup_alarm_acknowledge"),
        ) {
            Text(stringResource(R.string.action_acknowledge))
        }
        Text(stringResource(R.string.setup_alarm_how_to_stop, settings.alarmRepeatMinutes))
    } else {
        Button(
            onClick = {
                note = null
                DiagnosticLog.add(LOG_TAG, "test alarm started")
                player.start(
                    vibrate = settings.alarmVibration,
                    rampSeconds = settings.alarmRampSeconds,
                    alwaysMaximum = settings.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM,
                    soundUri = settings.alarmSoundUri,
                )
                // Without a sound the phone still vibrates (S5); the button to stop it is needed then too.
                sounding = true
                onStarted()
            },
            enabled = !monitoring,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("setup_alarm_start"),
        ) {
            Text(stringResource(R.string.action_start_test_alarm))
        }
        if (monitoring) {
            Text(stringResource(R.string.setup_alarm_not_while_monitoring), modifier = Modifier.testTag("setup_alarm_locked"))
        }
        note?.takeIf { !monitoring || it != R.string.setup_alarm_not_while_monitoring }?.let {
            Text(
                stringResource(it),
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("setup_alarm_note"),
            )
        }
        Text(stringResource(R.string.setup_alarm_settings_hint), style = MaterialTheme.typography.bodySmall)
    }
}

private const val DEVICE_REFRESH_MS = 500L
private const val TEST_ALARM_MS = 60_000L
private const val LARGE_FONT_SCALE = 1.3f
private const val LOG_TAG = "Alarm"
