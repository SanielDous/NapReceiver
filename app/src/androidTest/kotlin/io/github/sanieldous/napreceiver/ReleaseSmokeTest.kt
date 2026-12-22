package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * Review T2: the release build of the play variant, as it goes to Google Play, on the emulator
 * against the test camera. It differs from the debug build of all other tests: not debuggable, so
 * every `…ForTests` switch of the app is off and the real paths run (device checks, camera search,
 * locator), and its application id has no `.debug`. Only the job "Release build smoke" of ci.yml
 * runs it (`e2e/release-smoke.gradle`, argument `releaseSmoke`); in every other run it is skipped.
 *
 * The way of a user, and nothing more: a camera entered by hand and checked, monitoring started on
 * the home screen, the test tone arrives, the notification of monitoring is there, stop.
 */
@RunWith(AndroidJUnit4::class)
class ReleaseSmokeTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val cameraUrl: String = arguments.getString("cameraUrl") ?: DEFAULT_CAMERA_URL

    @get:Rule(order = 0)
    val prepared = object : ExternalResource() {
        override fun before() {
            assumeTrue("the release smoke runs only in its own job of ci.yml", arguments.getString("releaseSmoke") == "true")
            val automation = instrumentation.uiAutomation
            automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= ANDROID_17) {
                automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
            }
            context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
            // The guided first start has tests of its own; this one begins on the home screen.
            SetupMarker(context).finished = true
        }
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @After
    fun tearDown() {
        if (MonitorMode.state != WatchdogState.OFF) {
            context.startService(MonitorService.stopIntent(context))
            compose.waitUntil(STOP_WAIT_MS) { MonitorMode.state == WatchdogState.OFF }
        }
    }

    @Test
    fun theReleaseBuildMonitorsTheTestCamera() {
        // It is the build that goes to Google Play, not the one of the other tests.
        assertEquals("not debuggable", 0, context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        assertEquals(APPLICATION_ID, context.packageName)
        assertFalse("no debug suffix in ${BuildConfig.VERSION_NAME}", BuildConfig.VERSION_NAME.endsWith("-debug"))

        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        DiagnosticLog.clear()
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCamera("Test camera", RtspUrl.redacted(cameraUrl), user, password)
        compose.waitUntil(CHECK_WAIT_MS) { compose.hasCameraTag("camera_check_passed") }
        compose.onNodeWithTag("camera_save").inReach().performClick()

        // The real device checks run here: the emulator may answer with a hint before the start.
        waitForTag("home_start")
        compose.onNodeWithTag("home_start").performClick()
        compose.waitUntil(START_WAIT_MS) { MonitorMode.state != WatchdogState.OFF || compose.hasCameraTag("start_check_start") }
        if (MonitorMode.state == WatchdogState.OFF) {
            compose.onNodeWithTag("start_check_start").performClick()
            compose.waitUntil(START_WAIT_MS) { MonitorMode.state != WatchdogState.OFF }
        }
        compose.waitUntil(CONNECT_WAIT_MS) { MonitorMode.state == WatchdogState.CONNECTED }

        // The test tone arrives and keeps arriving.
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        meter.probeHz = TONE_HZ
        compose.waitUntil(TONE_WAIT_MS) { meter.probeDbfs in TONE_LEVEL_DBFS }
        val buffers = meter.totalBuffers
        SystemClock.sleep(LISTEN_MS)
        assertTrue("sound was decoded while listening\n${DiagnosticLog.text()}", meter.totalBuffers > buffers)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse("no alarm", MonitorMode.alarm)
        val notifications = context.getSystemService(NotificationManager::class.java).activeNotifications
        assertTrue("the notification of monitoring is shown", notifications.isNotEmpty())

        compose.onNodeWithTag("home_stop").performClick()
        waitForTag("home_stop_confirm")
        compose.onNodeWithTag("home_stop_confirm").performClick()
        compose.waitUntil(STOP_WAIT_MS) { MonitorMode.state == WatchdogState.OFF }
        waitForTag("home_start")
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(TAG_WAIT_MS) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val APPLICATION_ID = "io.github.sanieldous.napreceiver"
        const val TONE_HZ = 1000.0

        /** ffmpeg's sine source has an amplitude of 1/8, which is -18 dBFS. */
        val TONE_LEVEL_DBFS = -24.0..-12.0
        const val TAG_WAIT_MS = 10_000L
        const val START_WAIT_MS = 15_000L
        const val CONNECT_WAIT_MS = 30_000L
        const val TONE_WAIT_MS = 10_000L
        const val LISTEN_MS = 5_000L
        const val STOP_WAIT_MS = 10_000L
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
