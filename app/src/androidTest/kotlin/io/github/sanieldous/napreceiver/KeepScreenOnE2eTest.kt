package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F7 on the real home screen against the test camera of `e2e/start-camera.sh`: while monitoring
 * runs with a picture, a view of the app keeps the screen on (`View.keepScreenOn`, which Android
 * turns into the flag of the window); after the stop, and with the setting "keep the screen on"
 * off, none does. The rule itself is unit-tested (`PictureInPictureTest`).
 */
@RunWith(AndroidJUnit4::class)
class KeepScreenOnE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            scenario?.close()
            Cleanup.clearStores(context)
            MonitorMode.notice = ""
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    @Test
    fun thePictureKeepsTheScreenOnWhileMonitoringRuns() {
        start(AppSettings())
        waitUntil("the picture is on the screen", UI_MS) { FIRST_FRAME in DiagnosticLog.text() }
        waitUntil("a view keeps the screen on", UI_MS) { keepsScreenOn() }
        Cleanup.stopMonitoring(context)
        waitUntil("no view keeps the screen on after the stop", UI_MS) { !keepsScreenOn() }
    }

    @Test
    fun withTheSettingOffNothingKeepsTheScreenOn() {
        start(AppSettings(keepScreenOnWithVideo = false))
        // Watched while the picture plays, not slept: a view that keeps the screen on fails at once.
        waitUntil("the picture is on the screen", UI_MS) { FIRST_FRAME in DiagnosticLog.text() }
        val end = SystemClock.elapsedRealtime() + WATCH_MS
        while (SystemClock.elapsedRealtime() < end) {
            assertFalse("no view keeps the screen on with the setting off", keepsScreenOn())
            SystemClock.sleep(POLL_MS)
        }
    }

    private fun start(settings: AppSettings) {
        SettingsStore(context).save(settings)
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /** Whether any view of the home screen asks to keep the screen on. */
    private fun keepsScreenOn(): Boolean {
        var found = false
        checkNotNull(scenario).onActivity { activity -> found = anyKeepsScreenOn(activity.window.decorView) }
        return found
    }

    private fun anyKeepsScreenOn(view: View): Boolean =
        (view.keepScreenOn && view.isAttachedToWindow) ||
            (view is ViewGroup && (0 until view.childCount).any { anyKeepsScreenOn(view.getChildAt(it)) })

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError("Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}\n${DiagnosticLog.text()}")
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val CONNECT_MS = 30_000L
        const val UI_MS = 15_000L

        /** Several seconds of a playing picture. */
        const val WATCH_MS = 5_000L
        const val POLL_MS = 100L
        const val FIRST_FRAME = "first video frame on "
    }
}
