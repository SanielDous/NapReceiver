package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.math.abs

/**
 * Issue #93, decisions of 12.12.2026, on single screens with made-up values: the order of the home
 * screen, and the warning before a start when the alarm volume is low.
 */
@RunWith(AndroidJUnit4::class)
class HomeScreenUiTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createComposeRule()

    /**
     * The state is the largest line and a heading that TalkBack reads first; the name of the camera
     * stands small above it; the sound comes in words, without a number in dBFS.
     */
    @Test
    fun theStateIsTheLargestLineAHeadingAndReadFirst() {
        compose.setContent { home(connected.copy(levelDbfs = -30)) }

        compose.onNodeWithTag("home_state")
            .assertTextEquals(context.getString(R.string.watchdog_connected))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TraversalIndex, -1f))
            // The tone for the tests stays off the line TalkBack announces.
            .assert(SemanticsMatcher.keyNotDefined(HomeStateTone))
        compose.onNodeWithTag("home_title").assertTextEquals(CAMERA_NAME)

        // The order TalkBack goes: by traversal index within each group, then from top to bottom.
        // The state comes first, before the name above it and before the top bar (issue #114).
        val order = readingOrder(compose.onRoot(useUnmergedTree = true).fetchSemanticsNode())
        val state = order.indexOf("home_state")
        assertTrue(order.toString(), state >= 0)
        for (later in listOf("home_title", "home_bar_title", "home_camera", "home_settings", "home_level_label")) {
            assertTrue("$later after the state in $order", order.indexOf(later) > state)
        }
        val nameBounds = compose.onNodeWithTag("home_title").fetchSemanticsNode().boundsInRoot
        val stateBounds = compose.onNodeWithTag("home_state").fetchSemanticsNode().boundsInRoot
        assertTrue("the name stands above the state", nameBounds.bottom <= stateBounds.top)

        // Larger than any other text of the screen, the name, the buttons and the sound included.
        val stateSize = fontSize(compose.onNodeWithTag("home_state").fetchSemanticsNode())
        val others = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .filter { it.config.getOrNull(SemanticsProperties.TestTag) != "home_state" }
        assertTrue("the screen has other texts", others.size > 3)
        others.forEach { node ->
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("")
            assertTrue("\"$text\" is smaller than the state", fontSize(node) < stateSize)
        }

        // The level is there, in words a parent understands at night.
        compose.onNodeWithTag("home_level_label").performScrollTo()
            .assertTextEquals(context.getString(R.string.home_sound_from_camera))
        compose.onNodeWithTag("home_level_bar").assertExists()
        assertTrue(compose.onAllNodesWithText("dBFS", substring = true).fetchSemanticsNodes().isEmpty())
    }

    /**
     * "Off" does not look like a running monitor: its card is the grey surface, its words muted.
     * Issue #114: the card of a running monitor is a neutral surface, a warning the amber warning
     * container. An alarm stands on the red error container, with a border in the full error
     * colour; the full error colour itself is the button that acknowledges it.
     */
    @Test
    fun monitoringOffIsSetApartFromAConnectedState() {
        var ui by mutableStateOf(MonitorUi())
        var colors = emptyMap<String, Color>()
        compose.setContent {
            NapTheme {
                colors = themeColors()
                home(ui)
            }
        }
        compose.onNodeWithTag("home_state").assertTextEquals(context.getString(R.string.home_monitoring_off))
        tone(StateTone.OFF)
        val off = stateColor()
        assertEquals(colors.getValue("off"), off)
        // What is drawn beside the words, at the edge of the card: the grey surface.
        val offPixel = edgePixel()
        assertTrue("off stands on the grey surface, not $offPixel", near(colors.getValue("surface"), offPixel))
        assertFalse("the grey differs from the screen", near(colors.getValue("background"), offPixel))

        compose.runOnIdle { ui = connected }
        compose.onNodeWithTag("home_state").assertTextEquals(context.getString(R.string.watchdog_connected))
        tone(StateTone.CALM)
        val calm = stateColor()
        assertEquals(colors.getValue("normal"), calm)
        assertNotEquals("off and connected look different", off, calm)
        val calmPixel = edgePixel()
        assertTrue("connected stands on the neutral card, not $calmPixel", near(colors.getValue("calm"), calmPixel))
        assertFalse("the card of off differs from that of connected", near(offPixel, calmPixel))

        // Connecting is a running monitor as well, not "off".
        compose.runOnIdle { ui = MonitorUi(state = WatchdogState.CONNECTING, stateText = context.getString(R.string.watchdog_connecting)) }
        tone(StateTone.CALM)
        // F22a: a start whose first attempt failed is still "connecting" until its grace period
        // ends, calm. F22c: so is a change of mode.
        val cause = context.getString(R.string.cause_no_audio)
        compose.runOnIdle {
            ui = MonitorUi(
                state = WatchdogState.INTERRUPTED,
                starting = true,
                stateText = context.getString(R.string.watchdog_connecting),
                stateCause = cause,
            )
        }
        tone(StateTone.CALM)
        assertEquals(colors.getValue("normal"), stateColor())
        // The state is the large line; the cause follows below it, smaller.
        compose.onNodeWithTag("home_state").assertTextEquals(context.getString(R.string.watchdog_connecting))
        compose.onNodeWithTag("home_state_detail").assertTextEquals(cause)
        // O11: TalkBack hears the cause with the state, once: the line below is not read on its own.
        compose.onNodeWithTag("home_state").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf(context.getString(R.string.watchdog_connecting) + ". " + cause),
            ),
        )
        compose.onNodeWithTag("home_state").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        compose.onNodeWithTag("home_state_detail").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
        compose.onNodeWithTag("home_state_detail").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        assertTrue(
            "the cause is smaller than the state",
            fontSize(compose.onNodeWithTag("home_state_detail").fetchSemanticsNode()) <
                fontSize(compose.onNodeWithTag("home_state").fetchSemanticsNode()),
        )
        compose.runOnIdle {
            ui = MonitorUi(state = WatchdogState.CONNECTING, stateText = context.getString(R.string.watchdog_switching_background))
        }
        tone(StateTone.CALM)
        // The same outage after a connection is a warning.
        compose.runOnIdle { ui = MonitorUi(state = WatchdogState.INTERRUPTED, stateText = context.getString(R.string.card_interrupted), stateCause = "x") }
        tone(StateTone.WARNING)
        assertEquals(colors.getValue("onWarning"), stateColor())
        // The cause below the state is drawn in the colour of the state, on the same card.
        compose.onNodeWithTag("home_state").assertTextEquals(context.getString(R.string.card_interrupted))
        assertEquals(colors.getValue("onWarning"), textColor("home_state_detail"))
        assertTrue("an outage stands on the warning container", near(colors.getValue("warning"), edgePixel()))

        // PR #108: not hearing the camera is said in the state, in the warning colour.
        val muted = context.getString(R.string.watchdog_connected_muted)
        compose.runOnIdle { ui = connected.copy(silent = true, stateText = muted, hearingInState = true) }
        compose.onNodeWithTag("home_state").assertTextEquals(muted)
        tone(StateTone.WARNING)
        assertEquals(colors.getValue("onWarning"), stateColor())

        // An alarm that sounds after monitoring has ended (F41) is a warning, not a calm "off", and
        // as every alarm its card is red, with a border in the full error colour, unlike an outage.
        compose.runOnIdle { ui = MonitorUi(alarmSounding = true) }
        tone(StateTone.WARNING)
        assertEquals(colors.getValue("onAlarm"), stateColor())
        // In the middle of the border, 3 dp wide, whatever the density of the emulator.
        val border = with(compose.density) { (ALARM_BORDER_DP / 2).dp.roundToPx() }
        assertTrue("an alarm has the border of the error colour", near(colors.getValue("error"), edgePixel(border)))
        assertTrue("an alarm stands on the error container", near(colors.getValue("alarm"), edgePixel(insideBorder())))
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
        // F41: it is acknowledged first; a start would end it unacknowledged.
        compose.onNodeWithTag("home_start").assertIsNotEnabled()

        // O12: a test alarm is acknowledged with the same button, but it is no alarm: "off" stays
        // calm, and nothing else gives way to it.
        compose.runOnIdle { ui = MonitorUi(testAlarmSounding = true) }
        tone(StateTone.OFF)
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
        compose.onNodeWithTag("home_start").assertIsEnabled()
        compose.onNodeWithTag("home_settings").assertIsEnabled()

        // Monitoring ended by itself (F42), or a start failed: "off" is a warning until dismissed,
        // without the grey surface, also when the hint that says why is out of view.
        compose.runOnIdle { ui = MonitorUi(endedUnexpectedly = true) }
        compose.onNodeWithTag("home_state").assertTextEquals(context.getString(R.string.home_monitoring_off))
        tone(StateTone.WARNING)
        assertEquals(colors.getValue("onWarning"), stateColor())
        assertTrue("no grey surface", near(colors.getValue("warning"), edgePixel()))
        compose.runOnIdle { ui = MonitorUi(notice = "The camera rejects the user name or password.", noticeStartFailed = true) }
        tone(StateTone.WARNING)
        assertEquals(colors.getValue("onWarning"), stateColor())
        // A notice that only informs, left from before a stop, leaves "off" as it is.
        compose.runOnIdle { ui = MonitorUi(notice = context.getString(R.string.notice_back_text, "42 s")) }
        tone(StateTone.OFF)
        assertEquals(colors.getValue("off"), stateColor())
        compose.runOnIdle { ui = MonitorUi() }
        tone(StateTone.OFF)
        assertEquals(colors.getValue("off"), stateColor())
        compose.onNodeWithTag("home_start").assertIsEnabled()
    }

    /**
     * O11, issue #114: with twice the font size on a phone 320 dp wide the name in the top bar
     * stays whole on one line and the symbols for the camera and the settings stay on the phone,
     * each 48 dp to tap.
     */
    @Test
    fun aLargeFontOnANarrowPhoneKeepsEveryLineWhole() {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                Box(Modifier.width(320.dp)) { home(MonitorUi()) }
            }
        }
        compose.onNodeWithTag("home_state").assertIsDisplayed()
        compose.onNodeWithTag("home_start").assertIsDisplayed()
        assertTopBarFits(320 * context.resources.displayMetrics.density)
    }

    /**
     * O11 in German, whose words are longer: with twice the font size on a phone 320 dp wide and
     * 640 dp high every button keeps its word on one line, the state stays whole, and it stands
     * above the buttons at the bottom instead of behind them.
     */
    @Test
    fun inGermanALargeFontOnASmallPhoneKeepsTheStateInView() {
        val german = Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) }
        val germanResources = context.createConfigurationContext(german).resources
        compose.setContent {
            val base = LocalContext.current
            val germanContext = remember(base) {
                object : ContextWrapper(base) {
                    override fun getResources(): Resources = germanResources
                }
            }
            val density = LocalDensity.current.density
            CompositionLocalProvider(
                LocalContext provides germanContext,
                LocalConfiguration provides german,
                LocalResources provides germanResources,
                LocalDensity provides Density(density, fontScale = 2f),
            ) {
                Box(Modifier.size(SMALL_WIDTH_DP.dp, SMALL_HEIGHT_DP.dp)) { home(MonitorUi()) }
            }
        }
        compose.onNodeWithTag("home_state").assertTextEquals(germanResources.getString(R.string.home_monitoring_off))
        val pixels = context.resources.displayMetrics.density
        val phoneWidth = SMALL_WIDTH_DP * pixels
        val phoneHeight = SMALL_HEIGHT_DP * pixels
        assertTopBarFits(phoneWidth)
        // The symbols carry the German names for TalkBack.
        compose.onNodeWithTag("home_settings").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(germanResources.getString(R.string.action_settings))),
        )
        val stateNode = compose.onNodeWithTag("home_state").fetchSemanticsNode()
        val stateLayout = layout(stateNode)
        for (line in 0 until stateLayout.lineCount) {
            assertTrue("line $line of the state fits its width", stateLayout.getLineRight(line) <= stateLayout.size.width + 1f)
        }
        assertTrue("the state is drawn whole", stateLayout.getLineBottom(stateLayout.lineCount - 1) <= stateLayout.size.height + 1f)
        val state = stateNode.boundsInRoot
        val start = compose.onNodeWithTag("home_start").fetchSemanticsNode().boundsInRoot
        assertTrue("the state stands on the phone", state.top >= 0f && state.right <= phoneWidth + 1f)
        assertTrue("the state stands above the start button, $state and $start", state.bottom <= start.top)
        assertTrue("the start button stands on the phone", start.bottom <= phoneHeight + 1f)
        compose.onNodeWithTag("home_start").assertIsDisplayed()
    }

    /** The check before a start warns when the alarm volume is low, and offers to turn it up. */
    @Test
    fun theCheckBeforeAStartWarnsThatTheAlarmVolumeIsLow() {
        val problems = StartChecks.problems(READY.copy(alarmVolumePercent = 30), AppSettings())
        assertEquals(listOf(StartProblem.ALARM_VOLUME_LOW), problems)
        val fixed = mutableListOf<StartProblem>()
        var started = false
        compose.setContent {
            StartCheckDialog(problems = problems, onFix = { fixed += it }, onStart = { started = true }, onCancel = { })
        }
        textNode(R.string.start_problem_alarm_volume_low_title).assertIsDisplayed()
        textNode(R.string.start_problem_alarm_volume_low_text).assertIsDisplayed()
        // "Turn up" changes the alarm volume of the phone for good, and the dialog says so.
        compose.onNodeWithTag("start_check_raise_note").assertTextEquals(context.getString(R.string.start_problem_alarm_volume_raise_note))
        // Not the stronger words for a volume at zero.
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.start_problem_alarm_volume_title)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("start_check_fix_ALARM_VOLUME_LOW")
            .assertTextEquals(context.getString(R.string.action_raise_volume))
            .performClick()
        compose.onNodeWithTag("start_check_start").performClick()
        compose.runOnIdle {
            assertEquals(listOf(StartProblem.ALARM_VOLUME_LOW), fixed)
            assertTrue("the start is not blocked", started)
        }
        // With the alarm always at full volume the app raises it for every alarm: nothing to say.
        val maximum = AppSettings(alarmVolume = AlarmVolume.ALWAYS_MAXIMUM)
        assertEquals(emptyList<StartProblem>(), StartChecks.problems(READY.copy(alarmVolumePercent = 30), maximum))
    }

    /**
     * At zero with the alarm always at full volume, the warning stays, and it says the truth: the
     * phone only vibrates if it refuses to raise the volume.
     */
    @Test
    fun atZeroWithFullVolumeTheCheckSaysWhenThePhoneOnlyVibrates() {
        val maximum = AppSettings(alarmVolume = AlarmVolume.ALWAYS_MAXIMUM)
        val problems = StartChecks.problems(READY.copy(alarmVolumePercent = 0), maximum)
        assertEquals(listOf(StartProblem.ALARM_VOLUME_OFF), problems)
        var alwaysMaximum by mutableStateOf(true)
        compose.setContent {
            StartCheckDialog(problems = problems, onFix = { }, onStart = { }, onCancel = { }, alarmAlwaysMaximum = alwaysMaximum)
        }
        textNode(R.string.start_problem_alarm_volume_title).assertIsDisplayed()
        compose.onNodeWithTag("start_check_text_ALARM_VOLUME_OFF")
            .assertTextEquals(context.getString(R.string.start_problem_alarm_volume_maximum_text))
        compose.onNodeWithTag("start_check_raise_note").assertExists()
        // Without the setting the phone only vibrates, and the words say that.
        compose.runOnIdle { alwaysMaximum = false }
        compose.onNodeWithTag("start_check_text_ALARM_VOLUME_OFF")
            .assertTextEquals(context.getString(R.string.start_problem_alarm_volume_text))
    }

    /**
     * On a phone that does not let apps change the volume, nothing can raise the alarm: full volume
     * is no way out, and the warning offers no "turn up" but says why.
     */
    @Test
    fun onAPhoneWithAFixedVolumeTheCheckOffersNoWayOut() {
        val maximum = AppSettings(alarmVolume = AlarmVolume.ALWAYS_MAXIMUM)
        val problems = StartChecks.problems(READY.copy(alarmVolumePercent = 30, volumeFixed = true), maximum)
        assertEquals(listOf(StartProblem.ALARM_VOLUME_FIXED), problems)
        compose.setContent {
            StartCheckDialog(problems = problems, onFix = { }, onStart = { }, onCancel = { }, alarmAlwaysMaximum = true)
        }
        textNode(R.string.start_problem_alarm_volume_fixed_title).assertIsDisplayed()
        compose.onNodeWithTag("start_check_text_ALARM_VOLUME_FIXED")
            .assertTextEquals(context.getString(R.string.start_problem_alarm_volume_fixed_text))
        assertTrue(compose.onAllNodesWithTag("start_check_fix_ALARM_VOLUME_FIXED").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("start_check_raise_note").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.action_raise_volume)).fetchSemanticsNodes().isEmpty())
    }

    /** Switched off, the warning about a low alarm volume stays away; at zero it still comes. */
    @Test
    fun theWarningAboutALowAlarmVolumeCanBeSwitchedOff() {
        val quiet = AppSettings(warnOnLowAlarmVolume = false)
        assertEquals(emptyList<StartProblem>(), StartChecks.problems(READY.copy(alarmVolumePercent = 30), quiet))
        assertEquals(listOf(StartProblem.ALARM_VOLUME_OFF), StartChecks.problems(READY.copy(alarmVolumePercent = 0), quiet))
    }

    /**
     * The step of the test alarm in the setup says the same: low, unless the alarm always plays at
     * full volume; at zero the stronger words, whatever the setting.
     */
    @Test
    fun theTestAlarmStepWarnsThatTheAlarmVolumeIsLow() {
        var state by mutableStateOf(READY.copy(alarmVolumePercent = 30))
        var settings by mutableStateOf(AppSettings())
        val asked = mutableListOf<StartProblem>()
        compose.setContent {
            SetupScreen(
                step = SetupStep.TEST_ALARM,
                situation = SetupSituation(localNetworkPermission = false),
                camera = null,
                settings = settings,
                monitoring = false,
                deviceState = { state },
                onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onFixStartProblem = { asked += it },
                onOpenCamera = { },
                onNext = { },
                onBack = null,
            )
        }
        compose.waitUntil(DEVICE_REFRESH_WAIT_MS) { titleIs(R.string.start_problem_alarm_volume_low_title) }
        textNode(R.string.start_problem_alarm_volume_low_text).assertExists()
        compose.onNodeWithTag("setup_alarm_volume_note").performScrollTo()
            .assertTextEquals(context.getString(R.string.start_problem_alarm_volume_raise_note))
        compose.onNodeWithTag("setup_alarm_volume").performScrollTo()
            .assertTextEquals(context.getString(R.string.action_raise_volume))
            .performClick()
        compose.runOnIdle { assertEquals(listOf(StartProblem.ALARM_VOLUME_LOW), asked) }

        // Always at full volume: the line goes.
        compose.runOnIdle { settings = AppSettings(alarmVolume = AlarmVolume.ALWAYS_MAXIMUM) }
        compose.waitUntil(DEVICE_REFRESH_WAIT_MS) {
            compose.onAllNodesWithTag("setup_alarm_volume_title").fetchSemanticsNodes().isEmpty()
        }

        // At zero the stronger words come back, also with the setting.
        compose.runOnIdle { state = READY.copy(alarmVolumePercent = 0) }
        compose.waitUntil(DEVICE_REFRESH_WAIT_MS) { titleIs(R.string.start_problem_alarm_volume_title) }
        compose.onNodeWithTag("setup_alarm_volume_text")
            .assertTextEquals(context.getString(R.string.start_problem_alarm_volume_maximum_text))
        compose.onNodeWithTag("setup_alarm_volume").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(StartProblem.ALARM_VOLUME_LOW, StartProblem.ALARM_VOLUME_OFF), asked) }

        // A phone that keeps its volume fixed: the same words as the check, and no button.
        compose.runOnIdle { state = READY.copy(alarmVolumePercent = 30, volumeFixed = true) }
        compose.waitUntil(DEVICE_REFRESH_WAIT_MS) { titleIs(R.string.start_problem_alarm_volume_fixed_title) }
        assertTrue(compose.onAllNodesWithTag("setup_alarm_volume").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("setup_alarm_volume_note").fetchSemanticsNodes().isEmpty())

        // Issue #261, review of #284 (S1): a mode that silences alarms makes Android report the
        // alarm volume as zero. The step names the mode instead, with its way out, and no "turn up".
        compose.runOnIdle { state = READY.copy(alarmVolumePercent = 0, alarmsSilencedByDnd = true) }
        compose.waitUntil(DEVICE_REFRESH_WAIT_MS) { titleIs(R.string.start_problem_dnd_title) }
        compose.onNodeWithTag("setup_alarm_volume_text")
            .assertTextEquals(context.getString(R.string.start_problem_dnd_text))
        assertTrue(compose.onAllNodesWithTag("setup_alarm_volume").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("setup_open_dnd").performScrollTo()
            .assertTextEquals(context.getString(R.string.action_open_setting))
            .performClick()
        compose.runOnIdle {
            assertEquals(StartProblem.ALARMS_SILENCED_BY_DND, asked.last())
        }
    }

    /**
     * The name of the app in the top bar stands on one line, whole, and the two symbols stand
     * beside it on the phone, each at least 48 dp to tap.
     */
    private fun assertTopBarFits(phoneWidth: Float) {
        val title = compose.onNodeWithTag("home_bar_title").fetchSemanticsNode()
        val titleLayout = layout(title)
        assertEquals("the name on one line", 1, titleLayout.lineCount)
        assertFalse("the name is not cut off", titleLayout.isLineEllipsized(0))
        assertTrue("the name fits its width", titleLayout.getLineRight(0) <= titleLayout.size.width + 1f)
        for (tag in listOf("home_camera", "home_settings")) {
            // The symbol is drawn 40 dp large; the area that takes a tap is 48 dp.
            val node = compose.onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertTouchWidthIsEqualTo(48.dp)
                .assertTouchHeightIsEqualTo(48.dp)
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue("$tag stays on the phone: $bounds", bounds.left >= 0f && bounds.right <= phoneWidth + 1f)
            assertTrue("$tag stands beside the name", bounds.left >= title.boundsInRoot.right - 1f)
        }
    }

    private fun titleIs(text: Int): Boolean = runCatching {
        compose.onAllNodesWithTag("setup_alarm_volume_title").fetchSemanticsNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") == context.getString(text)
        }
    }.getOrDefault(false)

    private fun textNode(text: Int) = compose.onNode(hasText(context.getString(text)))

    /**
     * Issue #114: red belongs to the alarm alone. The card of an outage is amber and that of an
     * alarm red, and they differ at a glance; no other state of the card, a test alarm included,
     * has a red surface, red words or a red border.
     */
    @Test
    fun onlyTheAlarmIsRed() {
        var ui by mutableStateOf(MonitorUi())
        var colors = emptyMap<String, Color>()
        compose.setContent {
            NapTheme {
                colors = themeColors()
                home(ui)
            }
        }
        val border = with(compose.density) { (ALARM_BORDER_DP / 2).dp.roundToPx() }
        val interrupted = MonitorUi(state = WatchdogState.INTERRUPTED, stateText = context.getString(R.string.card_interrupted), stateCause = "x")
        val notAlarms = mapOf(
            "off" to MonitorUi(),
            "connected" to connected,
            "connecting" to MonitorUi(state = WatchdogState.CONNECTING, stateText = context.getString(R.string.watchdog_connecting)),
            "interrupted" to interrupted,
            "muted" to connected.copy(silent = true, stateText = context.getString(R.string.watchdog_connected_muted), hearingInState = true),
            "volume zero" to connected.copy(
                volumeZero = true,
                stateText = context.getString(R.string.watchdog_connected_volume_zero),
                hearingInState = true,
            ),
            "ended by itself" to MonitorUi(endedUnexpectedly = true),
            "start failed" to MonitorUi(notice = "The camera rejects the user name or password.", noticeStartFailed = true),
            "test alarm" to MonitorUi(testAlarmSounding = true),
        )
        notAlarms.forEach { (name, state) ->
            compose.runOnIdle { ui = state }
            compose.waitForIdle()
            val card = edgePixel(insideBorder())
            val edge = edgePixel(border)
            listOf("error", "alarm").forEach { red ->
                assertFalse("$name: the card is not $red", near(colors.getValue(red), card))
                assertFalse("$name: no $red border", near(colors.getValue(red), edge))
            }
            assertNotEquals("$name: the words are not those of an alarm", colors.getValue("onAlarm"), stateColor())
            assertNotEquals("$name: the words are not red", colors.getValue("error"), stateColor())
            // The hints under the card that say why "off" warns are amber, not red.
            listOf("home_ended_hint", "home_notice").forEach { tag ->
                if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()) {
                    val color = textColor(tag)
                    assertNotEquals("$name: $tag is not red", colors.getValue("error"), color)
                    assertEquals("$name: $tag is in the warning colour", colors.getValue("warningText"), color)
                }
            }
        }
        // Both hints were looked at.
        compose.runOnIdle { ui = MonitorUi(endedUnexpectedly = true) }
        assertEquals(colors.getValue("warningText"), textColor("home_ended_hint"))
        compose.runOnIdle { ui = MonitorUi(notice = "The camera rejects the user name or password.", noticeStartFailed = true) }
        assertEquals(colors.getValue("warningText"), textColor("home_notice"))

        compose.runOnIdle { ui = interrupted }
        compose.waitForIdle()
        val outage = edgePixel(insideBorder())
        assertTrue("an outage is amber", near(colors.getValue("warning"), outage))
        compose.runOnIdle { ui = interrupted.copy(alarm = true, stateText = context.getString(R.string.card_alarm), stateCause = "x") }
        tone(StateTone.WARNING)
        val alarm = edgePixel(insideBorder())
        assertTrue("an alarm is red", near(colors.getValue("alarm"), alarm))
        // During an alarm the cause stays as legible as the state: the same colour on the red card.
        assertEquals(colors.getValue("onAlarm"), stateColor())
        assertEquals(colors.getValue("onAlarm"), textColor("home_state_detail"))
        assertFalse("an outage and an alarm have different cards", near(outage, alarm))
        assertNotEquals(colors.getValue("onWarning"), colors.getValue("onAlarm"))
    }

    @Composable
    private fun themeColors() = mapOf(
        "error" to MaterialTheme.colorScheme.error,
        "alarm" to MaterialTheme.colorScheme.errorContainer,
        "onAlarm" to MaterialTheme.colorScheme.onErrorContainer,
        "warning" to NapTheme.extended.warningContainer,
        "onWarning" to NapTheme.extended.onWarningContainer,
        "warningText" to NapTheme.extended.warning,
        "normal" to MaterialTheme.colorScheme.onSurface,
        "calm" to MaterialTheme.colorScheme.surfaceContainer,
        "off" to MaterialTheme.colorScheme.onSurfaceVariant,
        "surface" to MaterialTheme.colorScheme.surfaceVariant,
        "background" to MaterialTheme.colorScheme.background,
    )

    /** Pixels from the edge of the card to a point clear of the border of an alarm. */
    private fun insideBorder(): Int = with(compose.density) { (ALARM_BORDER_DP + 4).dp.roundToPx() }

    private fun tone(expected: StateTone) {
        compose.onNodeWithTag("home_state_tone").assert(SemanticsMatcher.expectValue(HomeStateTone, expected))
    }

    /** A pixel at the right edge of the state card, halfway down: the colour of the card. */
    private fun edgePixel(fromEdge: Int = EDGE_PX): Color {
        val image = compose.onNodeWithTag("home_state_tone").captureToImage().toPixelMap()
        return image[image.width - 1 - fromEdge, image.height / 2]
    }

    private fun near(expected: Color, actual: Color): Boolean =
        abs(expected.red - actual.red) < COLOR_TOLERANCE &&
            abs(expected.green - actual.green) < COLOR_TOLERANCE &&
            abs(expected.blue - actual.blue) < COLOR_TOLERANCE

    /**
     * The tags in the order TalkBack reads them, as Compose sorts them: within each node, its
     * children by traversal index, then from top to bottom and left to right.
     */
    private fun readingOrder(node: SemanticsNode): List<String> {
        val own = listOfNotNull(node.config.getOrNull(SemanticsProperties.TestTag))
        val children = node.children.sortedWith(
            compareBy<SemanticsNode>(
                { it.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f },
                { it.boundsInRoot.top },
                { it.boundsInRoot.left },
            ),
        )
        return own + children.flatMap(::readingOrder)
    }

    @Composable
    private fun home(ui: MonitorUi) {
        HomeScreen(
            controller = null,
            camera = camera,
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
        )
    }

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    private fun fontSize(node: SemanticsNode): Float = layout(node).layoutInput.style.fontSize.value

    /** The colour the state is drawn in, as laid out. */
    private fun stateColor(): Color = textColor("home_state")

    /** The colour the text with [tag] is drawn in, as laid out. */
    private fun textColor(tag: String): Color = layout(compose.onNodeWithTag(tag).fetchSemanticsNode()).layoutInput.style.color

    /** Connected and heard, as the service writes it. */
    private val connected = MonitorUi(
        state = WatchdogState.CONNECTED,
        stateText = context.getString(R.string.watchdog_connected),
        noiseHint = context.getString(R.string.home_call_noise_on),
    )

    private val camera = Camera(
        id = "home-test",
        settings = CameraSettings(name = CAMERA_NAME, mainUrl = "rtsp://192.0.2.10:554/stream1"),
        // The credentials of the test camera of `e2e/start-camera.sh`, at a documentation address.
        credentials = Credentials("tester", "secret"),
    )

    private companion object {
        const val CAMERA_NAME = "Nursery"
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

        const val SMALL_WIDTH_DP = 320
        const val SMALL_HEIGHT_DP = 640
        const val EDGE_PX = 3

        /** The border of the card of an alarm, in dp. */
        const val ALARM_BORDER_DP = 3f
        const val COLOR_TOLERANCE = 0.02f

        /** The setup reads the phone twice a second. */
        const val DEVICE_REFRESH_WAIT_MS = 5_000L
    }
}
