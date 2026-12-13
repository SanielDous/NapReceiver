package io.github.sanieldous.napreceiver

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.FirstStart
import io.github.sanieldous.napreceiver.core.start.SetupSituation
import io.github.sanieldous.napreceiver.core.start.SetupStep
import io.github.sanieldous.napreceiver.core.start.StartProblem
import io.github.sanieldous.napreceiver.ui.FilledButton
import io.github.sanieldous.napreceiver.ui.NapTheme
import io.github.sanieldous.napreceiver.ui.SetupScreen
import io.github.sanieldous.napreceiver.ui.StepGraphicMoving
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #114, setup B: the pages of the setup on their own, with a phone state the test sets. The
 * step indicator, the states done, refused, partial and test alarm sounding, "What happens without
 * it?", the way forward and back, the graphic with and without Android's animations, and a large
 * font or a low window, where the buttons stay in reach.
 */
@RunWith(AndroidJUnit4::class)
class SetupPagesUiTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val host = Host()

    /** Android's animation scale before a test changed it, to be put back. */
    private var scaleBefore: String? = null

    @After
    fun tearDown() {
        scaleBefore?.let { shell("settings put global animator_duration_scale ${it.takeIf { s -> s.toFloatOrNull() != null } ?: "1"}") }
    }

    /**
     * The indicator counts the list the pages walk through: 7 steps where Android asks for the local
     * network, 6 before. TalkBack reads it as one phrase. Forward and back go one page each, and
     * after each change the headline of the new page has the focus.
     */
    @Test
    fun theIndicatorFollowsThePagesForwardAndBackOnBothAndroidVersions() {
        show()
        for (network in listOf(true, false)) {
            val situation = SetupSituation(localNetworkPermission = network)
            compose.runOnIdle {
                host.situation = situation
                host.step = FirstStart.first
            }
            val steps = FirstStart.steps(situation)
            assertEquals(if (network) 7 else 6, steps.size)
            steps.forEachIndexed { index, step ->
                compose.onNodeWithTag("setup_step_count").assertTextEquals(context.getString(R.string.setup_step_count, index + 1, steps.size))
                compose.runOnIdle { assertEquals(step, host.step) }
                if (index > 0) compose.onNodeWithTag("setup_title").assertIsFocused()
                if (index < steps.lastIndex) wayOn()
            }
            for (index in steps.indices.reversed().drop(1)) {
                compose.onNodeWithTag("setup_back").performClick()
                compose.onNodeWithTag("setup_step_count").assertTextEquals(context.getString(R.string.setup_step_count, index + 1, steps.size))
                compose.onNodeWithTag("setup_title").assertIsFocused()
            }
            compose.runOnIdle { assertEquals(FirstStart.first, host.step) }
            assertEquals("no way back past the safety note of a first start", 0, count("setup_back"))
        }
    }

    /** Every page has exactly one filled button, whatever the state of its step. */
    @Test
    fun everyPageHasOneFilledButton() {
        host.situation = SetupSituation(localNetworkPermission = true)
        show()
        for (device in listOf(READY, READY.copy(localNetworkAllowed = false, notificationsAllowed = false, batteryOptimized = true))) {
            compose.runOnIdle { host.device = device }
            for (step in SetupStep.entries) {
                compose.runOnIdle { host.step = step }
                compose.waitUntil(UI_WAIT_MS) { filled() == 1 }
            }
        }
    }

    /** "What happens without it?" is folded at first, unfolds and folds again, and says which it is. */
    @Test
    fun whatHappensWithoutItUnfoldsAndSaysSo() {
        host.step = SetupStep.BATTERY
        show()
        assertEquals(0, count("setup_without_text"))
        expanded(false)
        compose.onNodeWithTag("setup_without").performScrollTo().performClick()
        compose.onNodeWithTag("setup_without_text").performScrollTo().assertIsDisplayed()
        expanded(true)
        compose.onNodeWithTag("setup_without").performScrollTo().performClick()
        compose.waitUntil(UI_WAIT_MS) { count("setup_without_text") == 0 }
        expanded(false)
    }

    /** A: allowed. The check, "Allowed.", no button to allow, and "Continue" is the filled button. */
    @Test
    fun aStepThatIsDoneSaysAllowedAndContinueIsFilled() {
        host.device = READY.copy(notificationsAllowed = false)
        host.step = SetupStep.NOTIFICATIONS
        show()
        state(R.string.setup_not_allowed)
        assertOnlyFilled("setup_allow", "setup_skip")
        compose.runOnIdle { host.device = READY }
        compose.waitUntil(UI_WAIT_MS) { count("setup_allow") == 0 }
        state(R.string.setup_allowed)
        assertOnlyFilled("setup_next")
        assertEquals(0, count("setup_skip"))
    }

    /**
     * B: refused. Android answered "Allow" and the permission is still missing: the page says so,
     * and "What happens without it?" stands open. "Allow" stays the way, which leads to the settings
     * of the app once Android no longer asks.
     */
    @Test
    fun aRefusedPermissionSaysSoAndUnfoldsWhatHappensWithoutIt() {
        host.device = READY.copy(notificationsAllowed = false)
        host.step = SetupStep.NOTIFICATIONS
        show()
        assertEquals(0, count("setup_without_text"))
        compose.onNodeWithTag("setup_allow").performClick()
        compose.runOnIdle { assertEquals(listOf(StartProblem.NOTIFICATIONS_DENIED), host.asked) }
        // Android's question covers the app for a moment; it comes back to the front with the answer.
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitUntil(UI_WAIT_MS) { count("setup_without_text") == 1 }
        expanded(true)
        state(R.string.setup_not_allowed)
        assertOnlyFilled("setup_allow", "setup_skip")
    }

    /** C: notifications allowed, but the alarm screen and a channel of notices are missing: one row each. */
    @Test
    fun aPartlyAllowedStepHasOneRowForEachMissingPart() {
        host.device = READY.copy(fullScreenAllowed = false, noticeChannelsBlocked = true)
        host.step = SetupStep.NOTIFICATIONS
        show()
        state(R.string.setup_allowed)
        compose.onNodeWithTag("setup_full_screen").performScrollTo()
            .assertTextEquals(context.getString(R.string.start_problem_full_screen_title))
        compose.onNodeWithTag("setup_notice_channels").performScrollTo()
            .assertTextEquals(context.getString(R.string.start_problem_notice_channels_title))
        // The alarm screen first: its way is the filled button; the notices open from their row.
        assertOnlyFilled("setup_full_screen_open", "setup_notice_channels_open", "setup_skip")
        compose.onNodeWithTag("setup_full_screen_open").performClick()
        compose.onNodeWithTag("setup_notice_channels_open").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(StartProblem.FULL_SCREEN_DENIED, StartProblem.NOTICE_CHANNELS_BLOCKED), host.asked)
        }
    }

    /** D: while the test alarm sounds, "Acknowledge alarm" is filled and "Done" waits outlined. */
    @Test
    fun whileTheTestAlarmSoundsAcknowledgingIsTheFilledButton() {
        host.step = SetupStep.TEST_ALARM
        show()
        assertOnlyFilled("setup_alarm_start", "setup_skip")
        compose.onNodeWithTag("setup_alarm_start").performClick()
        compose.waitUntil(UI_WAIT_MS) { count("setup_alarm_sounding") == 1 }
        compose.onNodeWithTag("setup_title").assertTextEquals(context.getString(R.string.setup_alarm_title_sounding))
        assertOnlyFilled("setup_alarm_acknowledge", "setup_next")
        compose.onNodeWithTag("setup_next").assertTextEquals(context.getString(R.string.action_done))
        compose.onNodeWithTag("setup_alarm_acknowledge").performClick()
        compose.waitUntil(UI_WAIT_MS) { count("setup_alarm_sounding") == 0 }
        assertOnlyFilled("setup_next", "setup_alarm_start")
    }

    /**
     * With Android's "remove animations" the graphic of the camera step stands still; with
     * animations its dots run until a camera is set up, and stop once one is.
     */
    @Test
    fun theGraphicMovesOnlyWithAnimationsAndOnlyWhileSomethingHappens() {
        scaleBefore = shell("settings get global animator_duration_scale").trim()
        shell("settings put global animator_duration_scale 0")
        host.step = SetupStep.CAMERA
        show()
        graphicMoving(false)

        shell("settings put global animator_duration_scale 1")
        compose.runOnIdle { host.step = SetupStep.CONNECTION_TEST }
        compose.runOnIdle { host.step = SetupStep.CAMERA }
        graphicMoving(true)
        compose.runOnIdle { host.camera = CAMERA }
        graphicMoving(false)
    }

    /**
     * Twice the font on a phone 320 dp wide: the graphic goes, and the button of the step and the
     * way on stand whole on the screen. The same in landscape, without a large font.
     */
    @Test
    fun aLargeFontOrALowWindowKeepsTheButtonsInReach() {
        host.device = READY.copy(notificationsAllowed = false)
        host.step = SetupStep.NOTIFICATIONS
        var look by mutableStateOf(Look(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, fontScale = 2f))
        compose.setContent { Sized(look) { Screen() } }
        buttonsInReach()

        compose.runOnIdle { look = Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, fontScale = 1f) }
        buttonsInReach()

        // A phone in portrait with the usual font shows the graphic.
        compose.runOnIdle { look = Look(PORTRAIT_WIDTH_DP, PORTRAIT_HEIGHT_DP, fontScale = 1f) }
        compose.waitUntil(UI_WAIT_MS) { count("setup_graphic") == 1 }
        compose.onNodeWithTag("setup_graphic").assertIsDisplayed()
    }

    private fun buttonsInReach() {
        compose.waitUntil(UI_WAIT_MS) { count("setup_graphic") == 0 }
        val screen = compose.onNodeWithTag(SCREEN_TAG).fetchSemanticsNode().boundsInRoot
        for (tag in listOf("setup_allow", "setup_skip")) {
            val bounds = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$tag whole on the screen: $bounds in $screen", bounds.top >= screen.top - 1f && bounds.bottom <= screen.bottom + 1f)
        }
    }

    private fun show() {
        compose.setContent { Screen() }
    }

    @Composable
    private fun Screen() {
        NapTheme {
            Box(Modifier.fillMaxSize().testTag(SCREEN_TAG)) {
                SetupScreen(
                    step = host.step,
                    situation = host.situation,
                    camera = host.camera,
                    settings = AppSettings(),
                    monitoring = false,
                    deviceState = { host.device },
                    onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                    onFixStartProblem = { host.asked += it },
                    onOpenCamera = { },
                    onNext = { FirstStart.next(host.step, host.situation)?.let { host.step = it } },
                    onBack = FirstStart.previous(host.step, host.situation)?.let { previous -> { host.step = previous } },
                    testAlarmSounding = host.sounding,
                    onTestAlarm = { host.sounding = true },
                    onAcknowledgeTestAlarm = { host.sounding = false },
                )
            }
        }
    }

    /** The screen [look] large, at a density that fits it on the emulator, with its font size. */
    @Composable
    private fun Sized(look: Look, content: @Composable () -> Unit) {
        val metrics = context.resources.displayMetrics
        val density = minOf(metrics.density, metrics.widthPixels / look.widthDp.toFloat(), metrics.heightPixels * FIT / look.heightDp)
        CompositionLocalProvider(LocalDensity provides Density(density, look.fontScale)) {
            Box(Modifier.size(look.widthDp.dp, look.heightDp.dp)) { content() }
        }
    }

    private data class Look(val widthDp: Int, val heightDp: Int, val fontScale: Float)

    /** The way on from a page: "Understood", "Continue" or "Skip". */
    private fun wayOn() {
        val way = listOf("setup_acknowledge", "setup_next", "setup_skip").first { count(it) > 0 }
        compose.onNodeWithTag(way).performClick()
    }

    private fun state(text: Int) {
        compose.waitUntil(UI_WAIT_MS) {
            runCatching { compose.onNodeWithTag("setup_state").assertTextEquals(context.getString(text)) }.isSuccess
        }
    }

    private fun expanded(open: Boolean) {
        val words = context.getString(if (open) R.string.settings_expanded else R.string.settings_collapsed)
        compose.onNodeWithTag("setup_without").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, words))
    }

    private fun graphicMoving(moving: Boolean) {
        compose.waitUntil(UI_WAIT_MS) {
            runCatching { compose.onNodeWithTag("setup_graphic").assert(SemanticsMatcher.expectValue(StepGraphicMoving, moving)) }.isSuccess
        }
    }

    private fun filled(): Int = compose.onAllNodes(SemanticsMatcher.expectValue(FilledButton, true)).fetchSemanticsNodes().size

    /** Issue #93: [filled] is the one filled button of the page, and each of [others] is there and not filled. */
    private fun assertOnlyFilled(filled: String, vararg others: String) {
        compose.onNodeWithTag(filled).assert(SemanticsMatcher.expectValue(FilledButton, true))
        for (other in others) compose.onNodeWithTag(other).assert(SemanticsMatcher.expectValue(FilledButton, false))
        assertEquals("filled buttons", 1, filled())
    }

    private fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    /** What the pages show; the test changes it. */
    private class Host {
        var step by mutableStateOf(SetupStep.SAFETY_NOTE)
        var situation by mutableStateOf(SetupSituation(localNetworkPermission = false))
        var camera by mutableStateOf<Camera?>(null)
        var device by mutableStateOf(READY)
        var sounding by mutableStateOf(false)
        val asked = mutableListOf<StartProblem>()
    }

    private companion object {
        const val SCREEN_TAG = "test_screen"
        const val UI_WAIT_MS = 10_000L
        const val SMALL_WIDTH_DP = 320
        const val SMALL_HEIGHT_DP = 640
        const val LANDSCAPE_WIDTH_DP = 720
        const val LANDSCAPE_HEIGHT_DP = 360
        const val PORTRAIT_WIDTH_DP = 411
        const val PORTRAIT_HEIGHT_DP = 860

        /** The share of the emulator's height the screen may take: the window is a little smaller. */
        const val FIT = 0.85f
        val CAMERA = Camera("test", CameraSettings(name = "Kinderzimmer", mainUrl = "rtsp://192.0.2.10:554/stream1"), Credentials())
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
    }
}
