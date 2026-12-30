package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import io.github.sanieldous.napreceiver.playback.NotificationGroups
import io.github.sanieldous.napreceiver.playback.RestartingNotice
import io.github.sanieldous.napreceiver.playback.StartedActivities
import io.github.sanieldous.napreceiver.playback.WedgedProcess
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #316 (decision of 23.12.2026): playback wedged in the process. The app sees a stop of the
 * player that its playback thread does not carry out for 10 seconds, ends its process and resumes
 * monitoring through the path after the death of the process (F41), bounded by its loop.
 *
 * The wedge is the test hook that makes the playback thread stand still (as Android's decoder layer
 * did in runs 51382166548 and 51365071996): the outage comes first (issue #312), then the stop of
 * the next attempt waits behind the thread. The process cannot die under the instrumentation: the
 * service ends as if it had died ([MonitorService.processEndForTests]) and the test starts it the
 * way Android's restart does, as [ResumeAfterDeathTest] does. While monitoring is off nothing is
 * resumed (S1 of the review of PR #367). What this does not prove: that a
 * real `Process.killProcess` is followed by Android's restart of the sticky service, and how soon
 * (device test, spec section 9).
 */
@RunWith(AndroidJUnit4::class)
class WedgedPlaybackE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val marker = MonitoringMarker(context)
    private var scenario: ActivityScenario<MainActivity>? = null

    /** How often the service ended its process (as the tests let it). */
    private val ends = AtomicInteger()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        context.getSharedPreferences("crash", Context.MODE_PRIVATE).edit().clear().commit()
        SetupMarker(context).finished = true
        DeviceChecks.fixedForTests = READY
        notifications.cancelAll()
        MonitorMode.notice = ""
        MonitorMode.endedUnexpectedly = false
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        // The hook of the end goes last: without it a wedge would end the process of the tests.
        MonitorService.playbackThreadHangsForTests = false
        try {
            // The alarm that says monitoring ended has no monitoring to stop.
            if (MonitorMode.alarmSounding && MonitorMode.state == WatchdogState.OFF) {
                context.startService(MonitorService.acknowledgeIntent(context))
                waitUntil("the alarm is acknowledged", UI_MS) { !MonitorMode.alarmSounding }
            }
            Cleanup.stopMonitoring(context)
        } finally {
            scenario?.close()
            Cleanup.clearStores(context)
            context.getSharedPreferences("crash", Context.MODE_PRIVATE).edit().clear().commit()
            notifications.cancelAll()
            MonitorMode.notice = ""
            MonitorMode.endedUnexpectedly = false
            DeviceChecks.fixedForTests = null
            MonitorService.refuseForegroundForTests = false
        }
        Cleanup.waitUntilServiceIsGone(context)
        instrumentation.runOnMainSync { WedgedProcess.forget() }
        MonitorService.processEndForTests = null
    }

    /**
     * A wedge once. The outage comes and its alarm sounds on time in the wedged process; while it
     * sounds the app does not end its process. Acknowledged, it ends it exactly once; the resumed
     * run keeps the clock of that outage, so its alarm sounds again at once (F41), and the camera,
     * which is there, comes back: the alarm ends, the notice says the gap and "after an error".
     */
    @Test
    fun aWedgedPlaybackRestartsOnceAfterTheAlarmAndMonitoringGoesOn() {
        SettingsStore(context).save(AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5))
        startAndLeave()
        MonitorService.processEndForTests = {
            ends.incrementAndGet()
            // A new process has a playback thread of its own: the wedge stays behind.
            MonitorService.playbackThreadHangsForTests = false
        }
        val wedgedAt = SystemClock.elapsedRealtime()
        MonitorService.playbackThreadHangsForTests = true
        waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        // F41: the outage and its clock, as the marker keeps them for the next process.
        waitUntil("the outage is kept in the marker", UI_MS) { marker.record().outage != null }
        val outage = checkNotNull(marker.record().outage)
        // The alarm comes when it is due, in the wedged process, not later.
        waitUntil("the alarm sounds", GRACE_MS + TICKS_MS) { MonitorMode.alarmSounding }
        assertTrue(
            "the alarm after detection time and grace period, not later: ${SystemClock.elapsedRealtime() - wedgedAt} ms",
            SystemClock.elapsedRealtime() - wedgedAt <= DETECTION_MS + GRACE_MS + TICKS_MS,
        )
        waitUntil("the wedge is seen", WEDGE_MS) { "playback wedged: a stop of the player not carried out for" in DiagnosticLog.text() }
        // While the alarm sounds the process stays, however long the playback is wedged.
        settle(SOUNDING_MS)
        assertEquals("no end of the process while the alarm sounds", 0, ends.get())
        assertTrue("the alarm still sounds", MonitorMode.alarmSounding)

        val acknowledgedAt = SystemClock.elapsedRealtime()
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the app ends its process", UI_MS) { ends.get() == 1 }
        val log = DiagnosticLog.text()
        assertTrue(log, "the app ends its process to resume monitoring in a new one" in log)
        Log.i(TAG, "the process ended ${SystemClock.elapsedRealtime() - acknowledgedAt} ms after the acknowledgement")
        // What the death leaves for the next process: the run and the outage with its clock.
        assertTrue(marker.wasMonitoring)
        // M1 of the review: the one trace on the screen should Android not start the service again.
        waitUntil("the notice that monitoring restarts", UI_MS) { restartingNotice() != null }
        Cleanup.waitUntilServiceIsGone(context)
        val restarting = checkNotNull(restartingNotice()) { "the notice stands after the service is gone" }.notification
        assertEquals(context.getString(R.string.notice_restarting_title), restarting.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("a channel without a sound", NotificationChannels.NOTICES, restarting.channelId)
        assertEquals("no notification of the service itself", 0, restarting.flags and Notification.FLAG_FOREGROUND_SERVICE)
        assertEquals("in the group of the notices", NotificationGroups.NOTICES, restarting.group)
        AppGroups.assertSummaryStandsWithTheNotices(notifications)
        val kept = checkNotNull(marker.record().outage)
        assertEquals(outage.outageSinceMs, kept.outageSinceMs)
        assertEquals(outage.interruptedSinceMs, kept.interruptedSinceMs)

        restartAsAndroidDoes()
        assertTrue(DiagnosticLog.text(), "started again by Android after the process ended: Resume, last crash: PlaybackWedged" in DiagnosticLog.text())
        waitUntil("the resumed service takes the notice away", UI_MS) { restartingNotice() == null }
        // The outage keeps its clock: its grace period is over, so its alarm sounds again at once,
        // an ordinary one about that outage, not the one of the interruption.
        waitUntil("the alarm sounds again", UI_MS) { MonitorMode.alarmSounding }
        assertEquals(context.getString(R.string.alarm_title), MonitorMode.alarmTitle)
        assertFalse(MonitorMode.alarmOfInterruption)
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the alarm ends with the return", UI_MS) { !MonitorMode.alarmSounding }
        val text = notice().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text, context.getString(R.string.notice_after_error) in text)
        assertEquals("counted against the loop as a crash", 1, marker.record().crashesInRow)

        // Monitoring goes on, and nothing ends the process again.
        settle(WEDGED_AFTER_MS + TICKS_MS)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertEquals("exactly one end of the process", 1, ends.get())
    }

    /**
     * A wedge that every new process finds again: bounded by the loop of F41. Each time the alarm
     * sounds, and only its acknowledgement lets the process end. After the third end in a row the
     * service does not resume; the alarm "monitoring ended" sounds and the notification
     * "monitoring ended unexpectedly" stands.
     */
    @Test
    fun aWedgeThatStaysEndsInTheAlarmThatMonitoringEnded() {
        SettingsStore(context).save(AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5))
        startAndLeave()
        MonitorService.processEndForTests = { ends.incrementAndGet() }
        MonitorService.playbackThreadHangsForTests = true
        for (end in 1..MAX_CRASHES_IN_ROW) {
            waitUntil("the alarm before end $end", RESUMED_WEDGE_MS) { MonitorMode.alarmSounding }
            assertEquals("no end while the alarm sounds", end - 1, ends.get())
            waitUntil("the wedge before end $end", RESUMED_WEDGE_MS) {
                "playback wedged: a stop of the player not carried out for" in DiagnosticLog.text().substringAfterLast(LAST_DECISION)
            }
            context.startService(MonitorService.acknowledgeIntent(context))
            waitUntil("end $end of the process", UI_MS) { ends.get() == end }
            restartAsAndroidDoes()
        }
        waitUntil("the alarm that monitoring ended", UI_MS) { MonitorMode.alarmSounding }
        assertEquals(context.getString(R.string.alarm_title_ended), MonitorMode.alarmTitle)
        assertEquals(context.getString(R.string.cause_ended_repeated), MonitorMode.causeText)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertTrue(DiagnosticLog.text(), "started again by Android after the process ended: GiveUp" in DiagnosticLog.text())
        assertEquals(context.getString(R.string.notice_ended_title), notice().extras.getString(Notification.EXTRA_TITLE))
        assertEquals(MAX_CRASHES_IN_ROW, marker.record().crashesInRow)
        // Nothing runs that could end the process once more.
        settle(WEDGED_AFTER_MS + TICKS_MS)
        assertEquals("bounded: no further end", MAX_CRASHES_IN_ROW, ends.get())
        assertTrue(MonitorMode.alarmSounding)
        Log.i(TAG, "a wedge that stays: ${ends.get()} ends, then the alarm that monitoring ended")
    }

    /**
     * S1 of the review: the wedge is there before the first connection. The start fails without an
     * alarm (F22a) and says what to do; the process stays while the app is in front, ends once the
     * app is left, resumes nothing, and the next start (in a new process) works.
     */
    @Test
    fun aStartInAWedgedProcessFailsAndTheProcessEndsOnceTheAppIsLeft() {
        SettingsStore(context).save(AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5))
        endWithoutTheHang()
        MonitorService.playbackThreadHangsForTests = true
        val id = storeCamera()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, "", cameraId = id))
        waitUntil("the start failed", START_FAILS_MS) {
            assertFalse("F22a: no alarm for a start that failed", MonitorMode.alarm || MonitorMode.alarmSounding)
            MonitorMode.noticeStartFailed
        }
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        // The start may fail just before the wedge is certain; what it says is then replaced. The
        // whole sentence, title and what to do, with nothing of the camera in between.
        val told = context.getString(R.string.notice_start_failed_title) + ": " + context.getString(R.string.start_failed_wedged)
        waitUntil("the failed start says what to do", WEDGED_AFTER_MS + TICKS_MS) { MonitorMode.notice == told }
        settle(IN_FRONT_MS)
        assertEquals("no end of the process in front of the user", 0, ends.get())

        val activity = leaveApp()
        waitUntil("the process ends once the app is left", LEFT_MS) { ends.get() == 1 }
        assertTrue(DiagnosticLog.text(), "the app ends its process while nothing is monitored" in DiagnosticLog.text())
        assertFalse("nothing to resume", marker.wasMonitoring)
        assertTrue("no restart is announced", restartingNotice() == null)
        val said = notifications.activeNotifications.map { it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty() }
        val reason = context.getString(R.string.cause_playback_wedged)
        assertTrue("F22a: what the failed start said outlives the process: $said", said.any { reason in it })
        assertTrue("outside the app a tap is right, not to leave it: $said", said.none { context.getString(R.string.start_failed_wedged) in it })

        // The new process: a service and a playback thread of its own, no hang.
        instrumentation.runOnMainSync { activity.finish() }
        Cleanup.waitUntilServiceIsGone(context)
        startAndLeave()
        assertEquals(1, ends.get())
    }

    /** S1: the user stops monitoring while the playback is wedged, before the alarm: no alarm, and the same end. */
    @Test
    fun aStopWhileThePlaybackIsWedgedEndsTheProcessOnceTheAppIsLeft() {
        // The default grace period: the stop comes before the alarm.
        SettingsStore(context).save(AppSettings(detectionTimeSeconds = 3))
        endWithoutTheHang()
        startAndLeave()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorService.playbackThreadHangsForTests = true
        waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        context.startService(MonitorService.stopIntent(context))
        waitUntil("monitoring is off", UI_MS) { MonitorMode.state == WatchdogState.OFF }
        waitUntil("the wedge is seen after the stop", WEDGED_AFTER_MS + TICKS_MS) {
            "playback wedged while monitoring is off" in DiagnosticLog.text()
        }
        settle(IN_FRONT_MS)
        assertEquals("no end of the process in front of the user", 0, ends.get())
        val activity = leaveApp()
        waitUntil("the process ends once the app is left", LEFT_MS) { ends.get() == 1 }
        assertFalse(MonitorMode.alarm || MonitorMode.alarmSounding)
        assertFalse("nothing to resume", marker.wasMonitoring)
        assertTrue("no restart is announced", restartingNotice() == null)
        instrumentation.runOnMainSync { activity.finish() }
    }

    /**
     * Leaves the app as Home does and waits until its activity is stopped, not gone. Without
     * `moveToState` and `close` of the scenario: one of them took 47 s here (CI run 52658889430).
     * The test finishes the activity itself.
     */
    private fun leaveApp(): Activity {
        var activity: Activity? = null
        checkNotNull(scenario).onActivity {
            activity = it
            it.moveTaskToBack(true)
        }
        scenario = null
        waitUntil("the app is left", UI_MS) {
            var started = 1
            instrumentation.runOnMainSync { started = StartedActivities.count }
            started == 0
        }
        return checkNotNull(activity)
    }

    /** Counts the end of the process; the hang ends with it, as the thread of a dead process does. */
    private fun endWithoutTheHang() {
        MonitorService.processEndForTests = {
            ends.incrementAndGet()
            MonitorService.playbackThreadHangsForTests = false
        }
    }

    private fun restartingNotice() = notifications.activeNotifications.firstOrNull { it.id == RestartingNotice.NOTIFICATION_ID }

    /** Starts monitoring of the stored camera from the app and leaves the app, so that only the service holds the run. */
    private fun startAndLeave() {
        val id = storeCamera()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, "", cameraId = id))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue(marker.wasMonitoring)
        scenario?.close()
        scenario = null
    }

    /**
     * Issue #370: Android does not let the restarted service go in front, so the notice that
     * monitoring ended rings by itself. It must be the app's first post: the notice of the restart
     * goes only after it, so that the summary the dead process left is taken over, not taken away
     * and posted again in front of the ring.
     */
    @Test
    fun aRefusedRestartRingsUnderTheSummaryThatStands() {
        val id = storeCamera()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        marker.startRun(id, SystemClock.elapsedRealtime() - 2_000)
        RestartingNotice.post(context)
        waitUntil("the notice of the restart stands under the summary", UI_MS) {
            restartingNotice() != null && AppGroups.summary(notifications) != null
        }
        val summaryPosted = checkNotNull(AppGroups.summary(notifications)).postTime

        MonitorService.refuseForegroundForTests = true
        context.startService(Intent(context, MonitorService::class.java).setAction(MonitorService.ACTION_RESTARTED_FOR_TESTS))
        assertTrue("the notice rings", notice().flags and Notification.FLAG_INSISTENT != 0)
        waitUntil("the notice of the restart goes", UI_MS) { restartingNotice() == null }
        // Longer than the looks after a post: whatever they do to the summary is done.
        settle(NotificationGroups.FRESH_MS + TICKS_MS)
        assertEquals("the summary is the one that stood, not posted again", summaryPosted, AppGroups.summary(notifications)?.postTime)
        assertTrue("the notice still rings", notice().flags and Notification.FLAG_INSISTENT != 0)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /**
     * What stands for Android's start of the sticky service after the death of its process: the
     * service that ended is gone, the app is opened and the service is started without a command.
     */
    private fun restartAsAndroidDoes() {
        Cleanup.waitUntilServiceIsGone(context)
        scenario?.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        context.startService(Intent(context, MonitorService::class.java).setAction(MonitorService.ACTION_RESTARTED_FOR_TESTS))
        waitUntil("the service decided", UI_MS) { "started again by Android after the process ended" in DiagnosticLog.text().substringAfterLast(LAST_END) }
        // The app is left again: the next end of the service is not held up by its binding.
        waitUntil("the service runs or rings", UI_MS) { MonitorMode.state != WatchdogState.OFF || MonitorMode.alarmSounding }
        scenario?.close()
        scenario = null
    }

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

    private fun notice(): Notification {
        waitUntil("the notice is shown", UI_MS) { notifications.activeNotifications.any { it.id == Interruption.NOTIFICATION_ID } }
        return notifications.activeNotifications.first { it.id == Interruption.NOTIFICATION_ID }.notification
    }

    private fun settle(ms: Long) = SystemClock.sleep(ms)

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\", ends ${ends.get()}\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val TAG = "WedgedPlaybackE2eTest"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val DETECTION_MS = 3_000L

        /** PlaybackWedge.WEDGED_AFTER_MS. */
        const val WEDGED_AFTER_MS = 10_000L

        /** ResumePolicy.MAX_CRASHES_IN_ROW: each end is noted as a crash. */
        const val MAX_CRASHES_IN_ROW = 3

        /** The line of the process's end; the decision of the restart after it is the one that counts. */
        const val LAST_END = "the app ends its process"

        /** The line of the decision after a restart; what the resumed run logs comes after it. */
        const val LAST_DECISION = "started again by Android after the process ended"
        const val GRACE_MS = 10_000L

        /** How long the test watches that the process stays while the alarm sounds. */
        const val SOUNDING_MS = 5_000L

        /** Ticks, the late probe of the playback thread and the time to publish the state. */
        const val TICKS_MS = 8_000L

        /** The first attempt after the outage (its wait included), and the 10 s its stop waits. */
        const val WEDGE_MS = 45_000L

        /** A start that never connects: detection time, grace period, and the time to give up. */
        const val START_FAILS_MS = 60_000L

        /** Two checks a second apart after the app was left, and room for a slow runner. */
        const val LEFT_MS = 6_000L

        /** How long the test watches that the process stays while the app is in front. */
        const val IN_FRONT_MS = 4_000L

        /** A resumed run: its start, the outage or its first attempt, and the 10 s its stop waits. */
        const val RESUMED_WEDGE_MS = 60_000L
        const val CONNECT_MS = 30_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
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
