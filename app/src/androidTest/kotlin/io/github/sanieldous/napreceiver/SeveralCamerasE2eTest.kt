package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #250, F1a, F22a, N4: two cameras against the test camera of `e2e/start-camera.sh`. The
 * camera chosen on the state card is the one monitoring starts, and a failed start names the
 * camera in its notification only: quietly, and never in the log.
 */
@RunWith(AndroidJUnit4::class)
class SeveralCamerasE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val aacCameraUrl: String =
        InstrumentationRegistry.getArguments().getString("aacCameraUrl") ?: (cameraUrl.substringBeforeLast('/') + "/aac")
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        DeviceChecks.fixedForTests = READY
        notifications.cancelAll()
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            if (MonitorMode.state != WatchdogState.OFF) {
                Cleanup.stopMonitoring(context)
                waitUntil("monitoring is off", OFF_MS) { MonitorMode.state == WatchdogState.OFF }
            }
            scenario?.close()
        } finally {
            Cleanup.clearStores(context)
            DeviceChecks.fixedForTests = null
            notifications.cancelAll()
            MonitorMode.notice = ""
        }
        // After the activity is gone: a bound controller keeps the service alive.
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** Decision 1: chosen with monitoring off, the second camera is the one the run uses. */
    @Test
    fun theChosenCameraIsTheOneMonitoringStarts() {
        val nursery = store("Kinderzimmer", cameraUrl)
        val grandma = store("Bei Oma", aacCameraUrl)
        CameraStore(context).selectedId = nursery.id
        open()

        choose(grandma)
        start()
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertEquals("the run is of the chosen camera", grandma.id, MonitoringMarker(context).cameraId)
        // The test camera's AAC path: the stream of the second camera plays, not that of the first.
        waitUntil("the AAC stream plays", CONNECT_MS) { "audio/mp4a-latm" in DiagnosticLog.text() }
        assertNoNames(DiagnosticLog.text())
        // Decision 1: while it runs, there is nothing to choose.
        // The screens read the service every 250 ms, so the name stops being a button a moment later.
        waitUntilGone("home_choose_camera")
    }

    /** Decision 3: a failed start names the camera in its notification; no tone, nothing in the log. */
    @Test
    fun aFailedStartNamesTheCameraQuietly() {
        val nursery = store("Kinderzimmer", cameraUrl)
        val grandma = store("Bei Oma", cameraUrl, password = "wrong")
        CameraStore(context).selectedId = nursery.id
        open()

        choose(grandma)
        start()
        waitUntil("the app reports the failed start", FAIL_MS) { MonitorMode.notice.isNotEmpty() }
        val cause = context.getString(R.string.cause_authentication_failed)
        // In the app the notice stays as it was: the state card names the camera above it.
        assertEquals(context.getString(R.string.notice_start_failed_title) + ": " + cause, MonitorMode.notice)
        waitUntil("the notification is posted", UI_MS) { startFailure() != null }
        val notice = checkNotNull(startFailure())
        assertEquals(
            context.getString(R.string.notice_start_failed_text_camera, "Bei Oma", cause),
            notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )

        val deadline = SystemClock.elapsedRealtime() + QUIET_CHECK_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            assertFalse(
                "no tone on the alarm stream",
                audio.activePlaybackConfigurations.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM },
            )
            SystemClock.sleep(POLL_MS)
        }
        val log = DiagnosticLog.text()
        assertTrue(log, "monitoring did not start, cause AUTHENTICATION_FAILED" in log)
        assertFalse(log, "vibrating" in log)
        assertNoNames(log)
    }

    private fun assertNoNames(log: String) {
        assertFalse("N4: no camera name in the log", "Kinderzimmer" in log)
        assertFalse("N4: no camera name in the log", "Bei Oma" in log)
    }

    private fun choose(camera: Camera) {
        waitForTag("home_choose_camera")
        compose.onNodeWithTag("home_choose_camera").performClick()
        waitForTag("home_choose_${camera.id}")
        compose.onNodeWithTag("home_choose_${camera.id}").performClick()
        waitUntil("the camera is chosen", UI_MS) { CameraStore(context).selectedId == camera.id }
        waitUntilGone("home_camera_chooser")
    }

    private fun start() {
        waitForTag("home_start")
        compose.onNodeWithTag("home_start").performClick()
    }

    private fun store(name: String, url: String, password: String? = null): Camera {
        val (user, secret) = checkNotNull(RtspUrl.credentialsIn(url)) { "the test camera has credentials" }
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = name, mainUrl = RtspUrl.redacted(url)),
            credentials = Credentials(user, password ?: secret),
        )
        store.save(camera)
        return camera
    }

    private fun startFailure(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_START_FAILURE }?.notification

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun waitForTag(tag: String) {
        compose.waitUntil(UI_MS) { count(tag) > 0 }
    }

    private fun waitUntilGone(tag: String) {
        compose.waitUntil(UI_MS) { count(tag) == 0 }
    }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError("timed out waiting until $what; log:\n" + DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"))
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val NOTIFICATION_START_FAILURE = 3
        const val UI_MS = 15_000L
        const val CONNECT_MS = 30_000L
        const val FAIL_MS = 20_000L
        const val OFF_MS = 10_000L
        const val POLL_MS = 100L
        const val QUIET_CHECK_MS = 3_000L
        const val LOG_LINES = 40
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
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
