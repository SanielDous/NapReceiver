package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.ContextCompat
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.ui.TouchExploration
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #141 against the test camera: the full screen and the low window (2A) are arrangements of
 * the same home screen, so the picture runs on in the same view and on the same surface when the
 * full screen opens and closes and the phone turns (F8). A new surface would start the decoder
 * anew: the log would get another "first video frame", and the picture would stand until the next
 * key frame. The end of monitoring, an alarm and the test alarm end the full screen of the app.
 */
@RunWith(AndroidJUnit4::class)
class FullScreenE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private lateinit var scenario: ActivityScenario<MainActivity>

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        // O8: these tests begin on the home screen, past the guided first start.
        SetupMarker(context).finished = true
        // The controls of the full screen stay, as with TalkBack: their timing is tested on its own
        // (HomeLayoutUiTest), and the waits here are long.
        TouchExploration.forTests = true
        MonitorMode.notice = ""
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        TouchExploration.forTests = null
        try {
            instrumentation.runOnMainSync {
                MonitorMode.alarmSounding = false
                MonitorMode.testAlarmSounding = false
            }
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            Cleanup.stopMonitoring(context)
        } finally {
            scenario.close()
            Cleanup.clearStores(context)
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * F8, issue #141: into the full screen, turned to landscape and back, out of it with back into
     * the low window and upright again: always the same view, the same texture and the same surface,
     * the picture keeps coming, and no decoder starts anew. The end of monitoring ends the full screen.
     */
    @Test
    fun thePictureRunsOnInTheSameViewThroughTheFullScreenAndTurning() {
        DiagnosticLog.clear()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("monitoring is connected", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the first frame is on the screen", FRAME_MS) { FIRST_FRAME_ON_SCREEN in DiagnosticLog.text() }
        val picture = now()
        picture.assertPlaying("before")
        val decoders = firstFrames()
        save("fullscreen-e2e-before")

        waitForTag("home_fullscreen")
        compose.onNodeWithTag("home_fullscreen").performClick()
        waitForTag("home_fullscreen_state_line")
        picture.assertSameAndPlaying("in the full screen", decoders)
        save("fullscreen-e2e-portrait")

        turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) { width, height -> width > height }
        waitForTag("home_fullscreen_state_line")
        picture.assertSameAndPlaying("in the full screen in landscape", decoders)
        save("fullscreen-e2e-landscape")

        // Back leaves the full screen into the low window: the picture beside the card.
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForTag("home_state_tone")
        waitUntilGone("home_fullscreen_state_line")
        assertTrue("no top bar in landscape", compose.onAllNodesWithTag("home_top_bar").fetchSemanticsNodes().isEmpty())
        picture.assertSameAndPlaying("in landscape", decoders)
        save("fullscreen-e2e-landscape-home")

        turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) { width, height -> width < height }
        waitForTag("home_top_bar")
        picture.assertSameAndPlaying("upright again", decoders)

        // The end of monitoring ends the full screen.
        compose.onNodeWithTag("home_fullscreen").performClick()
        waitForTag("home_fullscreen_state_line")
        Cleanup.stopMonitoring(context)
        waitUntilGone("home_fullscreen_state_line")
        waitForTag("home_state_tone")
    }

    /**
     * Issue #141: an alarm and the test alarm of the app end the full screen; the home screen with
     * "acknowledge alarm" stands there, and stays after the alarm. Set on [MonitorMode] alone, as the
     * navigation tests do.
     */
    @Test
    fun anAlarmAndTheTestAlarmEndTheFullScreenOfTheApp() {
        instrumentation.runOnMainSync { MonitorMode.state = WatchdogState.CONNECTED }
        try {
            for (test in listOf(false, true)) {
                waitForTag("home_fullscreen")
                compose.onNodeWithTag("home_fullscreen").performClick()
                waitForTag("home_fullscreen_state_line")
                instrumentation.runOnMainSync {
                    if (test) MonitorMode.testAlarmSounding = true else MonitorMode.alarmSounding = true
                }
                waitForTag("home_acknowledge")
                assertEquals("no full screen during the alarm", 0, count("home_fullscreen_state_line"))
                save(if (test) "fullscreen-e2e-test-alarm" else "fullscreen-e2e-alarm")
                instrumentation.runOnMainSync {
                    MonitorMode.alarmSounding = false
                    MonitorMode.testAlarmSounding = false
                }
                waitUntilGone("home_acknowledge")
                settle(SETTLE_MS)
                assertEquals("the home screen stays", 0, count("home_fullscreen_state_line"))
                waitForTag("home_state_tone")
            }
        } finally {
            instrumentation.runOnMainSync { MonitorMode.state = WatchdogState.OFF }
        }
    }

    /** The view of the picture as it is now: the player's view, its texture and their surface. */
    private inner class Picture(val view: PlayerView, val texture: TextureView, val surface: SurfaceTexture) {

        /** New frames keep reaching the surface: its time stamp moves on. */
        fun assertPlaying(what: String) {
            val before = timestamp()
            waitUntil("$what: new frames reach the picture", PLAYING_MS) { timestamp() > before }
        }

        /** The same view, texture and surface, still playing, and no decoder started anew. */
        fun assertSameAndPlaying(what: String, decoders: Int) {
            settle(SETTLE_MS)
            val now = now()
            assertSame("$what: the same view of the picture", view, now.view)
            assertSame("$what: the same texture", texture, now.texture)
            assertSame("$what: the same surface", surface, now.surface)
            assertPlaying(what)
            assertEquals("$what: no new decoder: ${DiagnosticLog.text()}", decoders, firstFrames())
            assertEquals("$what: still connected", WatchdogState.CONNECTED, MonitorMode.state)
        }

        private fun timestamp(): Long {
            var stamp = 0L
            scenario.onActivity { stamp = surface.timestamp }
            return stamp
        }
    }

    private fun now(): Picture {
        var found: Picture? = null
        scenario.onActivity { activity ->
            val view = views(activity.window.decorView).filterIsInstance<PlayerView>().single()
            val texture = views(view).filterIsInstance<TextureView>().single()
            found = Picture(view, texture, checkNotNull(texture.surfaceTexture) { "the texture has its surface" })
        }
        return checkNotNull(found)
    }

    private fun views(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    /** How many decoders or outputs have shown their first frame so far. */
    private fun firstFrames(): Int = DiagnosticLog.text().split(FIRST_FRAME).size - 1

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

    private fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun waitForTag(tag: String) {
        // While a system window covers the app for a moment there is no screen to look at.
        compose.waitUntil(UI_WAIT_MS) { count(tag) > 0 }
    }

    private fun waitUntilGone(tag: String) {
        compose.waitUntil(UI_WAIT_MS) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }.getOrDefault(false)
        }
    }

    /** Lets time pass while the screens keep working. */
    private fun settle(ms: Long) {
        runCatching { compose.waitUntil(ms) { false } }
    }

    /**
     * T6: waits against the clock of the device, with a generous limit for slow runners. Between
     * the looks the screens keep working: the rule drives the frames of Compose only while it waits
     * itself, and without them the picture would never get the controller and its surface.
     */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            settle(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}. View: ${describeView()}. Log: ${DiagnosticLog.text()}",
        )
    }

    /** What the picture's view looks like now, for a failure message. */
    private fun describeView(): String {
        var text = "none"
        runCatching {
            scenario.onActivity { activity ->
                text = views(activity.window.decorView).filterIsInstance<PlayerView>().joinToString { view ->
                    val texture = views(view).filterIsInstance<TextureView>().firstOrNull()
                    "player ${view.player != null}, shown ${view.isShown}, ${view.width}x${view.height}, " +
                        "texture ${texture?.isAvailable} ${texture?.width}x${texture?.height}"
                }
            }
        }
        return text
    }

    /** Saves what the screen shows, with the picture of the test camera, next to the results (see HomeLayoutUiTest). */
    private fun save(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        runCatching {
            val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
            val file = File(dir, "$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        }.onFailure { Log.w("FullScreenE2eTest", "picture $name not saved: ${it.javaClass.simpleName}") }
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** What the service writes for each new decoder or output (MonitorService), and for the screen. */
        const val FIRST_FRAME = "first video frame on "
        const val FIRST_FRAME_ON_SCREEN = "first video frame on the screen"
        const val CONNECT_MS = 30_000L
        const val FRAME_MS = 20_000L
        const val PLAYING_MS = 5_000L
        const val TURN_MS = 10_000L
        const val UI_WAIT_MS = 10_000L
        const val SETTLE_MS = 2_000L
        const val POLL_MS = 100L
        const val PNG_QUALITY = 100
    }
}
