package io.github.sanieldous.napreceiver

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.SetupSituation
import io.github.sanieldous.napreceiver.core.start.SetupStep
import io.github.sanieldous.napreceiver.core.start.StartChecks
import io.github.sanieldous.napreceiver.core.start.StartProblem
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.ui.HomeScreen
import io.github.sanieldous.napreceiver.ui.HomeStateTone
import io.github.sanieldous.napreceiver.ui.MonitorUi
import io.github.sanieldous.napreceiver.ui.NapTheme
import io.github.sanieldous.napreceiver.ui.SetupScreen
import io.github.sanieldous.napreceiver.ui.StartCheckDialog
import io.github.sanieldous.napreceiver.ui.StateTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F27, F33 and G3 on single screens with made-up values: the home screen while the media volume
 * is at zero, and the missing permission for full-screen notifications, which the emulator of the
 * tests cannot take away.
 */
@RunWith(AndroidJUnit4::class)
class HearingAndChecksUiTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createComposeRule()

    /**
     * F27, F33: the media volume at zero is said in the warning colour, with the way out. Issue #114:
     * the state stands on the amber warning container, in its colour, not in the red of an alarm.
     */
    @Test
    fun theHomeScreenSaysThatTheMediaVolumeIsAtZeroAndRaisesIt() {
        var raised = 0
        val zeroState = context.getString(R.string.watchdog_connected_volume_zero)
        var ui by mutableStateOf(connected.copy(volumeZero = true, stateText = zeroState, hearingInState = true))
        var warning = Color.Unspecified
        var normal = Color.Unspecified
        compose.setContent {
            warning = NapTheme.extended.onWarningContainer
            normal = MaterialTheme.colorScheme.onSurface
            HomeScreen(
                controller = null,
                camera = null,
                cameraLoaded = true,
                credentialsLost = false,
                ui = ui,
                keepScreenOn = false,
                onStart = { },
                onStop = { },
                onAcknowledge = { },
                onDismissNotice = { },
                onDismissEnded = { },
                onOpenCamera = { },
                onOpenSettings = { },
                onRaiseVolume = { raised++ },
            )
        }
        val hint = context.getString(R.string.home_volume_zero_hint) + " " + context.getString(R.string.home_call_noise_on)
        compose.onNodeWithTag("home_volume_zero_hint").performScrollTo().assertTextEquals(hint)
        // Issue #93, decision of 12.12.: the state names it, in the warning colour.
        compose.onNodeWithTag("home_state").assertTextEquals(zeroState)
        assertEquals(warning, stateColor())
        compose.onNodeWithTag("home_raise_volume").performScrollTo().assertTextEquals(context.getString(R.string.action_raise_volume))
        compose.onNodeWithTag("home_raise_volume").performClick()
        compose.runOnIdle { assertEquals(1, raised) }

        // The user asked for the sound during a call: the card says "volume zero", and so does the
        // home screen, with its way out, not the hint about the call.
        val asked = context.getString(R.string.home_call_asked) + " " + context.getString(R.string.home_call_noise_on)
        compose.runOnIdle { ui = connected.copy(volumeZero = true, callHint = asked) }
        compose.onNodeWithTag("home_volume_zero_hint").performScrollTo().assertTextEquals(hint)
        compose.onNodeWithTag("home_raise_volume").assertExists()
        assertTrue(compose.onAllNodesWithTag("home_call_hint").fetchSemanticsNodes().isEmpty())

        // A call that holds the sound explains the silence by itself (the service then reports no
        // volume zero).
        compose.runOnIdle { ui = connected.copy(volumeZero = false, callHint = "call") }
        compose.onNodeWithTag("home_call_hint").assertExists()
        assertTrue(compose.onAllNodesWithTag("home_volume_zero_hint").fetchSemanticsNodes().isEmpty())

        // The user's own mute explains the silence first, and says so.
        compose.runOnIdle { ui = connected.copy(volumeZero = false, silent = true) }
        compose.onNodeWithTag("home_muted_hint").assertExists()
        assertTrue(compose.onAllNodesWithTag("home_volume_zero_hint").fetchSemanticsNodes().isEmpty())

        // Turned up again, nothing is said, and the state is the calm one.
        compose.runOnIdle { ui = connected }
        assertTrue(compose.onAllNodesWithTag("home_volume_zero_hint").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_raise_volume").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_muted_hint").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("home_state").assertTextEquals(context.getString(R.string.watchdog_connected))
        assertEquals(normal, stateColor())
    }

    /**
     * Issue #93: "stop" asks first, and only "stop" in the question ends monitoring. The button is
     * no longer the filled one beside "mute".
     */
    @Test
    fun stopOnTheHomeScreenAsksFirst() {
        var stops = 0
        var ui by mutableStateOf(connected)
        compose.setContent { home(ui, onStop = { stops++ }) }

        compose.onNodeWithTag("home_stop").assertTextEquals(context.getString(R.string.action_stop)).performClick()
        compose.onNodeWithTag("home_stop_question").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.stop_question_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.stop_question_text)).assertIsDisplayed()
        compose.onNodeWithTag("home_stop_keep").assertTextEquals(context.getString(R.string.action_keep_monitoring)).performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("home_stop_question").fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals("keep monitoring ends nothing", 0, stops) }

        compose.onNodeWithTag("home_stop").performClick()
        compose.onNodeWithTag("home_stop_confirm").assertTextEquals(context.getString(R.string.action_stop)).performClick()
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("home_stop_question").fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(1, stops) }

        // An alarm that begins while the question is open is not hidden behind it.
        compose.onNodeWithTag("home_stop").performClick()
        compose.onNodeWithTag("home_stop_question").assertIsDisplayed()
        compose.runOnIdle { ui = connected.copy(state = WatchdogState.ALARM, alarm = true, alarmSounding = true) }
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("home_stop_question").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
        // Asked during the alarm, the question stays until it is answered.
        compose.onNodeWithTag("home_stop").performClick()
        compose.onNodeWithTag("home_stop_question").assertIsDisplayed()
        compose.onNodeWithTag("home_stop_keep").performClick()
        compose.runOnIdle { assertEquals(1, stops) }

        // Monitoring that ends some other way takes an open question with it.
        compose.runOnIdle { ui = connected }
        compose.onNodeWithTag("home_stop").performClick()
        compose.onNodeWithTag("home_stop_question").assertIsDisplayed()
        compose.runOnIdle { ui = MonitorUi() }
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("home_stop_question").fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(1, stops) }
    }

    /**
     * Issue #93: the sound button says in words what a tap does, as a verb, and tells TalkBack
     * the state of the sound as well.
     */
    @Test
    fun theSoundButtonSaysWhatATapDoesAndTheStateOfTheSound() {
        var ui by mutableStateOf(connected)
        compose.setContent { home(ui) }
        compose.onNodeWithTag("home_mute")
            .assertTextEquals(context.getString(R.string.action_mute))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.state_sound_on)))

        compose.runOnIdle { ui = connected.copy(silent = true) }
        compose.onNodeWithTag("home_mute")
            .assertTextEquals(context.getString(R.string.action_unmute))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.state_sound_off)))
    }

    @Composable
    private fun home(ui: MonitorUi, onStop: () -> Unit = { }) {
        HomeScreen(
            controller = null,
            camera = null,
            cameraLoaded = true,
            credentialsLost = false,
            ui = ui,
            keepScreenOn = false,
            onStart = { },
            onStop = onStop,
            onAcknowledge = { },
            onDismissNotice = { },
            onDismissEnded = { },
            onOpenCamera = { },
            onOpenSettings = { },
        )
    }

    /** The colour the state is drawn in, as laid out. */
    private fun stateColor(): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("home_state").fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single().layoutInput.style.color
    }

    /** F22a: after a failed start the home screen says so, with monitoring off, until dismissed. */
    @Test
    fun theHomeScreenSaysThatMonitoringDidNotStart() {
        val notice = context.getString(R.string.notice_start_failed_title) + ": " +
            context.getString(R.string.cause_authentication_failed)
        var ui by mutableStateOf(MonitorUi(notice = notice, noticeStartFailed = true))
        compose.setContent {
            HomeScreen(
                controller = null,
                camera = null,
                cameraLoaded = true,
                credentialsLost = false,
                ui = ui,
                keepScreenOn = false,
                onStart = { },
                onStop = { },
                onAcknowledge = { },
                onDismissNotice = { ui = ui.copy(notice = "") },
                onDismissEnded = { },
                onOpenCamera = { },
                onOpenSettings = { },
            )
        }
        compose.onNodeWithTag("home_notice").performScrollTo().assertTextEquals(notice)
        compose.onNodeWithTag("home_state").assertTextEquals(context.getString(R.string.home_monitoring_off))
        compose.onNodeWithText(context.getString(R.string.action_dismiss)).performScrollTo().performClick()
        compose.waitUntil(DEVICE_REFRESH_WAIT_MS) { compose.onAllNodesWithTag("home_notice").fetchSemanticsNodes().isEmpty() }
    }

    /** G3: the step "notifications" says when the alarm screen may not open, and leads to the setting. */
    @Test
    fun theSetupSaysWhenTheAlarmScreenMayNotOpen() {
        var state by mutableStateOf(READY.copy(fullScreenAllowed = false))
        val asked = mutableListOf<StartProblem>()
        compose.setContent {
            SetupScreen(
                step = SetupStep.NOTIFICATIONS,
                situation = SetupSituation(localNetworkPermission = false),
                camera = null,
                settings = AppSettings(),
                monitoring = false,
                deviceState = { state },
                onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onFixStartProblem = { asked += it },
                onOpenCamera = { },
                onNext = { },
                onBack = null,
            )
        }
        compose.onNodeWithTag("setup_full_screen").performScrollTo()
            .assertTextEquals(context.getString(R.string.start_problem_full_screen_title))
        compose.onNodeWithText(context.getString(R.string.start_problem_full_screen_text)).assertExists()
        // Not done while the alarm screen may not open: the way on is a quiet "Skip".
        compose.onNodeWithTag("setup_skip").assertTextEquals(context.getString(R.string.action_skip))
        assertTrue(compose.onAllNodesWithTag("setup_next").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("setup_full_screen_open").performClick()
        compose.runOnIdle { assertEquals(listOf(StartProblem.FULL_SCREEN_DENIED), asked) }

        // Allowed in Android's setting: the line goes, the step is done.
        compose.runOnIdle { state = READY }
        compose.waitUntil(DEVICE_REFRESH_WAIT_MS) {
            compose.onAllNodesWithTag("setup_full_screen").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("setup_next").assertTextEquals(context.getString(R.string.action_continue))
        assertTrue(compose.onAllNodesWithTag("setup_skip").fetchSemanticsNodes().isEmpty())

        // Without notifications only the notifications are asked for.
        compose.runOnIdle { state = READY.copy(notificationsAllowed = false, fullScreenAllowed = false) }
        compose.waitUntil(DEVICE_REFRESH_WAIT_MS) {
            compose.onAllNodesWithTag("setup_allow").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(compose.onAllNodesWithTag("setup_full_screen").fetchSemanticsNodes().isEmpty())
    }

    /** G3: the check before a start warns without blocking and offers the setting. */
    @Test
    fun theCheckBeforeAStartNamesTheMissingFullScreenPermission() {
        val problems = StartChecks.problems(READY.copy(fullScreenAllowed = false), AppSettings())
        assertEquals(listOf(StartProblem.FULL_SCREEN_DENIED), problems)
        val fixed = mutableListOf<StartProblem>()
        var started = false
        compose.setContent {
            StartCheckDialog(problems = problems, onFix = { fixed += it }, onStart = { started = true }, onCancel = { })
        }
        compose.onNodeWithText(context.getString(R.string.start_problem_full_screen_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.start_problem_full_screen_text)).assertIsDisplayed()
        compose.onNodeWithTag("start_check_fix_FULL_SCREEN_DENIED")
            .assertTextEquals(context.getString(R.string.action_open_setting))
            .performClick()
        compose.onNodeWithTag("start_check_start").performClick()
        compose.runOnIdle {
            assertEquals(listOf(StartProblem.FULL_SCREEN_DENIED), fixed)
            assertTrue("the start is not blocked", started)
        }
    }

    /**
     * Issue #261, points 2 and 4: "Do not disturb" that silences the alarm and the sound on a
     * Bluetooth device are notes beside the state, in amber, the one about the alarm first and
     * with its way out. They do not replace the state, which still says that sound arrives.
     */
    @Test
    fun theHomeScreenNotesDoNotDisturbAndBluetoothBesideTheState() {
        var opened = 0
        var ui by mutableStateOf(connected.copy(alarmSilencedByDnd = true, soundOnBluetooth = true))
        compose.setContent {
            HomeScreen(
                controller = null,
                camera = null,
                cameraLoaded = true,
                credentialsLost = false,
                ui = ui,
                keepScreenOn = false,
                onStart = { },
                onStop = { },
                onAcknowledge = { },
                onDismissNotice = { },
                onDismissEnded = { },
                onOpenCamera = { },
                onOpenSettings = { },
                onOpenDoNotDisturb = { opened++ },
            )
        }
        compose.onNodeWithTag("home_state").assertTextEquals(context.getString(R.string.watchdog_connected))
        compose.onNodeWithTag("home_state_tone").assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.WARNING))
        compose.onNodeWithTag("home_dnd_hint").performScrollTo().assertTextEquals(context.getString(R.string.home_dnd_hint))
        compose.onNodeWithTag("home_bluetooth_hint").performScrollTo().assertTextEquals(context.getString(R.string.home_bluetooth_hint))
        val dnd = compose.onNodeWithTag("home_dnd_hint").fetchSemanticsNode().boundsInRoot
        val bluetooth = compose.onNodeWithTag("home_bluetooth_hint").fetchSemanticsNode().boundsInRoot
        assertTrue("the note about the alarm comes first", dnd.top < bluetooth.top)
        compose.onNodeWithTag("home_open_dnd").performScrollTo()
            .assertTextEquals(context.getString(R.string.action_open_setting))
            .performClick()
        compose.runOnIdle { assertEquals(1, opened) }

        // Beside the media volume at zero, which total silence brings as well: both are said.
        compose.runOnIdle {
            ui = connected.copy(
                volumeZero = true,
                hearingInState = true,
                stateText = context.getString(R.string.watchdog_connected_volume_zero),
                alarmSilencedByDnd = true,
            )
        }
        compose.onNodeWithTag("home_volume_zero_hint").performScrollTo().assertExists()
        compose.onNodeWithTag("home_dnd_hint").performScrollTo().assertExists()
        assertTrue(compose.onAllNodesWithTag("home_bluetooth_hint").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_volume_zero_dnd_hint").fetchSemanticsNodes().isEmpty())

        // Owner decision of 23.12.2026: when total silence is what mutes the camera, the hint names
        // "Do not disturb" and offers no "turn up"; the button of the note is the way out. Such a
        // mode drops the noise vibration too, so the service says no noise is reported (M1).
        val noNoise = context.getString(R.string.home_call_noise_off)
        compose.runOnIdle {
            ui = connected.copy(
                volumeZero = true,
                volumeZeroByDnd = true,
                hearingInState = true,
                stateText = context.getString(R.string.watchdog_connected_volume_zero),
                alarmSilencedByDnd = true,
                noiseHint = noNoise,
            )
        }
        compose.onNodeWithTag("home_volume_zero_dnd_hint").performScrollTo()
            .assertTextEquals(context.getString(R.string.home_volume_zero_dnd_hint) + " " + noNoise)
        assertTrue(compose.onAllNodesWithTag("home_volume_zero_hint").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_raise_volume").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("home_open_dnd").performScrollTo().assertExists()
        // One way out, not two: the hint brings no button of its own beside the note's.
        assertTrue(compose.onAllNodesWithTag("home_volume_zero_open_dnd").fetchSemanticsNodes().isEmpty())

        // Owner decision of 23.12.2026: a priority mode that leaves media out mutes the camera but
        // lets alarms through. No note about the alarm then, so the hint brings its own way out.
        compose.runOnIdle {
            ui = connected.copy(
                volumeZero = true,
                volumeZeroByDnd = true,
                hearingInState = true,
                stateText = context.getString(R.string.watchdog_connected_volume_zero),
            )
        }
        compose.onNodeWithTag("home_volume_zero_dnd_hint").performScrollTo().assertExists()
        assertTrue(compose.onAllNodesWithTag("home_dnd_hint").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_raise_volume").fetchSemanticsNodes().isEmpty())
        val before = opened
        compose.onNodeWithTag("home_volume_zero_open_dnd").performScrollTo()
            .assertTextEquals(context.getString(R.string.action_open_setting))
            .performClick()
        compose.runOnIdle { assertEquals(before + 1, opened) }

        // Nothing to note: no hint and the calm state.
        compose.runOnIdle { ui = connected }
        assertTrue(compose.onAllNodesWithTag("home_dnd_hint").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_open_dnd").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_bluetooth_hint").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("home_state_tone").assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.CALM))

        // Monitoring off: nothing, whatever a stale value says.
        compose.runOnIdle { ui = MonitorUi(alarmSilencedByDnd = true, soundOnBluetooth = true) }
        assertTrue(compose.onAllNodesWithTag("home_dnd_hint").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_bluetooth_hint").fetchSemanticsNodes().isEmpty())
    }

    /** Issue #261, point 2: the check before a start warns without blocking and offers the setting. */
    @Test
    fun theCheckBeforeAStartNamesDoNotDisturbThatSilencesTheAlarm() {
        val problems = StartChecks.problems(READY.copy(alarmsSilencedByDnd = true), AppSettings())
        assertEquals(listOf(StartProblem.ALARMS_SILENCED_BY_DND), problems)
        val fixed = mutableListOf<StartProblem>()
        var started = false
        compose.setContent {
            StartCheckDialog(problems = problems, onFix = { fixed += it }, onStart = { started = true }, onCancel = { })
        }
        compose.onNodeWithText(context.getString(R.string.start_problem_dnd_title)).assertIsDisplayed()
        compose.onNodeWithTag("start_check_text_ALARMS_SILENCED_BY_DND").assertTextEquals(context.getString(R.string.start_problem_dnd_text))
        compose.onNodeWithTag("start_check_fix_ALARMS_SILENCED_BY_DND")
            .assertTextEquals(context.getString(R.string.action_open_setting))
            .performClick()
        compose.onNodeWithTag("start_check_start").performClick()
        compose.runOnIdle {
            assertEquals(listOf(StartProblem.ALARMS_SILENCED_BY_DND), fixed)
            assertTrue("the start is not blocked", started)
        }
    }

    /** Connected and heard, as the service writes it. */
    private val connected = MonitorUi(
        state = WatchdogState.CONNECTED,
        stateText = context.getString(R.string.watchdog_connected),
        noiseHint = context.getString(R.string.home_call_noise_on),
    )

    private companion object {
        val READY = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = false,
            batteryPercent = 90,
            charging = true,
            localNetworkAllowed = true,
            notificationsAllowed = true,
        )

        /** The setup reads the phone twice a second. */
        const val DEVICE_REFRESH_WAIT_MS = 5_000L
        const val UI_WAIT_MS = 5_000L
    }
}
