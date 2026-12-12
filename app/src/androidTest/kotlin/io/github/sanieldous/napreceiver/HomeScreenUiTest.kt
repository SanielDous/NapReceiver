package io.github.sanieldous.napreceiver

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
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
import io.github.sanieldous.napreceiver.ui.SetupScreen
import io.github.sanieldous.napreceiver.ui.StartCheckDialog
import io.github.sanieldous.napreceiver.ui.StateTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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
        compose.onNodeWithTag("home_title").assertTextEquals(CAMERA_NAME)
        val name = compose.onNodeWithTag("home_title").fetchSemanticsNode().boundsInRoot
        val state = compose.onNodeWithTag("home_state").fetchSemanticsNode().boundsInRoot
        assertTrue("the name stands above the state", name.bottom <= state.top)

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

    /** "Off" does not look like a running monitor, and a warning keeps its warning colour. */
    @Test
    fun monitoringOffIsSetApartFromAConnectedState() {
        var ui by mutableStateOf(MonitorUi())
        var colors = emptyMap<String, Color>()
        compose.setContent {
            colors = mapOf(
                "error" to MaterialTheme.colorScheme.error,
                "normal" to MaterialTheme.colorScheme.onSurface,
                "off" to MaterialTheme.colorScheme.onSurfaceVariant,
            )
            home(ui)
        }
        compose.onNodeWithTag("home_state")
            .assertTextEquals(context.getString(R.string.home_monitoring_off))
            .assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.OFF))
        val off = stateColor()
        assertEquals(colors.getValue("off"), off)

        compose.runOnIdle { ui = connected }
        compose.onNodeWithTag("home_state")
            .assertTextEquals(context.getString(R.string.watchdog_connected))
            .assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.CALM))
        val calm = stateColor()
        assertEquals(colors.getValue("normal"), calm)
        assertNotEquals("off and connected look different", off, calm)

        // Connecting is a running monitor as well, not "off".
        compose.runOnIdle { ui = MonitorUi(state = WatchdogState.CONNECTING, stateText = context.getString(R.string.watchdog_connecting)) }
        compose.onNodeWithTag("home_state").assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.CALM))

        // PR #108: not hearing the camera is said in the state, in the warning colour.
        val muted = context.getString(R.string.watchdog_connected_muted)
        compose.runOnIdle { ui = connected.copy(silent = true, stateText = muted, hearingInState = true) }
        compose.onNodeWithTag("home_state")
            .assertTextEquals(muted)
            .assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.WARNING))
        assertEquals(colors.getValue("error"), stateColor())

        // An alarm that sounds after monitoring has ended (F41) is a warning, not a calm "off".
        compose.runOnIdle { ui = MonitorUi(alarmSounding = true) }
        compose.onNodeWithTag("home_state").assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.WARNING))
        assertEquals(colors.getValue("error"), stateColor())
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
    }

    /** O11: with twice the font size on a phone 320 dp wide the ways to the other screens wrap. */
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
        // Each button keeps its word on one line instead of being squeezed beside the others, and
        // the word fits into its width and the button into the phone.
        val phoneWidth = 320 * context.resources.displayMetrics.density
        for (label in listOf(R.string.action_camera, R.string.action_settings, R.string.action_debug)) {
            val word = context.getString(label)
            val node = compose.onNode(hasText(word), useUnmergedTree = true).fetchSemanticsNode()
            val layout = layout(node)
            assertEquals("$word on one line", 1, layout.lineCount)
            assertTrue("$word fits its width", layout.getLineRight(0) <= layout.size.width + 1f)
            assertTrue("$word stays on the phone", node.boundsInRoot.right <= phoneWidth + 1f)
        }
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
        compose.onNodeWithTag("setup_alarm_volume").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(StartProblem.ALARM_VOLUME_LOW, StartProblem.ALARM_VOLUME_OFF), asked) }
    }

    private fun titleIs(text: Int): Boolean = runCatching {
        compose.onAllNodesWithTag("setup_alarm_volume_title").fetchSemanticsNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") == context.getString(text)
        }
    }.getOrDefault(false)

    private fun textNode(text: Int) = compose.onNode(hasText(context.getString(text)))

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
            onOpenDebug = { },
        )
    }

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    private fun fontSize(node: SemanticsNode): Float = layout(node).layoutInput.style.fontSize.value

    /** The colour the state is drawn in, as laid out. */
    private fun stateColor(): Color = layout(compose.onNodeWithTag("home_state").fetchSemanticsNode()).layoutInput.style.color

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

        /** The setup reads the phone twice a second. */
        const val DEVICE_REFRESH_WAIT_MS = 5_000L
    }
}
