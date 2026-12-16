package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.ui.Accessibility
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #172: the controls of the full screen go by themselves 5 seconds after it opened, without
 * a touch, while monitoring is calm (issue #141), each time, upright and in landscape. A turn to
 * landscape while they are shown does not start their time anew, and a turn while they are gone
 * does not bring them back.
 *
 * On purpose without a Compose test rule. A rule drives Compose with a test clock of its own while
 * it is active, for every window of the process: a `delay` in an effect then waits for that clock,
 * which moves on only frame by frame while Compose has work to do, not with the time that passes.
 * On a calm full screen (a steady picture, a steady level) it hardly moves, and the 5 seconds can
 * take far longer than 15 seconds of real time; that is what the screenshot run of #169 saw. Here
 * the app runs on Android's clock, as on a phone, and the test reads the screen through the
 * semantics of its Compose views and presses buttons the way an accessibility service would.
 */
@RunWith(AndroidJUnit4::class)
class FullScreenControlsE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        // A phone at night has no accessibility service; the test's own connection to Android
        // (UiAutomation, above) counts as one and would keep the controls.
        Accessibility.forTests = false
        MonitorMode.notice = ""
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        // Set back first, also when the activity never started: the next test must not inherit it.
        try {
            if (::scenario.isInitialized) {
                try {
                    scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
                    Cleanup.stopMonitoring(context)
                } finally {
                    scenario.close()
                }
            }
        } finally {
            Accessibility.forTests = null
            Cleanup.clearStores(context)
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    @Test
    fun theControlsGoByThemselvesEachTimeUprightAndInLandscape() {
        DiagnosticLog.clear()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        // Calm: connected, heard, no alarm. Otherwise the controls stay, as they should.
        waitUntil("monitoring is connected and calm", CONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && !MonitorMode.hearingInState
        }
        waitUntil("the first frame is on the screen", FRAME_MS) { FIRST_FRAME_ON_SCREEN in DiagnosticLog.text() }

        repeat(ROUNDS) { round ->
            val opened = openFullScreen()
            assertControlsGoByThemselves("upright, round ${round + 1}", opened)
            leaveFullScreen()
        }

        repeat(ROUNDS) { round ->
            val opened = openFullScreen()
            // Turned well after the opening: a turn that started the 5 seconds anew would keep the
            // controls until at least 5 seconds after it.
            waitUntil("time before the turn", TURN_AFTER_MS + UI_WAIT_MS) { SystemClock.elapsedRealtime() - opened >= TURN_AFTER_MS }
            val turning = SystemClock.elapsedRealtime()
            turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) { width, height -> width > height }
            val gone = assertControlsGoByThemselves("turned to landscape, round ${round + 1}", opened)
            assertTrue(
                "round ${round + 1}: the turn started the time of the controls anew (gone ${gone - turning} ms after it)",
                gone - turning < CONTROLS_MS,
            )
            // Turned back while they are gone: they stay gone.
            turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) { width, height -> width < height }
            val upright = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - upright < STAY_GONE_MS) {
                assertTrue("round ${round + 1}: the controls came back after a turn", count(CONTROLS) == 0)
                SystemClock.sleep(POLL_MS)
            }
            leaveFullScreen()
        }
    }

    /** Opens the full screen with its button and returns when it did, on the clock of the device. */
    private fun openFullScreen(): Long {
        waitUntil("the button of the full screen", UI_WAIT_MS) { count("home_fullscreen") > 0 }
        // Before the click: the controls cannot go earlier than 5 seconds after this.
        val opened = SystemClock.elapsedRealtime()
        onUi { roots -> roots.nodesWithTag("home_fullscreen").first().config[SemanticsActions.OnClick].action?.invoke() }
        waitUntil("the full screen with its controls", UI_WAIT_MS) { count(STATE_LINE) > 0 && count(CONTROLS) > 0 }
        return opened
    }

    private fun leaveFullScreen() {
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitUntil("the full screen has closed", UI_WAIT_MS) { count(STATE_LINE) == 0 }
    }

    /**
     * Not before the 5 seconds, and soon after them, both counted from the click that opened the
     * full screen, with nobody touching anything. Returns when they were seen gone.
     */
    private fun assertControlsGoByThemselves(where: String, opened: Long): Long {
        val latest = opened + CONTROLS_MS + GONE_LATEST_MS
        while (count(CONTROLS) > 0 && SystemClock.elapsedRealtime() < latest) SystemClock.sleep(POLL_MS)
        val gone = SystemClock.elapsedRealtime()
        val after = gone - opened
        assertTrue("$where: the controls still there $after ms after the opening", count(CONTROLS) == 0)
        assertTrue("$where: the controls went after $after ms, before the 5 seconds", after >= CONTROLS_MS)
        assertTrue("$where: still the full screen", count(STATE_LINE) > 0)
        return gone
    }

    /** Turns the activity, which handles the change itself, and waits until its window has turned. */
    private fun turn(orientation: Int, turned: (Int, Int) -> Boolean) {
        scenario.onActivity { it.requestedOrientation = orientation }
        waitUntil("the screen has turned", TURN_MS) {
            var done = false
            scenario.onActivity { activity ->
                val root = activity.window.decorView
                done = turned(root.width, root.height)
            }
            done
        }
    }

    /** How many nodes on the screen have [tag], read on the main thread as an accessibility service would. */
    private fun count(tag: String): Int {
        var found = 0
        onUi { roots -> found = roots.nodesWithTag(tag).size }
        return found
    }

    private fun onUi(block: (List<ViewRootForTest>) -> Unit) {
        scenario.onActivity { activity -> block(composeRoots(activity.window.decorView)) }
    }

    private fun composeRoots(view: View): List<ViewRootForTest> = when (view) {
        is ViewRootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { composeRoots(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun List<ViewRootForTest>.nodesWithTag(tag: String): List<SemanticsNode> =
        flatMap { root -> root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
            .filter { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    /** Waits against the clock of the device; the app runs on its own meanwhile. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError("Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}. Log: ${DiagnosticLog.text()}")
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val FIRST_FRAME_ON_SCREEN = "first video frame on the screen"
        const val CONTROLS = "home_fullscreen_controls"
        const val STATE_LINE = "home_fullscreen_state_line"
        const val ROUNDS = 5

        /** The time of the controls without a touch (issue #141), and room for a slow runner after it. */
        const val CONTROLS_MS = 5_000L
        const val GONE_LATEST_MS = 3_000L
        const val STAY_GONE_MS = 2_000L

        /** How long after the opening the landscape rounds turn the phone. */
        const val TURN_AFTER_MS = 3_000L
        const val CONNECT_MS = 30_000L
        const val FRAME_MS = 20_000L
        const val TURN_MS = 10_000L
        const val UI_WAIT_MS = 10_000L
        const val POLL_MS = 100L
    }
}
