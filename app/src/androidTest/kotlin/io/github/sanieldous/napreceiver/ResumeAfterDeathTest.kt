package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.ContextCompat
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
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F41 to F43: monitoring after the death of the app's process, against the test camera of
 * `e2e/start-camera.sh`. The process cannot die under the instrumentation, and Android's own
 * restart of the service cannot be had here. The tests leave behind what a dead run leaves (the
 * marker with an old sign of life, a noted crash) and start the service the way the restart does,
 * with what stands for the missing intent. What they do not prove: that Android really restarts
 * the service, when, and that it lets it go in front from the background.
 */
@RunWith(AndroidJUnit4::class)
class ResumeAfterDeathTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val marker = MonitoringMarker(context)
    private var scenario: ActivityScenario<MainActivity>? = null

    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        clear()
        DeviceChecks.fixedForTests = READY
    }

    @After
    fun tearDown() {
        try {
            if (MonitorMode.state != WatchdogState.OFF) {
                context.startService(MonitorService.stopIntent(context))
                waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
            }
        } finally {
            scenario?.close()
            clear()
            DeviceChecks.fixedForTests = null
        }
    }

    /** A short gap: monitoring of the same camera resumes, connects, says so, and does not alarm. */
    @Test
    fun aShortGapResumesWithoutAlarm() {
        val id = storeCamera()
        val now = SystemClock.elapsedRealtime()
        marker.startRun(id, now - 3_000)
        noteCrash(now - 2_000)
        open()

        restart()
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertFalse("no alarm for a gap shorter than the grace period", MonitorMode.alarmSounding)
        val notice = notice()
        assertEquals(context.getString(R.string.notice_resumed_title), notice.extras.getString(Notification.EXTRA_TITLE))
        val text = notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text, context.getString(R.string.notice_after_error) in text)
        val log = DiagnosticLog.text()
        assertTrue(log, "last crash: IllegalStateException at MonitorService.connect:1450" in log)
        assertTrue("the resume is counted against a loop", marker.record().resumesMs.size == 1)
        assertTrue(marker.wasMonitoring)
        // The sign of life follows the running service.
        val resumedAt = marker.record().heartbeatMs
        waitUntil("a new sign of life", 25_000) { marker.record().heartbeatMs > resumedAt }
    }

    /** A gap longer than detection and grace period: the alarm sounds at once and needs acknowledging. */
    @Test
    fun aLongGapAlarmsAtOnce() {
        val id = storeCamera()
        marker.startRun(id, SystemClock.elapsedRealtime() - 120_000)
        open()

        restart()
        waitUntil("the alarm sounds", 10_000) { MonitorMode.alarmSounding }
        assertEquals(context.getString(R.string.alarm_title_interrupted), MonitorMode.alarmTitle)
        assertEquals(context.getString(R.string.cause_monitoring_interrupted), MonitorMode.causeText)
        val text = notice().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        // About two minutes; a slow runner may need some seconds more to get here.
        assertTrue(text, text in listOf(2, 3).map { context.getString(R.string.notice_resumed_minutes, it) })

        // The camera is back, but nobody listened for two minutes: the alarm goes on.
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        settle(2_000)
        assertTrue(MonitorMode.alarmSounding)
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
    }

    /** The third death within a few minutes: monitoring stays off and the user is told. */
    @Test
    fun repeatedDeathsStopResuming() {
        val id = storeCamera()
        val now = SystemClock.elapsedRealtime()
        marker.startRun(id, now - 90_000)
        marker.resumed(emptyList(), now - 60_000)
        marker.resumed(marker.record().resumesMs, now - 5_000)
        open()

        restart()
        waitUntil("the notice is shown", 10_000) { noticeShown() }
        assertEquals(context.getString(R.string.notice_ended_title), notice().extras.getString(Notification.EXTRA_TITLE))
        settle(3_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertEquals(0, starts())
        // The app says it on the home screen as well when it comes to the front again.
        reopen()
        waitForTag("home_ended_hint")
    }

    /** F42: the marker stands and nothing runs, without any restart: the home screen says so until seen. */
    @Test
    fun aRunThatEndedWithoutRestartIsShownOnTheHomeScreen() {
        val id = storeCamera()
        marker.startRun(id, SystemClock.elapsedRealtime() - 30_000)
        open()

        waitForTag("home_ended_hint")
        assertTrue("the marker stays until the hint is seen", marker.wasMonitoring)
        compose.onNodeWithTag("home_ended_dismiss").performClick()
        waitUntil("the hint is gone", 10_000) {
            compose.onAllNodesWithTag("home_ended_hint").fetchSemanticsNodes().isEmpty()
        }
        assertFalse(marker.wasMonitoring)
        // Seen is seen: a restart of the service now finds nothing to resume.
        restart()
        settle(3_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /** F42: a start takes the hint away. */
    @Test
    fun aStartEndsTheHint() {
        val id = storeCamera()
        marker.startRun(id, SystemClock.elapsedRealtime() - 30_000)
        open()
        waitForTag("home_ended_hint")

        compose.onNodeWithTag("home_start").performClick()
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue(compose.onAllNodesWithTag("home_ended_hint").fetchSemanticsNodes().isEmpty())
        assertFalse(MonitorMode.endedUnexpectedly)
        assertTrue("a new run without resumes", marker.record().resumesMs.isEmpty())
    }

    /** A stop by the user is never an interruption: no resume, no notice, no hint. */
    @Test
    fun aDeliberateStopLeavesNothingToResume() {
        val id = storeCamera()
        open()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, "", cameraId = id))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        compose.onNodeWithTag("home_stop").performClick()
        waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
        DiagnosticLog.clear()

        restart()
        settle(3_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertTrue(DiagnosticLog.text(), "NotRunning" in DiagnosticLog.text())
        assertFalse(noticeShown())
        reopen()
        waitForTag("home_start")
        assertTrue(compose.onAllNodesWithTag("home_ended_hint").fetchSemanticsNodes().isEmpty())
    }

    /** A marker of an earlier start of the phone belongs to the notice after a restart (14.3). */
    @Test
    fun aMarkerOfAnEarlierStartOfThePhoneIsNotResumed() {
        storeCamera()
        // Only the flag, as before this change or after a restart of the phone.
        marker.wasMonitoring = true
        open()
        waitForTag("home_start")
        assertTrue(compose.onAllNodesWithTag("home_ended_hint").fetchSemanticsNodes().isEmpty())
        assertFalse("opening the app takes such a marker away, as before", marker.wasMonitoring)

        marker.wasMonitoring = true
        DiagnosticLog.clear()
        restart()
        settle(3_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertTrue(DiagnosticLog.text(), "OtherBoot" in DiagnosticLog.text())
        assertFalse(noticeShown())
    }

    private fun open() {
        DiagnosticLog.clear()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun reopen() {
        scenario?.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    /** What stands for Android's start of a sticky service after the death of its process. */
    private fun restart() {
        context.startService(
            Intent(context, MonitorService::class.java).setAction(MonitorService.ACTION_RESTARTED_FOR_TESTS),
        )
    }

    /** What the handler of uncaught exceptions leaves behind; the crash itself would end the tests. */
    private fun noteCrash(atMs: Long) {
        context.getSharedPreferences("crash", Context.MODE_PRIVATE).edit()
            .putString("line", "IllegalStateException at MonitorService.connect:1450")
            .putLong("atMs", atMs)
            .putInt("bootCount", marker.bootCount() ?: -1)
            .commit()
    }

    private fun noticeShown(): Boolean = notifications.activeNotifications.any { it.id == Interruption.NOTIFICATION_ID }

    private fun notice(): Notification {
        waitUntil("the notice is shown", 10_000) { noticeShown() }
        return notifications.activeNotifications.first { it.id == Interruption.NOTIFICATION_ID }.notification
    }

    private fun starts(): Int = DiagnosticLog.text().split("start monitoring,").size - 1

    private fun storeCamera(): String {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = "Test camera", mainUrl = RtspUrl.redacted(cameraUrl)),
            credentials = Credentials(user, password),
        )
        store.save(camera)
        store.selectedId = camera.id
        return camera.id
    }

    private fun clear() {
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("crash", Context.MODE_PRIVATE).edit().clear().commit()
        marker.wasMonitoring = false
        notifications.cancelAll()
        MonitorMode.notice = ""
        MonitorMode.endedUnexpectedly = false
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Lets time pass; with the activity open the screens keep working only while the rule waits. */
    private fun settle(ms: Long) {
        if (scenario == null) SystemClock.sleep(ms) else runCatching { compose.waitUntil(ms) { false } }
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            settle(100)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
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
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
