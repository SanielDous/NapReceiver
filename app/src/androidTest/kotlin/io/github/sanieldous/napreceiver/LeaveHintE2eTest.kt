package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.audio.Hearing
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.view.LeaveHint
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * F9a, issue #195: leaving the app while monitoring runs asks for the hint that it goes on, in
 * words that are true; a turn, a rebuild of the activity, monitoring that is off, a start that
 * never connected, a page the app opened itself and a locked screen ask for none, and a second
 * leaving within the minute neither. The test reads the hint
 * from the seam of [LeaveNotice], not from the toast that System UI draws. The screen counts as
 * unlocked and on through the seam of the service, as in the tests of the notification picture.
 */
@RunWith(AndroidJUnit4::class)
class LeaveHintE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val hints = CopyOnWriteArrayList<LeaveHint>()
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
        // The hint is about leaving without the small window (F8a, on by default since issue #267);
        // with it, Android could open the window when the activity is stopped behind another one.
        SettingsStore(context).save(AppSettings(pictureInPicture = false))
        MonitorMode.notice = ""
        MonitorService.screenLockedForTests = false
        instrumentation.runOnMainSync {
            LeaveNotice.lastShownMs = null
            LeaveNotice.forTests = { hints.add(it) }
        }
        DiagnosticLog.clear()
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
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
            instrumentation.runOnMainSync {
                LeaveNotice.forTests = null
                LeaveNotice.lastShownMs = null
            }
            MonitorService.screenLockedForTests = null
            Cleanup.clearStores(context)
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    @Test
    fun noHintWhileMonitoringIsOff() {
        leaveAndComeBack()
        assertEquals("monitoring is off: no hint", emptyList<LeaveHint>(), hints.toList())
    }

    @Test
    fun theSoundKeepsPlayingWhenLeftConnectedNotOnATurnOrARebuildNorAgainWithinAMinute() {
        startConnectedAndHeard()

        // A turn: the activity handles it itself and stays in sight.
        turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) { width, height -> width > height }
        turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) { width, height -> width < height }
        // A change Android rebuilds the activity for: it goes out of sight for a moment, no hint.
        scenario.recreate()
        SystemClock.sleep(SETTLE_MS)
        assertEquals("no hint on a turn or a rebuild", emptyList<LeaveHint>(), hints.toList())

        // Leaving the app: the hint, once.
        scenario.moveToState(Lifecycle.State.CREATED)
        waitUntil("the hint", UI_MS) { hints.isNotEmpty() }
        assertEquals(listOf(LeaveHint.SOUND_PLAYS), hints.toList())

        // Back and away again at once: not again within the minute.
        scenario.moveToState(Lifecycle.State.RESUMED)
        leaveAndComeBack()
        assertEquals("no second hint within the minute", listOf(LeaveHint.SOUND_PLAYS), hints.toList())
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
    }

    @Test
    fun mutedSaysSoAndALockedScreenGetsNone() {
        startConnectedAndHeard()
        context.startService(MonitorService.muteIntent(context))
        waitUntil("muted", UI_MS) { MonitorMode.hearing == Hearing.MUTED }

        // The phone locked, or the screen off: nobody would see it.
        MonitorService.screenLockedForTests = true
        leaveAndComeBack()
        assertEquals("no hint on a locked screen", emptyList<LeaveHint>(), hints.toList())
        MonitorService.screenLockedForTests = false

        scenario.moveToState(Lifecycle.State.CREATED)
        waitUntil("the hint", UI_MS) { hints.isNotEmpty() }
        assertEquals("muted: never that the sound plays", listOf(LeaveHint.MUTED), hints.toList())
        scenario.moveToState(Lifecycle.State.RESUMED)
    }

    /**
     * F22a: a start that never connected may end without an alarm (a wrong password, a camera that
     * does not answer); leaving the app then confirms nothing.
     */
    @Test
    fun noHintDuringAStartThatNeverConnected() {
        SilentPort().use { silent ->
            assumeTrue("the emulator answers every connect; no camera that never answers", silent.silent)
            ContextCompat.startForegroundService(context, MonitorService.startIntent(context, silent.route(cameraUrl), ""))
            waitUntil("monitoring is starting", UI_MS) { MonitorMode.state != WatchdogState.OFF }
            scenario.moveToState(Lifecycle.State.CREATED)
            val stateWhenLeft = MonitorMode.state
            SystemClock.sleep(SETTLE_MS)
            assertEquals("still starting when the app was left", false, MonitorMode.connectedOnce)
            assertTrue("monitoring ran when the app was left", stateWhenLeft != WatchdogState.OFF)
            assertEquals("no hint before the first connection", emptyList<LeaveHint>(), hints.toList())
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
    }

    /**
     * The app itself opens a page of Android's settings: no hint. Back in the app and left the
     * usual way, the hint comes.
     */
    @Test
    fun noHintWhenTheAppOpensSettingsButWhenLeftAfterwards() {
        startConnectedAndHeard()
        scenario.onActivity { it.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        waitUntil("the app is out of sight behind the settings", UI_MS) { settledIn(Lifecycle.State.CREATED) }
        SystemClock.sleep(SETTLE_MS)
        assertEquals("no hint when the app opened the settings", emptyList<LeaveHint>(), hints.toList())

        // Back to the app, as its icon would bring it: the settings above it go (singleTask).
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitUntil("the app is in front again", UI_MS) { settledIn(Lifecycle.State.RESUMED) }
        instrumentation.runOnMainSync { LeaveNotice.lastShownMs = null }

        scenario.moveToState(Lifecycle.State.CREATED)
        waitUntil("the hint", UI_MS) { hints.isNotEmpty() }
        assertEquals(listOf(LeaveHint.SOUND_PLAYS), hints.toList())
        scenario.moveToState(Lifecycle.State.RESUMED)
    }

    private fun startConnectedAndHeard() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("monitoring is connected and heard", CONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && MonitorMode.hearing == Hearing.HEARD && !MonitorMode.hearingInState
        }
    }

    /** Out of sight and back, with time for a hint that should not come. */
    private fun leaveAndComeBack() {
        scenario.moveToState(Lifecycle.State.CREATED)
        SystemClock.sleep(SETTLE_MS)
        scenario.moveToState(Lifecycle.State.RESUMED)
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

    /**
     * Whether the activity has come to rest in [state]. While Android moves it, ActivityScenario
     * has no state to give and throws (stage RESTARTED, run 51221659813): not there yet.
     */
    private fun settledIn(state: Lifecycle.State): Boolean = try {
        scenario.state == state
    } catch (_: NullPointerException) {
        false
    }

    /** Waits against the clock of the device; the app runs on its own meanwhile. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, hints $hints. Log: ${DiagnosticLog.text()}",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val CONNECT_MS = 30_000L
        const val TURN_MS = 10_000L
        const val UI_MS = 10_000L
        const val SETTLE_MS = 1_500L
        const val POLL_MS = 100L
    }
}
