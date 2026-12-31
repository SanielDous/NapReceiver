package io.github.sanieldous.napreceiver.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.alarm.TestAlarm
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
import io.github.sanieldous.napreceiver.core.view.PictureInPictureSupport
import io.github.sanieldous.napreceiver.core.view.WindowShape
import io.github.sanieldous.napreceiver.playback.MonitorMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * O8: the guided first start, one thing per page, in the order of the spec. Issue #114, setup B:
 * each page has a step indicator at the top, a large graphic in the style of the app icon, a
 * headline, one or two sentences, the state in words, "What happens without it?" to unfold, one
 * filled button and below it a quiet "Skip" or "Continue". The pages slide in from the side they
 * come from. Only the safety note (O13) has to be acknowledged; every other step can be skipped,
 * and what is still missing shows up in the checks before a start.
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
    pictureInPictureSupport: PictureInPictureSupport = PictureInPictureSupport.AVAILABLE,
) {
    val context = LocalContext.current
    // The way out of a step often leads through Android; coming back, the page is current again,
    // at once when the app is in front again, and twice a second for what changes meanwhile.
    var device by remember { mutableStateOf(deviceState()) }
    val currentDeviceState by rememberUpdatedState(deviceState)
    LaunchedEffect(Unit) {
        while (true) {
            delay(DEVICE_REFRESH_MS)
            device = currentDeviceState()
        }
    }
    var resumes by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                device = currentDeviceState()
                resumes++
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var tested by rememberSaveable(camera) { mutableStateOf(false) }
    var alarmTried by rememberSaveable { mutableStateOf(false) }
    // O12: a test alarm that sounds on the last page counts as tried, also one started in the
    // settings before the setup was shown again.
    LaunchedEffect(testAlarmSounding, step) {
        if (testAlarmSounding && step == SetupStep.TEST_ALARM) alarmTried = true
    }
    // O8: the indicator counts the same list of steps that the way on and back walks through.
    val total = FirstStart.steps(situation).size
    val number = FirstStart.number(step, situation)

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("setup"),
        topBar = {
            Column {
                ScreenTopBar(title = stringResource(R.string.settings_setup_title), onBack = onBack, backTag = "setup_back")
                StepIndicator(number = number, total = total)
                // O12: a test alarm started on the last page and left by "back" can be stopped on
                // every page, the way the settings do it.
                if (testAlarmSounding && step != SetupStep.TEST_ALARM) {
                    TestAlarmBar(onAcknowledge = onAcknowledgeTestAlarm, tag = "setup_test_alarm_bar")
                }
            }
        },
        // Edge to edge: the top bar keeps clear of the system bars itself, the pages through the
        // padding of the scaffold, also of a cutout at the side.
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        // Issue #114: shared axis X. The page that goes glides out to one side and fades, the next
        // comes from the other; back runs the other way. A swipe changes nothing: no step may be
        // passed by a swipe, and only the buttons and back lead on.
        val pages = updateTransition(step, label = "setup page")
        pages.AnimatedContent(
            transitionSpec = { pageChange(forward = targetState.ordinal > initialState.ordinal, moves = animationsOn(context)) },
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            // The same in a new process, so that what a page keeps (the unfolded "What happens
            // without it?") comes back.
            contentKey = { it.name },
        ) { page ->
            // The page that goes stays for its transition, as it was, and does nothing more: no
            // button of it reacts, and TalkBack no longer finds it.
            val leaving = page != pages.targetState
            // Not on the first page shown: there the screen as a whole is new.
            val announce = remember { pages.currentState != pages.targetState }
            // A page that comes reacts once it stands, so that the second tap of a double tap on
            // "Continue" does not reach it.
            val settled = pages.currentState == pages.targetState
            val wayReady by produceState(initialValue = !announce) {
                if (!value) {
                    val start = withFrameMillis { it }
                    while (withFrameMillis { it } - start < WAY_ON_GUARD_MS) Unit
                    value = true
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("setup_page"),
            ) {
                // Issue #161: on a tablet the page stands in a centred column.
                Box(modifier = Modifier.fillMaxSize().formColumn().then(if (leaving) Modifier.clearAndSetSemantics { } else Modifier)) {
                    SetupPage(
                        step = page,
                        situation = situation,
                        camera = camera,
                        settings = settings,
                        monitoring = monitoring,
                        device = device,
                        resumes = resumes,
                        leaving = leaving,
                        settled = settled,
                        wayReady = wayReady,
                        announce = announce,
                        tested = tested,
                        alarmTried = alarmTried,
                        onTest = onTest,
                        onPassed = { tested = true },
                        onFixStartProblem = onFixStartProblem,
                        onOpenCamera = onOpenCamera,
                        onNext = onNext,
                        testAlarmSounding = testAlarmSounding,
                        testAlarmEnded = testAlarmEnded,
                        onTestAlarm = {
                            alarmTried = true
                            onTestAlarm()
                        },
                        onAcknowledgeTestAlarm = onAcknowledgeTestAlarm,
                        pictureInPictureSupport = pictureInPictureSupport,
                    )
                }
            }
        }
    }
}

/** Issue #114: shared axis X, forward or back. Without animations in Android nothing moves. */
private fun pageChange(forward: Boolean, moves: Boolean): ContentTransform {
    if (!moves) return EnterTransition.None togetherWith ExitTransition.None
    val side = if (forward) 1 else -1
    return (
        fadeIn(tween(PAGE_MS - PAGE_FADE_OUT_MS, delayMillis = PAGE_FADE_OUT_MS)) +
            slideInHorizontally(tween(PAGE_MS)) { side * it / PAGE_SLIDE_PART }
        ) togetherWith (
        fadeOut(tween(PAGE_FADE_OUT_MS)) + slideOutHorizontally(tween(PAGE_MS)) { -side * it / PAGE_SLIDE_PART }
        )
}

/**
 * Issue #114: one segment per step, and "Step 3 of 7" above them; TalkBack reads it as that one
 * phrase. Three looks that differ in colour and in shape, in the dark and the light theme: the
 * current step lit, longer and thicker; those before it half lit; those to come a thin, dim line.
 */
@Composable
private fun StepIndicator(number: Int, total: Int) {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            // Issue #161: on a tablet in the column of the page below it.
            .formColumn()
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            .semantics(mergeDescendants = true) { }
            .testTag("setup_step_count"),
    ) {
        Text(
            stringResource(R.string.setup_step_count, number, total),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { },
        ) {
            val colors = MaterialTheme.colorScheme
            for (segment in 1..total) {
                val (weight, thickness, color) = when {
                    segment == number -> Triple(CURRENT_SEGMENT_WEIGHT, 6.dp, colors.primary)
                    segment < number -> Triple(1f, 4.dp, colors.primary.copy(alpha = DONE_SEGMENT_ALPHA).compositeOver(colors.surface))
                    else -> Triple(1f, 2.dp, colors.outlineVariant)
                }
                Box(
                    modifier = Modifier
                        .weight(weight)
                        .height(thickness)
                        .clip(RoundedCornerShape(3.dp))
                        .background(color),
                )
            }
        }
    }
}

/** The thing of each step and what shows that it is done. */
@Composable
private fun SetupPage(
    step: SetupStep,
    situation: SetupSituation,
    camera: Camera?,
    settings: AppSettings,
    monitoring: Boolean,
    device: DeviceState,
    resumes: Int,
    leaving: Boolean,
    settled: Boolean,
    wayReady: Boolean,
    announce: Boolean,
    tested: Boolean,
    alarmTried: Boolean,
    onTest: suspend (String) -> ConnectionTestResult,
    onPassed: () -> Unit,
    onFixStartProblem: (StartProblem) -> Unit,
    onOpenCamera: () -> Unit,
    onNext: () -> Unit,
    testAlarmSounding: Boolean,
    testAlarmEnded: MonitorMode.TestAlarmEnded?,
    onTestAlarm: () -> Unit,
    onAcknowledgeTestAlarm: () -> Unit,
    pictureInPictureSupport: PictureInPictureSupport,
) {
    // A page that goes does nothing more, also for a tap that reaches it while it glides out, and
    // a page that comes nothing yet while it glides in (issue #114).
    val here by rememberUpdatedState(!leaving && settled)
    fun act(block: () -> Unit): () -> Unit = { if (here) block() }
    // The way on stands where the way on of the page before stood: a tap on it counts only a
    // double tap's time after the page came, also without animations, where a page stands at once.
    // Only the way on: the thing of the step stands elsewhere, and "Acknowledge alarm" waits only
    // after a start on its own page (below).
    val wayOnReady by rememberUpdatedState(wayReady)
    fun wayOn(block: () -> Unit): () -> Unit = { if (here && wayOnReady) block() }

    var expanded by rememberSaveable { mutableStateOf(false) }
    // N5a and notifications: once Android has answered "Allow" and the permission is still missing,
    // the page says so with a warning symbol and unfolds what happens without it. Refusing is
    // allowed: no red, nothing moves.
    var asked by rememberSaveable { mutableStateOf(false) }
    var answered by rememberSaveable { mutableStateOf(false) }
    // Counted from this page's composition: built anew (a turned phone, a new process) while Android
    // still asks, the answer is the first return to the front after it, not one before.
    var askedAt by remember { mutableIntStateOf(resumes) }
    LaunchedEffect(resumes, asked) {
        if (asked && !answered && resumes > askedAt) answered = true
    }
    fun ask(problem: StartProblem): () -> Unit = act {
        askedAt = resumes
        asked = true
        answered = false
        onFixStartProblem(problem)
    }

    val sounding = testAlarmSounding && step == SetupStep.TEST_ALARM
    val missing = notificationGaps(device)
    // Whether the thing of the step is done; until then the way on says "Skip".
    val done = when (step) {
        SetupStep.SAFETY_NOTE -> true
        SetupStep.LOCAL_NETWORK -> device.localNetworkAllowed
        SetupStep.CAMERA -> camera != null
        SetupStep.CONNECTION_TEST -> tested
        SetupStep.NOTIFICATIONS -> device.notificationsAllowed && missing.isEmpty()
        SetupStep.BATTERY -> !device.batteryOptimized
        SetupStep.TEST_ALARM -> alarmTried
    }
    val allowed = when (step) {
        SetupStep.LOCAL_NETWORK -> device.localNetworkAllowed
        SetupStep.NOTIFICATIONS -> device.notificationsAllowed
        else -> true
    }
    val refused = asked && answered && !allowed
    LaunchedEffect(refused) { if (refused) expanded = true }
    // Issue #114: a short confirming vibration when a step becomes done on its page.
    val haptics = LocalHapticFeedback.current
    var wasDone by remember { mutableStateOf(done) }
    LaunchedEffect(done) {
        if (done && !wasDone && here && step in CONFIRMS) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        wasDone = done
    }
    val last = FirstStart.next(step, situation) == null

    // F3 for the camera just set up, with the result view of the camera screen.
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    var results by remember(camera) { mutableStateOf(emptyList<Pair<Int, ConnectionTestResult>>()) }
    fun runTest() {
        val target = camera ?: return
        testing = true
        results = emptyList()
        scope.launch {
            try {
                val found = mutableListOf(R.string.camera_test_main to connectionTest(onTest, target.mainStreamUrl))
                val background = target.backgroundStreamUrl
                if (background.isNotEmpty() && background != target.mainStreamUrl) {
                    // One after the other: many cameras allow few connections.
                    found += R.string.camera_test_background to connectionTest(onTest, background)
                }
                results = found
            } finally {
                testing = false
            }
        }
    }

    // Issue #114: "Acknowledge alarm" comes where "Start test alarm" stood. Started by a tap here,
    // the test alarm is acknowledged only a double tap's time after that tap, so that a double tap
    // on the start does not end it at once. The gate closes in the tap itself. Only this test alarm
    // on this page: never a real alarm, never the bars.
    var acknowledgeOpen by remember { mutableStateOf(true) }
    LaunchedEffect(acknowledgeOpen) {
        if (!acknowledgeOpen) {
            val start = withFrameMillis { it }
            while (withFrameMillis { it } - start < WAY_ON_GUARD_MS) Unit
            acknowledgeOpen = true
        }
    }

    // O12: only an end of the test alarm after this page came is said here.
    val endsBefore = remember { testAlarmEnded?.number ?: 0 }

    val busy = when (step) {
        SetupStep.LOCAL_NETWORK, SetupStep.CAMERA -> !done
        SetupStep.CONNECTION_TEST -> testing
        SetupStep.TEST_ALARM -> sounding
        else -> false
    }
    val title = when {
        sounding -> R.string.setup_alarm_title_sounding
        else -> titleOf(step)
    }
    PageFrame(
        step = step,
        // The check on the picture once the test alarm was acknowledged or has ended, not while it sounds.
        done = done && !sounding,
        busy = busy,
        title = stringResource(title),
        announce = announce && !leaving,
        without = withoutOf(step),
        expanded = expanded,
        onToggle = act { expanded = !expanded },
        body = {
            when (step) {
                SetupStep.SAFETY_NOTE -> SafetyNoteText(compact = true, vpnOverMobileData = settings.vpnOverMobileData)

                SetupStep.LOCAL_NETWORK -> {
                    Why(R.string.setup_network_why)
                    PermissionState(allowed = allowed, refused = refused)
                    if (!allowed) Small(R.string.setup_network_if_refused)
                }

                SetupStep.CAMERA -> {
                    Why(R.string.setup_camera_why)
                    StateLine(
                        if (camera == null) stringResource(R.string.setup_camera_none) else stringResource(R.string.setup_camera_stored, camera.settings.name),
                        if (camera == null) StateKind.OPEN else StateKind.DONE,
                        tag = "setup_camera_state",
                    )
                }

                SetupStep.CONNECTION_TEST -> {
                    Why(R.string.setup_test_why)
                    if (camera == null) {
                        // The step stays in its place, so that the count of the steps does not jump (issue #93).
                        StateLine(stringResource(R.string.setup_test_no_camera), StateKind.OPEN, tag = "setup_test_no_camera")
                    } else {
                        StateLine(
                            stringResource(R.string.setup_camera_stored, camera.settings.name),
                            if (tested) StateKind.DONE else StateKind.OPEN,
                            tag = "setup_test_camera",
                        )
                        if (monitoring) {
                            Text(
                                stringResource(R.string.setup_test_not_while_monitoring),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.testTag("setup_test_locked"),
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                results.forEach { (label, result) -> TestResult(label, result, act { onFixStartProblem(StartProblem.LOCAL_NETWORK_DENIED) }) }
                            }
                            val passed = results.isNotEmpty() &&
                                results.all { (_, result) -> result is ConnectionTestResult.Reachable && result.hasAudio }
                            LaunchedEffect(passed) { if (passed) onPassed() }
                            if (results.isNotEmpty() && !passed) Small(R.string.setup_test_failed)
                        }
                    }
                }

                SetupStep.NOTIFICATIONS -> {
                    Why(R.string.setup_notifications_why)
                    PermissionState(allowed = allowed, refused = refused)
                    if (!allowed) Small(R.string.setup_notifications_if_refused)
                    // Issue #93, G3, F24a: what is missing once notifications are allowed, one row
                    // each. The first is the filled button below; the others open from their row.
                    missing.forEachIndexed { index, gap ->
                        GapRow(gap, withButton = !allowed || index > 0, onOpen = act { onFixStartProblem(gap.problem) })
                    }
                }

                SetupStep.BATTERY -> {
                    Why(R.string.setup_battery_why)
                    StateLine(
                        stringResource(if (device.batteryOptimized) R.string.setup_battery_on else R.string.setup_battery_off),
                        if (device.batteryOptimized) StateKind.OPEN else StateKind.DONE,
                    )
                    if (device.batteryOptimized) Small(R.string.setup_battery_how)
                }

                SetupStep.TEST_ALARM -> {
                    if (sounding) {
                        Text(
                            stringResource(R.string.setup_alarm_sounding),
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("setup_alarm_sounding"),
                        )
                        // F23: the same sentence as on the alarm screen while the tone does not play.
                        AlarmToneMissingNote(
                            tag = "setup_alarm_tone_missing",
                            color = NapTheme.extended.warning,
                            textAlign = TextAlign.Center,
                        )
                        Small(stringResource(R.string.setup_alarm_how_to_stop, settings.alarmRepeatMinutes))
                    } else {
                        Why(R.string.setup_alarm_why)
                        // O12: how the test alarm ended, where the eye is, as its state.
                        testAlarmEnded?.takeIf { it.number > endsBefore }?.let { end ->
                            StateLine(
                                stringResource(endText(end.how)),
                                if (end.how in ENDED_WELL) StateKind.DONE else StateKind.OPEN,
                                tag = "setup_alarm_note",
                            )
                            // F23: a test whose tone did not play when it ended says so, with a
                            // warning symbol (never red, issue #114).
                            toneEndText(end.tone)?.let { text ->
                                StateLine(stringResource(text), StateKind.REFUSED, tag = "setup_alarm_tone_note")
                            }
                        }
                        Small(R.string.setup_alarm_detail)
                    }
                    AlarmVolumeWarning(
                        // The same rule as the check before a start, with the settings of the user.
                        // A mode that silences alarms stands in place of the volume (issue #261).
                        problem = StartChecks.alarmProblem(device, settings),
                        settings = settings,
                        onRaise = { problem -> act { onFixStartProblem(problem) }() },
                    )
                    if (monitoring) {
                        Text(
                            stringResource(R.string.setup_alarm_not_while_monitoring),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("setup_alarm_locked"),
                        )
                    }
                    if (!sounding) Small(R.string.setup_alarm_settings_hint)
                    // Issue #93: the last thing to know before the first night.
                    Text(
                        stringResource(R.string.setup_media_card),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("setup_media_card"),
                    )
                    // F8a, issue #267: the window is on by default; nobody should first meet the
                    // picture of the child above other apps, or in a shared screen, unwarned.
                    if (settings.pictureInPicture && pictureInPictureSupport == PictureInPictureSupport.AVAILABLE) {
                        Text(
                            stringResource(R.string.setup_picture_in_picture),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("setup_picture_in_picture"),
                        )
                    }
                }
            }
        },
        actions = {
            // Issue #93: one filled button per page, and it does the thing of the step. Until the
            // step is done that button stands above a quiet "Skip" that a tired thumb does not
            // take for "Continue"; once done, "Continue" is filled and the thing of the step, where
            // it can be done again, steps back to an outlined button.
            when (step) {
                SetupStep.SAFETY_NOTE -> Unit
                SetupStep.LOCAL_NETWORK -> if (!allowed) {
                    MainButton(R.string.action_allow, "setup_allow", R.drawable.ic_shield, filled = true, onClick = ask(StartProblem.LOCAL_NETWORK_DENIED))
                }

                SetupStep.CAMERA -> MainButton(
                    if (camera == null) R.string.action_setup_camera else R.string.action_change_camera,
                    "setup_open_camera",
                    R.drawable.ic_videocam,
                    filled = camera == null,
                    onClick = act(onOpenCamera),
                )

                SetupStep.CONNECTION_TEST -> if (camera == null) {
                    MainButton(R.string.action_setup_camera, "setup_open_camera", R.drawable.ic_videocam, filled = true, onClick = act(onOpenCamera))
                } else {
                    // F15: never a second connection beside monitoring.
                    MainButton(
                        if (testing) R.string.camera_test_running else R.string.action_test_connection,
                        "setup_test",
                        R.drawable.ic_play,
                        filled = !tested,
                        enabled = !testing && !monitoring,
                        onClick = act(::runTest),
                    )
                }

                SetupStep.NOTIFICATIONS -> when {
                    !allowed -> MainButton(R.string.action_allow, "setup_allow", R.drawable.ic_alarm_bell, filled = true, onClick = ask(StartProblem.NOTIFICATIONS_DENIED))
                    missing.isNotEmpty() -> {
                        val gap = missing.first()
                        MainButton(R.string.action_open_setting, gap.buttonTag, R.drawable.ic_open_in_new, filled = true, onClick = act { onFixStartProblem(gap.problem) })
                    }
                }

                // G4: the list of Android. Whatever the answer there, the next step follows.
                SetupStep.BATTERY -> if (device.batteryOptimized) {
                    MainButton(
                        R.string.action_open_setting,
                        "setup_battery_open",
                        R.drawable.ic_open_in_new,
                        filled = true,
                        onClick = act { onFixStartProblem(StartProblem.BATTERY_OPTIMIZED) },
                    )
                }

                // "Acknowledge alarm" is pinned by the frame.
                SetupStep.TEST_ALARM -> if (!sounding) {
                    // O12: it cannot start while monitoring runs. Once it was tried, "Done" is filled.
                    MainButton(
                        R.string.action_start_test_alarm,
                        "setup_alarm_start",
                        R.drawable.ic_alarm,
                        filled = !alarmTried,
                        enabled = !monitoring,
                        onClick = act {
                            acknowledgeOpen = false
                            onTestAlarm()
                        },
                    )
                }
            }
            WayOn(step = step, done = done, sounding = sounding, last = last, onNext = wayOn(onNext))
        },
        pinned = if (sounding) acknowledgeTestAlarm(ready = { acknowledgeOpen }, onAcknowledge = onAcknowledgeTestAlarm) else null,
    )
}

/**
 * Issue #114: the one thing to tap while the test alarm sounds, the filled button of its page. It
 * takes a tap at once, except a double tap's time after "Start test alarm" on this page, while
 * [ready] is false; such a tap does nothing, not even vibrate, and the button looks as always.
 */
private fun acknowledgeTestAlarm(ready: () -> Boolean, onAcknowledge: () -> Unit): @Composable () -> Unit = {
    AcknowledgeTestAlarmButton(
        tag = "setup_alarm_acknowledge",
        ready = ready,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { filledButton = true },
        onAcknowledge = onAcknowledge,
    )
}

/**
 * Issue #114: the frame of every page. The text scrolls, the buttons stay at the bottom, and while
 * there is more text below, a line above them and a fade say so. The graphic takes what the text
 * and the buttons leave, at most about a third of a phone in portrait; with a large font it is
 * small, and in a low window (landscape, split screen, a large font on a small phone) it goes, so
 * that the state and above all the buttons stay in reach. On the safety note it is smaller still or
 * goes where it would push one of the statements out of view. In a wide and low window the buttons
 * stand beside the text. Where they need more than half of a page (a large font in a low window),
 * they follow at the end of the text instead; only [pinned], "Acknowledge alarm" while the test
 * alarm sounds, stays at the bottom in every window, outside what scrolls, so that the first tap
 * counts also while the text still glides.
 */
@Composable
private fun PageFrame(
    step: SetupStep,
    done: Boolean,
    busy: Boolean,
    title: String,
    announce: Boolean,
    without: List<Int>,
    expanded: Boolean,
    onToggle: () -> Unit,
    body: @Composable ColumnScope.() -> Unit,
    actions: @Composable ColumnScope.() -> Unit,
    pinned: (@Composable () -> Unit)? = null,
) {
    val headline = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Issue #114: after a page change TalkBack goes on at the headline of the new page, and the
    // keyboard of the page before goes.
    LaunchedEffect(Unit) {
        if (announce) {
            keyboard?.hide()
            runCatching { headline.requestFocus() }
        }
    }
    val scroll = rememberScrollState()
    val fontScale = LocalDensity.current.fontScale
    // Issue #161: on a tablet the page is a column of its own (formColumn), and its buttons stand
    // below the text, never beside it in that narrow column.
    val large = WindowShape.isLarge(LocalConfiguration.current.smallestScreenWidthDp)
    val text: @Composable (Dp?, Dp, FocusRequester?, Modifier, @Composable ColumnScope.() -> Unit) -> Unit = { graphic, above, focus, modifier, after ->
        PageText(step, done, busy, title, graphic, focus, without, expanded, onToggle, body, modifier, after, above)
    }
    SubcomposeLayout(modifier = Modifier.fillMaxSize()) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val besideWidth = BESIDE_ACTIONS_WIDTH.roundToPx()
        val beside = !large && width >= BESIDE_MIN_WIDTH.roundToPx() && width > height
        val line = MORE_BELOW_LINE.roundToPx()
        // The buttons at their real size, measured only.
        val buttonsHeight = subcompose(FrameSlot.BUTTONS) {
            Box(Modifier.clearAndSetSemantics { }) { PageButtons(pinned, actions, Modifier) }
        }.first().measure(Constraints(maxWidth = if (beside) besideWidth else width)).height
        val folded = buttonsHeight > if (beside) height else (height * MAX_BUTTONS_SHARE).toInt()
        val side = beside && !folded
        val textWidth = if (side) width - besideWidth else width
        var above = 0.dp
        var safetyTight = false
        val graphic = if (step == SetupStep.SAFETY_NOTE) {
            // O13: every statement in view, nothing scrolls. The picture gets what they leave, also
            // a small one on a small phone; what is left beyond it lies evenly above and below.
            // The line above the buttons and a pixel are kept free, so that the page does not
            // scroll by a hair and lay the fade over the last statement.
            fun measured(slot: FrameSlot, tight: Boolean) = subcompose(slot) {
                CompositionLocalProvider(LocalSafetyTight provides tight) {
                    Box(Modifier.clearAndSetSemantics { }) { text(null, 0.dp, null, Modifier) {} }
                }
            }.first().measure(Constraints(maxWidth = textWidth)).height
            val room = height - (if (side || folded) 0 else buttonsHeight + line) - 1
            // On a small phone the statements move closer and get a smaller size before any of them
            // would have to be scrolled to.
            var textHeight = measured(FrameSlot.SAFETY_TEXT, tight = false)
            if (textHeight > room) {
                safetyTight = true
                textHeight = measured(FrameSlot.SAFETY_TEXT_TIGHT, tight = true)
            }
            val free = (room - textHeight).coerceAtLeast(0)
            val gap = SAFETY_GRAPHIC_GAP.roundToPx()
            val most = (if (fontScale >= LARGE_FONT) GRAPHIC_LARGE_FONT_MAX else GRAPHIC_MAX).roundToPx()
            val edge = minOf(free - gap, (textWidth * GRAPHIC_WIDTH_SHARE).toInt(), most)
            val shown = edge >= SAFETY_GRAPHIC_MIN.roundToPx()
            above = ((free - if (shown) edge + gap else 0) / 2).coerceAtLeast(0).toDp()
            if (shown) edge.toDp() else null
        } else {
            graphicSize(textWidth.toDp(), height.toDp(), fontScale)
        }
        // One place for each part whatever the layout, so that a change of it keeps the text with
        // its focus and its graphic: only where the parts stand changes.
        val parts = subcompose(FrameSlot.PAGE) {
            CompositionLocalProvider(LocalSafetyTight provides safetyTight) {
                text(graphic, above, headline, Modifier.moreBelow(scroll, MaterialTheme.colorScheme.background).verticalScroll(scroll)) {
                    if (folded) PageButtons(null, actions, Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
            MoreBelowLine(scroll, MaterialTheme.colorScheme.outlineVariant)
            PageButtons(pinned, if (folded) NO_ACTIONS else actions, Modifier)
        }
        val bottomShown = !folded || pinned != null
        when {
            side -> {
                val buttons = parts[2].measure(Constraints.fixed(besideWidth, height))
                val text = parts[0].measure(Constraints.fixed(width - besideWidth, height))
                layout(width, height) {
                    text.place(0, 0)
                    buttons.place(width - besideWidth, 0)
                }
            }

            else -> {
                val buttons = if (bottomShown) parts[2].measure(Constraints(minWidth = width, maxWidth = width, maxHeight = height)) else null
                val divider = if (bottomShown) parts[1].measure(Constraints.fixed(width, line)) else null
                val below = (buttons?.height ?: 0) + (divider?.height ?: 0)
                val text = parts[0].measure(Constraints.fixed(width, (height - below).coerceAtLeast(0)))
                layout(width, height) {
                    text.place(0, 0)
                    divider?.place(0, text.height)
                    buttons?.place(0, text.height + (divider?.height ?: 0))
                }
            }
        }
    }
}

/** Nothing at the bottom but [PageFrame]'s pinned button, once the others follow the text. */
private val NO_ACTIONS: @Composable ColumnScope.() -> Unit = {}

private enum class FrameSlot { BUTTONS, SAFETY_TEXT, SAFETY_TEXT_TIGHT, PAGE }

/** O13: the safety note does not fit a small phone in its usual size; it moves closer and smaller. */
private val LocalSafetyTight = staticCompositionLocalOf { false }

/** The graphic, the headline, the text of the step, "What happens without it?", and [after] that. */
@Composable
private fun PageText(
    step: SetupStep,
    done: Boolean,
    busy: Boolean,
    title: String,
    graphic: Dp?,
    focus: FocusRequester?,
    without: List<Int>,
    expanded: Boolean,
    onToggle: () -> Unit,
    body: @Composable ColumnScope.() -> Unit,
    modifier: Modifier,
    after: @Composable ColumnScope.() -> Unit,
    above: Dp = 0.dp,
) {
    // O13: the safety note has no room of its own at the bottom (the buttons bring theirs) and a
    // smaller gap under its graphic; [above] centres it in what the page leaves free.
    val safety = step == SetupStep.SAFETY_NOTE
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp + above, bottom = if (safety) 0.dp else 16.dp),
    ) {
        if (graphic != null) {
            StepGraphic(step = step, done = done, busy = busy, size = graphic, modifier = Modifier.padding(bottom = if (safety) 0.dp else 8.dp))
        }
        // A long German word that fits no line (a large font) is divided by a hyphen, in the
        // language of the app; otherwise the lines break between words only.
        val locale = LocalConfiguration.current.locales[0].toLanguageTag()
        val base = MaterialTheme.typography.headlineSmall.copy(lineBreak = LineBreak.Heading, localeList = LocaleList(Locale(locale)))
        val measurer = rememberTextMeasurer()
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val word = remember(title, base, measurer) {
                title.split(WORD_GAP).maxOfOrNull { measurer.measure(it, base).size.width } ?: 0
            }
            Text(
                title,
                style = base.copy(hyphens = if (word > constraints.maxWidth) Hyphens.Auto else Hyphens.None),
                textAlign = TextAlign.Center,
                // A heading TalkBack moves to after a page change; it is read then, so no live region.
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { heading() }
                    .then(if (focus != null) Modifier.focusRequester(focus).focusable() else Modifier)
                    .testTag("setup_title"),
            )
        }
        body()
        if (without.isNotEmpty()) Without(without, expanded, onToggle)
        after()
    }
}

/** The buttons of a page, [pinned] first, from the bottom up. */
@Composable
private fun PageButtons(pinned: (@Composable () -> Unit)?, actions: @Composable ColumnScope.() -> Unit, modifier: Modifier) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
        modifier = modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        pinned?.invoke()
        actions()
    }
}

/** A fade at the bottom of what scrolls while more follows below; read while drawing. */
private fun Modifier.moreBelow(scroll: ScrollState, background: Color): Modifier = drawWithContent {
    drawContent()
    if (scroll.canScrollForward) {
        val height = MORE_BELOW_FADE.toPx().coerceAtMost(size.height / 3f)
        drawRect(
            brush = Brush.verticalGradient(listOf(Color.Transparent, background), startY = size.height - height, endY = size.height),
            topLeft = Offset(0f, size.height - height),
            size = Size(size.width, height),
        )
    }
}

/** The line above the buttons while more text follows; always there, so that nothing moves when it shows. */
@Composable
private fun MoreBelowLine(scroll: ScrollState, color: Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(MORE_BELOW_LINE)
            .drawBehind { if (scroll.canScrollForward) drawRect(color) },
    )
}

/**
 * Issue #114: the size of the graphic on a page of [width] by [height], or null where it goes. It
 * gets what is left once the text and the buttons have their room, which grows with the font.
 */
private fun graphicSize(width: Dp, height: Dp, fontScale: Float): Dp? {
    val left = (height - GRAPHIC_RESERVE * maxOf(1f, fontScale)) * GRAPHIC_SHARE
    val side = minOf(left, width * GRAPHIC_WIDTH_SHARE, if (fontScale >= LARGE_FONT) GRAPHIC_LARGE_FONT_MAX else GRAPHIC_MAX)
    return side.takeIf { it >= GRAPHIC_MIN }
}

/** The way on: "Understood" on the safety note, otherwise "Skip" until the step is done, then "Continue" or "Done". */
@Composable
private fun WayOn(step: SetupStep, done: Boolean, sounding: Boolean, last: Boolean, onNext: () -> Unit) {
    val wide = Modifier
        .fillMaxWidth()
        .heightIn(min = 56.dp)
    val next = if (last) R.string.action_done else R.string.action_continue
    when {
        // O13: the one step that cannot be skipped.
        step == SetupStep.SAFETY_NOTE -> Button(
            onClick = onNext,
            modifier = wide
                .semantics { filledButton = true }
                .testTag("setup_acknowledge"),
        ) {
            Text(stringResource(R.string.action_understood))
        }

        !done -> TextButton(
            onClick = onNext,
            modifier = wide
                .semantics { filledButton = false }
                .testTag("setup_skip"),
        ) {
            Text(stringResource(R.string.action_skip))
        }

        // The test alarm sounds: "Acknowledge alarm" above is the one filled button.
        sounding -> OutlinedButton(
            onClick = onNext,
            modifier = wide
                .semantics { filledButton = false }
                .testTag("setup_next"),
        ) {
            Text(stringResource(next))
        }

        else -> Button(
            onClick = onNext,
            modifier = wide
                .semantics { filledButton = true }
                .testTag("setup_next"),
        ) {
            Text(stringResource(next))
        }
    }
}

/**
 * The thing a step is for. Filled while it is still to do, so that it is the one filled button on
 * the page; once it is done the filled button is the way on, and this one steps back.
 */
@Composable
private fun MainButton(text: Int, tag: String, icon: Int, filled: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    val modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 56.dp)
        .semantics { filledButton = filled }
        .testTag(tag)
    if (filled) {
        Button(onClick = onClick, enabled = enabled, modifier = modifier) { ButtonContent(text, icon) }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier) { ButtonContent(text, icon) }
    }
}

@Composable
private fun ButtonContent(text: Int, icon: Int) {
    Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(stringResource(text), textAlign = TextAlign.Center)
}

/**
 * Issue #114: "What happens without it?", folded at first, unfolded where a permission was refused.
 * TalkBack hears whether it is open.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Without(texts: List<Int>, expanded: Boolean, onToggle: () -> Unit) {
    val state = stringResource(if (expanded) R.string.settings_expanded else R.string.settings_collapsed)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        TextButton(
            onClick = onToggle,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { stateDescription = state }
                .testTag("setup_without"),
        ) {
            Text(stringResource(R.string.setup_without), textAlign = TextAlign.Center)
            Spacer(Modifier.width(4.dp))
            Icon(
                painterResource(R.drawable.ic_expand_more),
                contentDescription = null,
                modifier = Modifier.rotate(if (expanded) 180f else 0f),
            )
        }
        // Unfolded, also by a refusal, it comes into view in full once it stands, also on a small
        // phone; not when it was open already as the page came.
        val shown = remember { MutableTransitionState(expanded) }
        shown.targetState = expanded
        val view = remember { BringIntoViewRequester() }
        var size by remember { mutableStateOf(IntSize.Zero) }
        val density = LocalDensity.current
        LaunchedEffect(shown) {
            snapshotFlow { shown.isIdle && shown.currentState }
                .distinctUntilChanged()
                .drop(1)
                .collect { open ->
                    // With room below it, so that its last line does not stay under the fade.
                    val below = with(density) { (MORE_BELOW_FADE + 16.dp).toPx() }
                    if (open) view.bringIntoView(Rect(0f, 0f, size.width.toFloat(), size.height + below))
                }
        }
        AnimatedVisibility(visibleState = shown) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .bringIntoViewRequester(view)
                    .onSizeChanged { size = it }
                    .testTag("setup_without_text"),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(16.dp)) {
                    texts.forEach { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
    }
}

/**
 * O13: the same words at the first start and in the settings, one line with a symbol each. The
 * setup gives them a [compact] size, so that all of them stand in view on a usual phone (issue #114).
 * N4a: with the way through a VPN app over mobile data allowed ([vpnOverMobileData]), the note
 * does not say that the app never uses mobile data.
 */
@Composable
fun SafetyNoteText(compact: Boolean = false, vpnOverMobileData: Boolean = false) {
    val tight = compact && LocalSafetyTight.current
    val style = when {
        tight -> MaterialTheme.typography.bodySmall
        compact -> MaterialTheme.typography.bodyMedium
        else -> MaterialTheme.typography.bodyLarge
    }
    Column(
        verticalArrangement = Arrangement.spacedBy(
            when {
                tight -> 8.dp
                compact -> 12.dp
                else -> 16.dp
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("safety_note"),
    ) {
        SafetyLine(R.drawable.ic_info, style) {
            Text(
                style = style,
                text = buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(stringResource(R.string.setup_safety_medical)) }
                    append(" ")
                    append(stringResource(R.string.setup_safety_supervision))
                },
            )
        }
        SafetyLine(R.drawable.ic_alarm_bell, style) { Text(stringResource(R.string.setup_safety_alarm_meaning), style = style) }
        // Issue #389: above the long statement about the network, so that this one stands in view
        // where a small phone with a larger font has no room for all four.
        SafetyLine(R.drawable.ic_power, style) {
            Text(stringResource(R.string.setup_safety_no_alarm), style = style, modifier = Modifier.testTag("safety_note_no_alarm"))
        }
        SafetyLine(R.drawable.ic_wifi, style) {
            Text(
                stringResource(if (vpnOverMobileData) R.string.setup_safety_unencrypted_vpn else R.string.setup_safety_unencrypted),
                style = style,
                modifier = Modifier.testTag("safety_note_network"),
            )
        }
    }
}

@Composable
private fun SafetyLine(icon: Int, style: TextStyle, text: @Composable () -> Unit) {
    // As large as the text, also at a large font.
    val size = with(LocalDensity.current) { (style.fontSize * SAFETY_ICON_SHARE).toDp() }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(size),
        )
        Box(modifier = Modifier.weight(1f)) { text() }
    }
}

/** One or two sentences why the step is there. */
@Composable
private fun Why(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
}

@Composable
private fun Small(text: Int) = Small(stringResource(text))

@Composable
private fun Small(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/** Issue #114: open, done, or refused, which is said with a warning symbol and never in red. */
private enum class StateKind { OPEN, DONE, REFUSED }

@Composable
private fun PermissionState(allowed: Boolean, refused: Boolean) {
    StateLine(
        stringResource(if (allowed) R.string.setup_allowed else R.string.setup_not_allowed),
        when {
            allowed -> StateKind.DONE
            refused -> StateKind.REFUSED
            else -> StateKind.OPEN
        },
    )
}

/** The state of a step in words, never by colour or symbol alone, and announced when it changes. */
@Composable
private fun StateLine(text: String, kind: StateKind, tag: String = "setup_state") {
    val (icon, tint) = when (kind) {
        StateKind.OPEN -> R.drawable.ic_info to MaterialTheme.colorScheme.onSurfaceVariant
        StateKind.DONE -> R.drawable.ic_check_circle to MaterialTheme.colorScheme.primary
        StateKind.REFUSED -> R.drawable.ic_warning to NapTheme.extended.warning
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(
            text,
            // Long words ("Batterijoptimalisatie") break at a syllable with a large font, by the
            // rules of the language shown (screens check, Dutch at font 2.0 on a 320 dp phone).
            style = MaterialTheme.typography.titleMedium.copy(
                hyphens = Hyphens.Auto,
                localeList = LocaleList(LocalConfiguration.current.locales.toLanguageTags()),
            ),
            modifier = Modifier
                .weight(1f, fill = false)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(tag),
        )
    }
}

/** Issue #93, G3, F24a: a part of the notifications that is still missing once they are allowed. */
private enum class NotificationGap(val problem: StartProblem, val tag: String, val buttonTag: String) {
    FULL_SCREEN(StartProblem.FULL_SCREEN_DENIED, "setup_full_screen", "setup_full_screen_open"),
    ALARM_CHANNEL(StartProblem.ALARM_CHANNEL_BLOCKED, "setup_alarm_channel", "setup_alarm_channel_open"),
    NOTICE_CHANNELS(StartProblem.NOTICE_CHANNELS_BLOCKED, "setup_notice_channels", "setup_notice_channels_open"),
}

/** What is missing, the alarm screen first. */
private fun notificationGaps(device: DeviceState): List<NotificationGap> = buildList {
    if (StartChecks.fullScreenMissing(device)) add(NotificationGap.FULL_SCREEN)
    if (StartChecks.alarmChannelOff(device)) add(NotificationGap.ALARM_CHANNEL)
    if (device.notificationsAllowed && device.noticeChannelsBlocked) add(NotificationGap.NOTICE_CHANNELS)
}

/** One row per missing part, with the words of the check before a start. */
@Composable
private fun GapRow(gap: NotificationGap, withButton: Boolean, onOpen: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(16.dp)) {
            Text(
                stringResource(startProblemTitle(gap.problem)),
                style = MaterialTheme.typography.titleSmall,
                color = NapTheme.extended.warning,
                modifier = Modifier.testTag(gap.tag),
            )
            Text(stringResource(startProblemText(gap.problem, alarmAlwaysMaximum = false)), style = MaterialTheme.typography.bodyMedium)
            if (withButton) {
                OutlinedButton(
                    onClick = onOpen,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { filledButton = false }
                        .testTag(gap.buttonTag),
                ) {
                    ButtonContent(R.string.action_open_setting, R.drawable.ic_open_in_new)
                }
            }
        }
    }
}

/** F27 in the step of the test alarm: the same words as the check before a start. */
@Composable
private fun AlarmVolumeWarning(problem: StartProblem?, settings: AppSettings, onRaise: (StartProblem) -> Unit) {
    if (problem == null) return
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(16.dp)) {
            Text(
                stringResource(startProblemTitle(problem)),
                style = MaterialTheme.typography.titleSmall,
                color = NapTheme.extended.warning,
                modifier = Modifier.testTag("setup_alarm_volume_title"),
            )
            Text(
                stringResource(startProblemText(problem, settings.alarmVolume == AlarmVolume.ALWAYS_MAXIMUM)),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("setup_alarm_volume_text"),
            )
            if (problem in RAISES_ALARM_VOLUME) {
                OutlinedButton(
                    onClick = { onRaise(problem) },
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
            } else if (problem == StartProblem.ALARMS_SILENCED_BY_DND) {
                // Issue #261: a test alarm under such a mode is silent; its way out is the mode.
                OutlinedButton(
                    onClick = { onRaise(problem) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("setup_open_dnd"),
                ) {
                    Text(stringResource(R.string.action_open_setting))
                }
            }
        }
    }
}

private fun titleOf(step: SetupStep): Int = when (step) {
    SetupStep.SAFETY_NOTE -> R.string.setup_safety_title
    SetupStep.LOCAL_NETWORK -> R.string.setup_network_title
    SetupStep.CAMERA -> R.string.setup_camera_title
    SetupStep.CONNECTION_TEST -> R.string.setup_test_title
    SetupStep.NOTIFICATIONS -> R.string.setup_notifications_title
    SetupStep.BATTERY -> R.string.setup_battery_title
    SetupStep.TEST_ALARM -> R.string.setup_alarm_title
}

/** What "What happens without it?" unfolds; the safety note has nothing to unfold. */
private fun withoutOf(step: SetupStep): List<Int> = when (step) {
    SetupStep.SAFETY_NOTE -> emptyList()
    SetupStep.LOCAL_NETWORK -> listOf(R.string.setup_network_without, R.string.setup_network_detail)
    SetupStep.CAMERA -> listOf(R.string.setup_camera_without)
    SetupStep.CONNECTION_TEST -> listOf(R.string.setup_test_without)
    SetupStep.NOTIFICATIONS -> listOf(R.string.setup_notifications_without)
    SetupStep.BATTERY -> listOf(R.string.setup_battery_without)
    SetupStep.TEST_ALARM -> listOf(R.string.setup_alarm_without)
}

/** The steps whose becoming done is felt: a permission given, a test passed, a camera found. */
private val CONFIRMS = setOf(SetupStep.LOCAL_NETWORK, SetupStep.CAMERA, SetupStep.CONNECTION_TEST, SetupStep.NOTIFICATIONS, SetupStep.BATTERY)

private const val DEVICE_REFRESH_MS = 500L

/** Where the headline may break between words. */
private val WORD_GAP = Regex("\\s+")

/** Issue #114: a double tap's time, in which the way on of a page that came takes no tap. */
private const val WAY_ON_GUARD_MS = 400L

/** Issue #114: the share of a page the buttons may take at the bottom before they follow the text. */
private const val MAX_BUTTONS_SHARE = 0.5f

/** Issue #114: the fade that says more text follows. */
private val MORE_BELOW_FADE = 32.dp
private val MORE_BELOW_LINE = 1.dp

/** O13: the smallest graphic on the safety note, smaller than on the other pages rather than none, and the gap under it. */
private val SAFETY_GRAPHIC_MIN = 48.dp
private val SAFETY_GRAPHIC_GAP = 12.dp

/** Issue #114, the step indicator: the current segment is longer; those done are half lit. */
private const val CURRENT_SEGMENT_WEIGHT = 1.6f
private const val DONE_SEGMENT_ALPHA = 0.55f

/** O13: the symbols of the safety note, a little larger than the letters of its text. */
private const val SAFETY_ICON_SHARE = 1.25f

/** O12: the ends of the test alarm that leave it heard, said with a check. */
private val ENDED_WELL = setOf(TestAlarm.End.ACKNOWLEDGED, TestAlarm.End.STOPPED, TestAlarm.End.BY_ITSELF)

/** Issue #114, shared axis X: how long a page change takes, how long the old page fades, how far it slides. */
private const val PAGE_MS = 300
private const val PAGE_FADE_OUT_MS = 90
private const val PAGE_SLIDE_PART = 10

/**
 * Issue #114: the room the text and the buttons keep below the graphic at the usual font, the share
 * of the rest the graphic takes, and its sizes.
 */
private val GRAPHIC_RESERVE = 340.dp
private const val GRAPHIC_SHARE = 0.6f
private const val GRAPHIC_WIDTH_SHARE = 0.6f
private val GRAPHIC_MAX = 220.dp
private val GRAPHIC_MIN = 72.dp
private val GRAPHIC_LARGE_FONT_MAX = 120.dp
private const val LARGE_FONT = 1.5f

/** Issue #114: from this width a low page has its buttons beside the text, in a column this wide. */
private val BESIDE_MIN_WIDTH = 560.dp
private val BESIDE_ACTIONS_WIDTH = 280.dp
