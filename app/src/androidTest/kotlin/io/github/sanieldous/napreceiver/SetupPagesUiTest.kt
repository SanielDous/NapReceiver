package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import io.github.sanieldous.napreceiver.ui.NapColors
import io.github.sanieldous.napreceiver.ui.NapDarkColors
import io.github.sanieldous.napreceiver.ui.NapTheme
import io.github.sanieldous.napreceiver.ui.SetupScreen
import io.github.sanieldous.napreceiver.ui.StepGraphicMoving
import java.util.Locale
import kotlin.math.abs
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
                // Counted on the page alone, once the page before has gone.
                compose.waitUntil(UI_WAIT_MS) { count("setup_page") == 1 }
                compose.waitForIdle()
                assertEquals("filled buttons on $step", 1, filled())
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

    /**
     * A double tap on "Understood" leads one page on: the second tap lands on "Skip" of the next
     * page, which stands where "Understood" stood, and does nothing. A tap later counts. With
     * Android's animations off, where the next page stands at once.
     */
    @Test
    fun aDoubleTapOnTheWayOnDoesNotSkipTheNextPage() {
        animations(false)
        show()
        val steps = FirstStart.steps(host.situation)
        val spot = bounds("setup_acknowledge").center
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("setup_acknowledge").performClick()
            compose.mainClock.advanceTimeBy(DOUBLE_TAP_GAP_MS)
            assertTrue("the second tap lands on Skip", bounds("setup_skip").contains(spot))
            compose.onRoot().performTouchInput { click(spot) }
            compose.mainClock.advanceTimeBy(DOUBLE_TAP_GAP_MS)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.runOnIdle { assertEquals(steps[1], host.step) }
        compose.onNodeWithTag("setup_skip").performClick()
        compose.runOnIdle { assertEquals(steps[2], host.step) }
    }

    /**
     * A double tap on "Start test alarm" does not acknowledge it at once: "Acknowledge alarm" comes
     * where the start stood, and takes a tap only a double tap's time later.
     */
    @Test
    fun aDoubleTapOnTheStartOfTheTestAlarmDoesNotEndIt() {
        animations(false)
        host.step = SetupStep.TEST_ALARM
        show()
        val spot = bounds("setup_alarm_start").center
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("setup_alarm_start").performClick()
            compose.mainClock.advanceTimeBy(DOUBLE_TAP_GAP_MS)
            assertTrue("the second tap lands on Acknowledge alarm", bounds("setup_alarm_acknowledge").contains(spot))
            compose.onRoot().performTouchInput { click(spot) }
            compose.mainClock.advanceTimeBy(DOUBLE_TAP_GAP_MS)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.runOnIdle { assertTrue("still sounding", host.sounding) }
        compose.onNodeWithTag("setup_alarm_acknowledge").performClick()
        compose.runOnIdle { assertTrue("acknowledged", !host.sounding) }
    }

    /**
     * O12: a test alarm started in the settings, the setup shown again: on its last page it counts
     * as tried, "Done" waits beside "Acknowledge alarm", and once acknowledged "Done" is filled.
     */
    @Test
    fun aTestAlarmStartedElsewhereCountsOnTheLastPage() {
        host.step = SetupStep.TEST_ALARM
        host.sounding = true
        show()
        compose.waitUntil(UI_WAIT_MS) { count("setup_next") == 1 }
        assertEquals(0, count("setup_skip"))
        assertOnlyFilled("setup_alarm_acknowledge", "setup_next")
        compose.onNodeWithTag("setup_alarm_acknowledge").performClick()
        compose.waitUntil(UI_WAIT_MS) { count("setup_alarm_acknowledge") == 0 }
        assertOnlyFilled("setup_next", "setup_alarm_start")
    }

    /**
     * The safety note with its graphic on phones of usual sizes: the graphic is there and nothing
     * scrolls, so that no fade lies over the last statement. On small phones and at a larger font
     * the statements may leave no room for a graphic (decision of 31.12.2026, issue #389); every one
     * still stands above "Understood".
     */
    @Test
    fun theSafetyNoteWithItsGraphicDoesNotScroll() {
        var look by mutableStateOf(Look(360, 740, fontScale = 1f))
        compose.setContent { Sized(look) { Screen() } }
        for (next in listOf(Look(360, 740, 1f), Look(360, 800, 1f), Look(412, 915, 1f))) {
            compose.runOnIdle { look = next }
            compose.waitUntil(UI_WAIT_MS) { count("safety_note") == 1 }
            compose.waitForIdle()
            assertEquals("a graphic in $next", 1, count("setup_graphic"))
            assertEquals("nothing scrolls in $next", 0f, scrollMax(), 0.5f)
            centred(next)
        }
        // Small phones and a larger font: a graphic where the rule gives one, every statement in view all the same.
        for (next in listOf(Look(360, 800, 1.15f), Look(360, 640, 1f), Look(320, 640, 1f))) {
            compose.runOnIdle { look = next }
            compose.waitUntil(UI_WAIT_MS) { count("safety_note") == 1 }
            compose.waitForIdle()
            assertTrue("every statement above Understood in $next", bounds("safety_note").bottom <= bounds("setup_acknowledge").top + 1f)
            assertEquals("nothing scrolls in $next", 0f, scrollMax(), 0.5f)
            centred(next)
        }
    }

    /**
     * Issue #389, decision of 31.12.2026, in every language of the app: at the usual font nothing
     * scrolls on a small phone either. At 115 % the page may scroll on phones of 360 x 640 and 320 x
     * 640 dp and on no larger one: the four statements at their smaller size are higher than what
     * the headline and the button leave there. What is out of view then is a part of the last
     * statement, the long one about the network; the one that says when there is no alarm stands
     * whole above the fade. The phones are laid out without the bars of the emulator, and less high
     * by the room their own take (24 dp above, 48 dp for three buttons below), at the density of a
     * phone, larger than the window: scaled down to fit the window, each line of text is rounded up
     * to whole pixels, which adds up over a page and makes one scroll that does not on a phone. A
     * phone of 360 x 800 dp has room for the graphic in every language.
     */
    @Test
    fun theStatementAboutNoAlarmStandsInViewInEveryLanguage() {
        var look by mutableStateOf(Look(360, 640 - BARS_DP, fontScale = 1f))
        var language by mutableStateOf(LANGUAGES.first())
        compose.setContent {
            Localized(language) {
                CompositionLocalProvider(LocalDensity provides Density(PHONE_DENSITY, look.fontScale)) {
                    Box(Modifier.requiredSize(look.widthDp.dp, look.heightDp.dp).consumeWindowInsets(WindowInsets.safeDrawing)) { Screen() }
                }
            }
        }
        val small = listOf(Look(360, 640 - BARS_DP, 1f), Look(320, 640 - BARS_DP, 1f))
        for (tag in LANGUAGES) {
            for (next in listOf(Look(360, 800 - BARS_DP, 1f), Look(360, 800 - BARS_DP, 1.15f)) + small + small.map { it.copy(fontScale = 1.15f) }) {
                compose.runOnIdle {
                    language = tag
                    look = next
                }
                compose.waitUntil(UI_WAIT_MS) { count("safety_note_no_alarm") == 1 }
                compose.waitForIdle()
                compose.onNodeWithTag("safety_note_no_alarm").assertTextEquals(resources(tag).getString(R.string.setup_safety_no_alarm))
                val dp = PHONE_DENSITY
                assertEquals("the whole phone is laid out", next.heightDp * dp, bounds(SCREEN_TAG).height, 1f)
                val mayScroll = next.fontScale > 1f && next.heightDp <= 640 - BARS_DP
                if (!mayScroll) assertEquals("nothing scrolls in $tag, $next", 0f, scrollMax(), 0.5f)
                if (next == Look(360, 800 - BARS_DP, 1f)) assertEquals("a graphic in $tag, $next", 1, count("setup_graphic"))
                // The button has 12 dp of its own above it; while more follows, 32 dp of the page fade.
                val clear = bounds("setup_acknowledge").top - (if (scrollMax() > 0.5f) 12 + 32 else 12) * dp
                val noAlarm = bounds("safety_note_no_alarm")
                assertTrue("when there is no alarm stands in view in $tag, $next: $noAlarm, clear until $clear", noAlarm.bottom <= clear + 1f)
                assertTrue("the network last in $tag, $next", noAlarm.bottom <= bounds("safety_note_network").top)
            }
        }
    }

    /**
     * N4a, issue #131: with the way through a VPN app over mobile data allowed, the note says so
     * instead of "never over mobile data", and its longer line still stands whole above
     * "Understood", on the smallest phone too.
     */
    @Test
    fun theSafetyNoteWithTheVpnAllowedStillStandsWhole() {
        host.settings = AppSettings(vpnOverMobileData = true)
        var look by mutableStateOf(Look(412, 915, fontScale = 1f))
        compose.setContent { Sized(look) { Screen() } }
        for (next in listOf(Look(412, 915, 1f), Look(360, 640, 1f), Look(320, 640, 1f))) {
            compose.runOnIdle { look = next }
            compose.waitUntil(UI_WAIT_MS) { count("safety_note") == 1 }
            compose.waitForIdle()
            compose.onNodeWithTag("safety_note_network").assertTextEquals(context.getString(R.string.setup_safety_unencrypted_vpn))
            assertTrue("every statement above Understood in $next", bounds("safety_note").bottom <= bounds("setup_acknowledge").top + 1f)
            assertEquals("nothing scrolls in $next", 0f, scrollMax(), 0.5f)
        }
    }

    /**
     * Red belongs to the alarm (issue #114): on the pages of the setup nothing is red but "Acknowledge
     * alarm" of the test alarm, on its page and on the bar of the other pages; a refusal, a missing
     * part, a low alarm volume and the bar itself are amber or calm.
     */
    @Test
    fun nothingInTheSetupIsRedButAcknowledgingTheAlarm() {
        host.device = READY.copy(notificationsAllowed = false)
        host.step = SetupStep.NOTIFICATIONS
        // The dark colours the search looks for, whatever the theme of the app.
        show(dark = true)
        compose.onNodeWithTag("setup_allow").performClick()
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitUntil(UI_WAIT_MS) { count("setup_without_text") == 1 }
        redOnlyIn()
        compose.runOnIdle { host.device = READY.copy(fullScreenAllowed = false) }
        compose.waitUntil(UI_WAIT_MS) { count("setup_full_screen") == 1 }
        redOnlyIn()
        compose.runOnIdle {
            host.device = READY.copy(alarmVolumePercent = 0)
            host.step = SetupStep.TEST_ALARM
        }
        compose.waitUntil(UI_WAIT_MS) { count("setup_alarm_volume_title") == 1 }
        redOnlyIn()
        compose.runOnIdle { host.sounding = true }
        compose.waitUntil(UI_WAIT_MS) { count("setup_alarm_acknowledge") == 1 }
        redOnlyIn("setup_alarm_acknowledge")
        compose.onNodeWithTag("setup_back").performClick()
        compose.waitUntil(UI_WAIT_MS) { count("setup_test_alarm_bar") == 1 }
        redOnlyIn("setup_test_alarm_bar_acknowledge")
    }

    /** What the safety note leaves free lies about evenly above its graphic or headline and below its last statement. */
    private fun centred(look: Look) {
        val page = bounds("setup_page")
        val first = if (count("setup_graphic") == 1) bounds("setup_graphic") else bounds("setup_title")
        val above = first.top - page.top
        val below = bounds("setup_acknowledge").top - bounds("safety_note").bottom
        assertTrue("centred in $look: $above above, $below below", abs(above - below) <= page.height * CENTRED_SHARE)
    }

    /** No pixel in the red of an alarm outside the buttons [allowed], and some inside each of them. */
    private fun redOnlyIn(vararg allowed: String) {
        compose.waitUntil(UI_WAIT_MS) { count("setup_page") == 1 }
        compose.waitForIdle()
        val screen = bounds(SCREEN_TAG)
        val boxes = allowed.map { bounds(it).translate(-screen.topLeft).inflate(RED_EDGE_PX) }
        val image = compose.onNodeWithTag(SCREEN_TAG).captureToImage().toPixelMap()
        val reds = listOf(NapDarkColors.error, NapDarkColors.errorContainer)
        var first: Offset? = null
        var stray = 0
        for (y in 0 until image.height step 2) {
            for (x in 0 until image.width step 2) {
                val at = Offset(x.toFloat(), y.toFloat())
                if (reds.any { near(it, image[x, y]) } && boxes.none { it.contains(at) }) {
                    stray++
                    if (first == null) first = at
                }
            }
        }
        assertEquals("red pixels outside $allowed, the first at $first", 0, stray)
        // The other way round: the red of each button is found, so that the search can fail at all.
        for ((index, box) in boxes.withIndex()) {
            var red = 0
            for (y in box.top.toInt().coerceAtLeast(0) until box.bottom.toInt().coerceAtMost(image.height)) {
                for (x in box.left.toInt().coerceAtLeast(0) until box.right.toInt().coerceAtMost(image.width)) {
                    if (near(NapDarkColors.error, image[x, y])) red++
                }
            }
            assertTrue("the red of ${allowed[index]} is found", red > 0)
        }
    }

    private fun near(expected: Color, actual: Color): Boolean =
        abs(expected.red - actual.red) < COLOR_TOLERANCE &&
            abs(expected.green - actual.green) < COLOR_TOLERANCE &&
            abs(expected.blue - actual.blue) < COLOR_TOLERANCE

    /** How far the text of the page can scroll. */
    private fun scrollMax(): Float =
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].maxValue()

    /** Android's animations on or off for this test; put back afterwards. */
    private fun animations(on: Boolean) {
        if (scaleBefore == null) scaleBefore = shell("settings get global animator_duration_scale").trim()
        shell("settings put global animator_duration_scale ${if (on) 1 else 0}")
    }

    /**
     * A large font in a low window, and a low window: the buttons need more than half the page and
     * follow the text; "Acknowledge alarm" stays whole at the bottom, and every button can be
     * reached and tapped.
     */
    @Test
    fun inALowWindowTheButtonsFollowTheTextAndAcknowledgingStaysPinned() {
        var look by mutableStateOf(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, fontScale = 2f))
        host.device = READY.copy(notificationsAllowed = false)
        compose.setContent { Sized(look) { Screen() } }
        for (next in listOf(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, fontScale = 2f), Look(LOW_WIDTH_DP, LOW_HEIGHT_DP, fontScale = 1f))) {
            compose.runOnIdle {
                look = next
                host.step = SetupStep.TEST_ALARM
                host.sounding = true
            }
            compose.waitUntil(UI_WAIT_MS) { count("setup_page") == 1 && count("setup_alarm_acknowledge") == 1 }
            assertWhole("setup_alarm_acknowledge", next)
            compose.onNodeWithTag("setup_alarm_acknowledge").performClick()
            compose.runOnIdle { assertTrue("acknowledged in $next", !host.sounding) }

            compose.runOnIdle { host.step = SetupStep.NOTIFICATIONS }
            compose.waitUntil(UI_WAIT_MS) { count("setup_page") == 1 && count("setup_allow") == 1 }
            for (tag in listOf("setup_allow", "setup_skip")) {
                runCatching { compose.onNodeWithTag(tag).performScrollTo() }
                assertWhole(tag, next)
            }
            compose.onNodeWithTag("setup_allow").performClick()
            compose.runOnIdle { assertEquals(StartProblem.NOTIFICATIONS_DENIED, host.asked.lastOrNull()) }
        }
    }

    /** O13: on a usual phone with the usual font, all statements of the safety note stand in view at once. */
    @Test
    fun theSafetyNoteStandsWholeOnAUsualPhone() {
        compose.setContent { Sized(Look(USUAL_WIDTH_DP, USUAL_HEIGHT_DP, fontScale = 1f)) { Screen() } }
        compose.waitUntil(UI_WAIT_MS) { count("safety_note") == 1 }
        val note = bounds("safety_note")
        val understood = bounds("setup_acknowledge")
        assertTrue("the note $note ends above Understood $understood", note.bottom <= understood.top + 1f)
        assertTrue("the note begins on the screen", note.top >= bounds(SCREEN_TAG).top)
    }

    /**
     * Built anew while Android's question is still open, the page does not yet say "refused": that
     * waits for the return to the front that brings the answer. The lifecycle is the test's own, so
     * that the page can be built anew while it is paused.
     */
    @Test
    fun aPageBuiltAnewWhileAndroidAsksWaitsForTheAnswer() {
        host.device = READY.copy(notificationsAllowed = false)
        host.step = SetupStep.NOTIFICATIONS
        val owner = compose.runOnUiThread { Owner().apply { registry.currentState = Lifecycle.State.RESUMED } }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) { Screen() } }
        compose.onNodeWithTag("setup_allow").performClick()
        // Android's question covers the app; meanwhile the page is built anew.
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(UI_WAIT_MS) { count("setup_state") == 1 }
        compose.waitForIdle()
        assertEquals("not refused before the answer", 0, count("setup_without_text"))
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitUntil(UI_WAIT_MS) { count("setup_without_text") == 1 }
        expanded(true)
    }

    /** A lifecycle the test moves itself. */
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /**
     * O12: a test alarm started on the last page and left by "back" is stopped from every other
     * page, by a bar under the step indicator.
     */
    @Test
    fun aTestAlarmLeftByBackIsStoppedFromTheBar() {
        host.step = SetupStep.TEST_ALARM
        show()
        assertEquals(0, count("setup_test_alarm_bar"))
        compose.onNodeWithTag("setup_alarm_start").performClick()
        compose.waitUntil(UI_WAIT_MS) { count("setup_alarm_sounding") == 1 }
        assertEquals("the page has its own button", 0, count("setup_test_alarm_bar"))
        compose.onNodeWithTag("setup_back").performClick()
        compose.waitUntil(UI_WAIT_MS) { count("setup_test_alarm_bar") == 1 }
        assertTrue(bounds("setup_test_alarm_bar").top >= bounds("setup_step_count").bottom - 1f)
        compose.onNodeWithTag("setup_test_alarm_bar_acknowledge").performClick()
        compose.runOnIdle { assertTrue(!host.sounding) }
        compose.waitUntil(UI_WAIT_MS) { count("setup_test_alarm_bar") == 0 }
    }

    /** [tag] whole in the window of [look], not cut by it, and with nothing of it outside. */
    private fun assertWhole(tag: String, look: Look) {
        val screen = bounds(SCREEN_TAG)
        val button = bounds(tag)
        assertTrue(
            "$tag whole in $look: $button in $screen",
            button.top >= screen.top - 1f && button.bottom <= screen.bottom + 1f && button.left >= screen.left - 1f && button.right <= screen.right + 1f,
        )
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    /** The bounds of [tag] in the root, not cut by what it lies in. */
    private fun bounds(tag: String): Rect {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    private fun buttonsInReach() {
        compose.waitUntil(UI_WAIT_MS) { count("setup_graphic") == 0 }
        val screen = compose.onNodeWithTag(SCREEN_TAG).fetchSemanticsNode().boundsInRoot
        for (tag in listOf("setup_allow", "setup_skip")) {
            val bounds = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$tag whole on the screen: $bounds in $screen", bounds.top >= screen.top - 1f && bounds.bottom <= screen.bottom + 1f)
        }
    }

    private fun show(dark: Boolean? = null) {
        compose.setContent { Screen(dark) }
    }

    /** The colours of the app as it chooses them, or explicitly [dark] or light. */
    @Composable
    private fun Colours(dark: Boolean?, content: @Composable () -> Unit) {
        if (dark == null) NapTheme(content) else NapColors(dark, content)
    }

    @Composable
    private fun Screen(dark: Boolean? = null) {
        Colours(dark) {
            Box(Modifier.fillMaxSize().testTag(SCREEN_TAG)) {
                SetupScreen(
                    step = host.step,
                    situation = host.situation,
                    camera = host.camera,
                    settings = host.settings,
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

    private fun resources(tag: String): Resources =
        context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }).resources

    /** [content] in the language [tag]. */
    @Composable
    private fun Localized(tag: String, content: @Composable () -> Unit) {
        val base = LocalContext.current
        val resources = remember(tag) { resources(tag) }
        val localized = remember(base, resources) {
            object : ContextWrapper(base) {
                override fun getResources(): Resources = resources
            }
        }
        CompositionLocalProvider(
            LocalContext provides localized,
            LocalConfiguration provides resources.configuration,
            LocalResources provides resources,
            content = content,
        )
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
        var settings by mutableStateOf(AppSettings())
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
        const val LOW_WIDTH_DP = 400
        const val LOW_HEIGHT_DP = 300
        const val USUAL_WIDTH_DP = 360
        const val USUAL_HEIGHT_DP = 640

        /** The status bar and the bar of the three buttons of a phone. */
        const val BARS_DP = 24 + 48

        /** 480 dpi, as on a phone of 1080 pixels and 360 dp. */
        const val PHONE_DENSITY = 3f

        /** The languages of the app. */
        val LANGUAGES = listOf("de", "en", "es", "fr", "it", "nl", "pl", "pt-BR")

        /** Around the edge of a red button its colour blends into the page. */
        const val RED_EDGE_PX = 3f
        const val COLOR_TOLERANCE = 0.06f

        /** How far apart the room above and below the safety note may be, as a share of the page. */
        const val CENTRED_SHARE = 0.05f

        /** Less than a double tap's time apart. */
        const val DOUBLE_TAP_GAP_MS = 120L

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
