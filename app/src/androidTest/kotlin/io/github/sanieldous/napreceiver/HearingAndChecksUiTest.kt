package io.github.sanieldous.napreceiver

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import io.github.sanieldous.napreceiver.ui.MonitorUi
import io.github.sanieldous.napreceiver.ui.SetupScreen
import io.github.sanieldous.napreceiver.ui.StartCheckDialog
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

    /** F27, F33: the media volume at zero is said in the error colour, with the way out. */
    @Test
    fun theHomeScreenSaysThatTheMediaVolumeIsAtZeroAndRaisesIt() {
        var raised = 0
        var ui by mutableStateOf(connected.copy(volumeZero = true))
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
                onOpenDebug = { },
                onRaiseVolume = { raised++ },
            )
        }
        val hint = context.getString(R.string.home_volume_zero_hint) + " " + context.getString(R.string.home_call_noise_on)
        compose.onNodeWithTag("home_volume_zero_hint").performScrollTo().assertTextEquals(hint)
        // The state itself stays as it is (issue 93, question 1).
        compose.onNodeWithTag("home_state").assertTextEquals(context.getString(R.string.watchdog_connected))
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

        // Turned up again, nothing is said.
        compose.runOnIdle { ui = connected }
        assertTrue(compose.onAllNodesWithTag("home_volume_zero_hint").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_raise_volume").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_muted_hint").fetchSemanticsNodes().isEmpty())
    }

    /** F22a: after a failed start the home screen says so, with monitoring off, until dismissed. */
    @Test
    fun theHomeScreenSaysThatMonitoringDidNotStart() {
        val notice = context.getString(R.string.notice_start_failed_title) + ": " +
            context.getString(R.string.cause_authentication_failed)
        var ui by mutableStateOf(MonitorUi(notice = notice))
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
                onOpenDebug = { },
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
        compose.onNodeWithTag("setup_full_screen_open").performScrollTo().performClick()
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
    }
}
