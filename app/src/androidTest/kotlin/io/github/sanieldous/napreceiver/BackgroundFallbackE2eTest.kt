package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F18b, scenario 12b of section 13.3: a background stream of its own that the camera does not
 * know gives way to the main stream, without an alarm; a failure that is not the stream's own does
 * not. The test camera's path "empty" plays the dead stream: nobody publishes to it, so the server
 * answers DESCRIBE with 404, as a camera does for a profile it no longer has.
 */
@RunWith(AndroidJUnit4::class)
class BackgroundFallbackE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val deadUrl: String = cameraUrl.substringBeforeLast('/') + "/empty"

    /** A working stream other than the main one: the same tone as AAC, without a picture. */
    private val aacUrl: String =
        InstrumentationRegistry.getArguments().getString("aacCameraUrl") ?: (cameraUrl.substringBeforeLast('/') + "/aac")
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        // The default settings: a grace period of 30 s, a detection time of 5 s.
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        MonitorService.backgroundDelayForTestsMs = BACKGROUND_DELAY_MS
    }

    @After
    fun tearDown() {
        MonitorService.noHomeNetworkForTests = false
        MonitorService.backgroundDelayForTestsMs = null
        try {
            instrumentation.runOnMainSync { MonitorMode.set(true) }
            Cleanup.stopMonitoring(context)
        } finally {
            scenario.close()
            Cleanup.clearStores(context)
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The screen is locked, the app changes to the background stream, and the camera does not know
     * it. The app goes back to the main stream at once and stays there, without an alarm: the
     * notification and the home screen say so quietly, and the log has one line without addresses.
     * Opening and leaving the app again changes nothing: both modes use the main stream now.
     */
    @Test
    fun aDeadBackgroundStreamGivesWayToTheMainStream() {
        start(cameraUrl, deadUrl)
        DiagnosticLog.clear()
        val lockedAt = SystemClock.elapsedRealtime()
        instrumentation.runOnMainSync { MonitorMode.set(false) }

        waitUntil("the background stream failed and the main stream is back", FALLBACK_MS) {
            "background stream failed (stream_refused), the main stream is used for the rest of this run" in DiagnosticLog.text() &&
                MonitorMode.state == WatchdogState.CONNECTED &&
                "mode change to the background stream:" in DiagnosticLog.text()
        }
        val log = DiagnosticLog.text()
        assertTrue("the next attempt went to the main stream: $log", "the next attempt goes to the main stream" in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        // The line of the fallback names no address and no credentials.
        val line = log.lines().single { "background stream failed" in it }
        assertFalse(line, "rtsp" in line || "tester" in line || "secret" in line || "10.0.2.2" in line)

        // Quietly: the line below the state and the home screen say it, with no alarm.
        val short = context.getString(R.string.notification_stream_fallback)
        waitUntil("the notification says the main stream runs", UI_MS) { short in ongoingText() }
        assertEquals(context.getString(R.string.home_stream_fallback), MonitorMode.streamText)

        // Monitoring goes on without an alarm, past the grace period of the change.
        while (SystemClock.elapsedRealtime() - lockedAt < GRACE_MS + WATCH_MARGIN_MS) {
            assertNotEquals("no alarm: ${DiagnosticLog.text()}", WatchdogState.ALARM, MonitorMode.state)
            SystemClock.sleep(POLL_MS)
        }
        assertEquals(DiagnosticLog.text(), WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)

        // Both modes use the main stream for the rest of the run: no change of mode any more.
        DiagnosticLog.clear()
        instrumentation.runOnMainSync { MonitorMode.set(true) }
        SystemClock.sleep(BACKGROUND_DELAY_MS)
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        SystemClock.sleep(BACKGROUND_DELAY_MS + SETTLE_MS)
        val after = DiagnosticLog.text()
        assertFalse("no change of mode: $after", "mode change" in after)
        assertFalse("the background stream is not tried again: $after", "player error" in after)
        assertEquals(after, WatchdogState.CONNECTED, MonitorMode.state)
        assertTrue("still said: ${ongoingText()}", short in ongoingText())
    }

    /**
     * A change to the background stream while the app has no way to the camera (N4a) fails as
     * "no Wi-Fi" on both streams alike: no fallback. Once the way is back, the attempt goes to the
     * background stream, which works.
     */
    @Test
    fun aFailureOfTheWayDoesNotFallBack() {
        start(cameraUrl, aacUrl)
        DiagnosticLog.clear()
        MonitorService.noHomeNetworkForTests = true
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        waitUntil("the change found no way, more than once", NO_WAY_MS) {
            MonitorMode.state == WatchdogState.INTERRUPTED && "reconnect attempt 2 " in DiagnosticLog.text()
        }
        val noWayLog = DiagnosticLog.text()
        assertEquals(noWayLog, context.getString(R.string.cause_network_lost), MonitorMode.causeText)
        assertFalse("no fallback: $noWayLog", "background stream failed" in noWayLog)
        assertFalse(noWayLog, "the next attempt goes to the main stream" in noWayLog)

        MonitorService.noHomeNetworkForTests = false
        waitUntil("the background stream connects", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val log = DiagnosticLog.text()
        assertTrue("the background stream plays, with AAC: $log", "audio/mp4a-latm" in log)
        assertFalse("no fallback: $log", "background stream failed" in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertEquals("", MonitorMode.streamText)
        assertFalse(ongoingText(), context.getString(R.string.notification_stream_fallback) in ongoingText())
    }

    private fun start(main: String, background: String) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, main, background))
        waitUntil("state is CONNECTED", START_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /** The text of the ongoing notification of the service (its id 1). */
    private fun ongoingText(): String =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ONGOING }
            ?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\"\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val NOTIFICATION_ONGOING = 1

        /** The change to the background stream follows this long after the app left the screen. */
        const val BACKGROUND_DELAY_MS = 1_000L
        const val START_MS = 30_000L

        /** Change, refusal and the main stream's first sound, well within the grace period of 30 s. */
        const val FALLBACK_MS = 25_000L
        const val GRACE_MS = 30_000L
        const val WATCH_MARGIN_MS = 5_000L
        const val SETTLE_MS = 3_000L
        const val NO_WAY_MS = 20_000L
        const val RECONNECT_MS = 30_000L
        const val UI_MS = 10_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
