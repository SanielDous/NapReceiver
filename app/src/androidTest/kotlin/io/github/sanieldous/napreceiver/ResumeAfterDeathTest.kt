package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.resume.GapLength
import io.github.sanieldous.napreceiver.core.resume.ResumePolicy
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.EarlierOutage
import io.github.sanieldous.napreceiver.core.watchdog.OutageCause
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.CrashNote
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        // Some tests post first thing.
        Cleanup.waitUntilRemovalsEnd(context)
        // O8: these tests begin on the home screen, past the guided first start.
        SetupMarker(context).finished = true
        DeviceChecks.fixedForTests = READY
    }

    @After
    fun tearDown() {
        try {
            // An alarm that says monitoring ended has no monitoring to stop.
            if (MonitorMode.alarmSounding && MonitorMode.state == WatchdogState.OFF) {
                context.startService(MonitorService.acknowledgeIntent(context))
                waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
            }
            if (MonitorMode.state != WatchdogState.OFF) {
                context.startService(MonitorService.stopIntent(context))
                waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
            }
        } finally {
            scenario?.close()
            clear()
            DeviceChecks.fixedForTests = null
            MonitorService.refuseForegroundForTests = false
        }
        // Issue #183: the next class may start the service in its first second; it must not reach
        // the instance that is still being destroyed.
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** A short gap: monitoring of the same camera resumes, connects, says so once connected, and does not alarm. */
    @Test
    fun aShortGapResumesWithoutAlarm() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        // Written right before the restart, so that a slow runner cannot stretch the gap.
        val now = SystemClock.elapsedRealtime()
        marker.startRun(id, now - 3_000)
        noteCrash(now - 2_000)
        // A "connection is back" the dead process left behind.
        notifications.notify(
            MonitorService.NOTIFICATION_BACK,
            Notification.Builder(context, NotificationChannels.NOTICES)
                .setSmallIcon(R.drawable.ic_stat_monitor)
                .setContentTitle(context.getString(R.string.notice_back_title))
                .build(),
        )
        waitUntil("the old notice stands", 5_000) { notifications.activeNotifications.any { it.id == MonitorService.NOTIFICATION_BACK } }

        restart()
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertFalse(
            "the old notice does not stand beside the resumed run",
            notifications.activeNotifications.any { it.id == MonitorService.NOTIFICATION_BACK },
        )
        assertFalse("no alarm for a gap shorter than the grace period", MonitorMode.alarmSounding)
        val notice = notice()
        assertEquals(context.getString(R.string.notice_resumed_title), notice.extras.getString(Notification.EXTRA_TITLE))
        val text = notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text, context.getString(R.string.notice_after_error) in text)
        // Also in the app, for when notifications are not allowed.
        assertEquals(text, MonitorMode.notice)
        val log = DiagnosticLog.text()
        assertTrue(log, "last crash: IllegalStateException at MonitorService.connect:1450" in log)
        assertEquals("the death is counted against a loop", 1, marker.record().crashesInRow)
        assertTrue(marker.wasMonitoring)
        // The sign of life follows the running service, every few seconds.
        val resumedAt = marker.record().heartbeatMs
        waitUntil("a new sign of life", 15_000) { marker.record().heartbeatMs > resumedAt }
    }

    /** A gap longer than detection and grace period: the alarm sounds at once, keeps its reason, needs acknowledging. */
    @Test
    fun aLongGapAlarmsAtOnce() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        val signOfLife = signOfLifeAgo(LONG_GAP_MS)
        marker.startRun(id, signOfLife)

        val restartedAt = SystemClock.elapsedRealtime()
        restart()
        // F11: no "stop" beside the alarm, though the service went in front a moment before with a
        // notification that had one. The service takes the button away at once, before it posts the
        // alarm notification (issue #275: the removal never waits for the pace). But Android does
        // not promise to show them in that order: a notification posted with startForeground goes
        // through the activity manager's own handler, so the older one with "stop" can land after
        // the one without. The service writes the latter once more after half a second, which puts
        // it right. So the button may show for up to a second beside the alarm, and never after.
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (true) {
            val active = notifications.activeNotifications
            if (active.any { it.id == NOTIFICATION_ALARM }) {
                assertTrue("the ongoing notification stands beside the alarm", active.any { it.id == NOTIFICATION_ONGOING })
                break
            }
            assertTrue("the alarm notification comes", SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(ALARM_POLL_MS)
        }
        SystemClock.sleep(BUTTON_GONE_MS)
        val watchUntil = SystemClock.elapsedRealtime() + NO_BUTTON_WATCH_MS
        while (SystemClock.elapsedRealtime() < watchUntil) {
            val ongoing = notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ONGOING }?.notification
            assertTrue("the ongoing notification stands beside the alarm", ongoing != null)
            assertTrue(
                "no button beside the alarm: ${ongoing?.actions?.map { it.title }}",
                ongoing?.actions.isNullOrEmpty(),
            )
            SystemClock.sleep(ALARM_POLL_MS)
        }
        waitUntil("the alarm sounds", 10_000) { MonitorMode.alarmSounding }
        // The tone itself, on the alarm stream, not only the flag of the app.
        waitUntil("the alarm tone is audible: ${Phone.alarmAudibleProblem()}", 10_000) { Phone.alarmAudibleProblem().isEmpty() }
        assertEquals(context.getString(R.string.alarm_title_interrupted), MonitorMode.alarmTitle)
        assertEquals(context.getString(R.string.resume_alarm_cause), MonitorMode.causeText)
        assertTrue(MonitorMode.alarmOfInterruption)
        // Nothing says "runs again" before it is true: the notice comes with the connection.
        if (noticeShown()) assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        // The camera is back, but nobody listened for three minutes: the alarm and its reason stay.
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        settle(2_000)
        assertTrue(MonitorMode.alarmSounding)
        assertEquals(context.getString(R.string.watchdog_connected_resume_alarm), MonitorMode.watchdogText)
        assertEquals(context.getString(R.string.resume_alarm_cause), MonitorMode.causeText)
        val text = notice().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        // Taken once the notice is there: the service publishes the state a moment before it reads
        // its clock for the gap.
        val connectedBy = SystemClock.elapsedRealtime()
        // Counted from the latest possible death, 6 s after the last sign of life, to the connection,
        // which came between the restart and the moment the test saw the notice: about 3 min.
        val latestDeath = signOfLife + (ResumePolicy.HEARTBEAT_INTERVAL + ResumePolicy.HEARTBEAT_SLACK).inWholeMilliseconds
        val shortest = GapLength.of(restartedAt - latestDeath)
        val longest = GapLength.of(connectedBy - latestDeath)
        assertTrue("$shortest, $longest", shortest.inMinutes && longest.inMinutes)
        val expected = (shortest.amount..longest.amount).map { context.getString(R.string.notice_resumed_minutes, it) }
        assertTrue("$text, expected one of $expected", text in expected)

        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
        waitUntil("the state is said as usual", 5_000) {
            MonitorMode.watchdogText == context.getString(R.string.watchdog_connected) && MonitorMode.causeText.isEmpty()
        }
    }

    /** After a short gap a resumed run that never connects alarms as an ordinary outage, with the cause of now. */
    @Test
    fun aResumedRunThatNeverConnectsAlarmsWithTheCauseOfNow() {
        SettingsStore(context).save(AppSettings(gracePeriodSeconds = 10, detectionTimeSeconds = 3))
        val id = storeCamera(cameraUrl.replace(":8554/", ":1/"))
        open()
        waitForTag("home_start")
        marker.startRun(id, SystemClock.elapsedRealtime() - 2_000)

        restart()
        waitUntil("the alarm sounds", 30_000) { MonitorMode.alarmSounding }
        assertEquals(context.getString(R.string.alarm_title), MonitorMode.alarmTitle)
        assertFalse(MonitorMode.alarmOfInterruption)
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
        assertEquals(WatchdogState.ALARM, MonitorMode.state)
        val cause = MonitorMode.causeText
        assertTrue(cause, cause.isNotEmpty())
        assertFalse(cause, cause == context.getString(R.string.resume_alarm_cause))
        assertFalse(cause, cause == context.getString(R.string.cause_monitoring_interrupted))
    }

    /** F41: an acknowledge that Android hands over again after the death resumes monitoring as well. */
    @Test
    fun aRedeliveredCommandResumes() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        marker.startRun(id, SystemClock.elapsedRealtime() - 2_000)

        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertFalse(MonitorMode.alarmSounding)
    }

    /**
     * Issue #250, M1 of the review of #251: another camera chosen in the gap before Android
     * restarted the service. The run resumes with its own camera, which becomes the chosen one
     * again, and the home screen names it.
     */
    @Test
    fun aResumeTakesAndShowsTheCameraOfTheRun() {
        val run = storeCamera(name = "Kinderzimmer")
        storeCamera(name = "Bei Oma")
        open()
        waitForTag("home_start")
        marker.startRun(run, SystemClock.elapsedRealtime() - 2_000)

        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertEquals(run, MonitorMode.runCameraId)
        waitUntil("the run's camera is chosen again", 10_000) { CameraStore(context).selectedId == run }
        compose.waitUntil(10_000) {
            runCatching {
                compose.onNodeWithTag("home_title", useUnmergedTree = true).fetchSemanticsNode()
                    .config[SemanticsProperties.Text].joinToString("") { it.text } == "Kinderzimmer"
            }.getOrDefault(false)
        }
    }

    /** F11, F41: "stop" of the plain notification handed over again after the death stops nothing; the run resumes. */
    @Test
    fun aRedeliveredStopOfTheNotificationResumes() = redeliveredButtonResumes(MonitorService.ACTION_ASK_STOP)

    /** F11, F41: "confirm" of the plain notification handed over again after the death stops nothing; the run resumes. */
    @Test
    fun aRedeliveredConfirmOfTheNotificationResumes() = redeliveredButtonResumes(MonitorService.ACTION_CONFIRM)

    private fun redeliveredButtonResumes(action: String) {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        marker.startRun(id, SystemClock.elapsedRealtime() - 2_000)

        MonitorService.startResultForTests = null
        context.startService(Intent(context, MonitorService::class.java).setAction(action))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue(DiagnosticLog.text(), "started again by Android after the process ended" in DiagnosticLog.text())
        assertEquals(Service.START_STICKY, MonitorService.startResultForTests)
        assertFalse(MonitorMode.alarmSounding)
        // Nothing was asked or confirmed: monitoring goes on.
        settle(MonitorService.CARD_QUESTION_MS + 1_000)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
    }

    /** Crashes in a row soon after each start: monitoring stays off, the real alarm says so until acknowledged. */
    @Test
    fun repeatedCrashesStopResumingAndAlarm() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        val now = SystemClock.elapsedRealtime()
        marker.startRun(id, now - 20_000)
        marker.counted(deathsInRow = 2, crashesInRow = 2, nowMs = now - 20_000)
        marker.resumed(now - 20_000)
        marker.heartbeat(now - 10_000)
        noteCrash(now - 5_000)

        MonitorService.startResultForTests = null
        restart()
        waitUntil("the alarm sounds", 10_000) { MonitorMode.alarmSounding }
        // The tone itself, on the alarm stream, not only the flag of the app.
        waitUntil("the alarm sound is audible: ${Phone.alarmAudibleProblem()}", 10_000) { Phone.alarmAudibleProblem().isEmpty() }
        assertEquals(context.getString(R.string.alarm_title_ended), MonitorMode.alarmTitle)
        assertEquals(context.getString(R.string.cause_ended_repeated), MonitorMode.causeText)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        // The log holds the decision, so that no start in it means none happened.
        assertTrue(DiagnosticLog.text(), "started again by Android after the process ended: GiveUp" in DiagnosticLog.text())
        assertEquals(0, starts())
        // The notice is there from the start, whatever happens to the alarm.
        assertEquals(context.getString(R.string.notice_ended_title), notice().extras.getString(Notification.EXTRA_TITLE))
        // The counts are on the disk: a death now would find the loop again.
        assertEquals(3, marker.record().crashesInRow)
        // A death under the alarm starts it again: sticky until acknowledged.
        assertEquals(Service.START_STICKY, answer())

        MonitorService.startResultForTests = null
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
        assertEquals(Service.START_NOT_STICKY, answer())
        // A second tap, or the command handed over again, does not ring once more.
        MonitorService.startResultForTests = null
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the command is answered", 5_000) { MonitorService.startResultForTests != null }
        settle(1_000)
        assertFalse(MonitorMode.alarmSounding)
        assertTrue(DiagnosticLog.text(), "nothing to do" in DiagnosticLog.text())
        val ended = notice()
        assertEquals(context.getString(R.string.notice_ended_title), ended.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertTrue("the marker stays for the hint", marker.wasMonitoring)

        // A tap on the notice goes through the checks before a start.
        DeviceChecks.fixedForTests = READY.copy(localNetworkAllowed = false)
        ended.contentIntent.send()
        waitForTag("start_check")
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        compose.onNodeWithTag("start_check_cancel").performClick()
        // Whoever opens the app sees that monitoring is not running.
        reopen()
        waitForTag("home_ended_hint")
    }

    /** No stored camera to resume: the alarm says that monitoring ended. */
    @Test
    fun withoutTheCameraTheAlarmSaysMonitoringEnded() {
        storeCamera()
        open()
        waitForTag("home_start")
        // The camera of the run has been deleted meanwhile.
        marker.startRun("deleted", SystemClock.elapsedRealtime() - 2_000)

        restart()
        waitUntil("the alarm sounds", 10_000) { MonitorMode.alarmSounding }
        assertEquals(context.getString(R.string.cause_ended_not_resumed), MonitorMode.causeText)
        // The alarm "monitoring ended" plays its tone on the alarm stream, and stops it when acknowledged.
        assertTrue(DiagnosticLog.text(), "sound available=true" in DiagnosticLog.text())
        waitUntil("the alarm tone is audible: ${Phone.alarmAudibleProblem()}", 10_000) { Phone.alarmAudibleProblem().isEmpty() }
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
        waitUntil("the alarm tone stops", 10_000) { !Phone.anyAlarmPlayer() }
        assertEquals(context.getString(R.string.notice_ended_title), notice().extras.getString(Notification.EXTRA_TITLE))
    }

    /** Android does not let the restarted service go in front: only the notice is left. */
    @Test
    fun aRefusedForegroundLeavesTheNotice() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        MonitorService.refuseForegroundForTests = true
        leaveAlarmNotification()
        marker.startRun(id, SystemClock.elapsedRealtime() - 2_000)

        restart()
        val ended = notice()
        // Nothing sounds that its "acknowledge" could end; the tap would resume monitoring.
        waitUntil("the alarm notification of the dead process is gone", 5_000) { alarmNotification() == null }
        assertEquals(context.getString(R.string.notice_ended_title), ended.extras.getString(Notification.EXTRA_TITLE))
        // With no service to sound the alarm, the notice rings by itself until it is seen.
        assertTrue(ended.flags and Notification.FLAG_INSISTENT != 0)
        assertEquals(Notification.CATEGORY_ALARM, ended.category)
        // It rings with its full screen intent as a member of the group of the notices.
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
        settle(2_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertFalse(MonitorMode.alarmSounding)
        // The log holds the attempt and its refusal, so that no start in it means none happened.
        val log = DiagnosticLog.text()
        assertTrue(log, "started again by Android after the process ended: Resume" in log)
        assertTrue(log, "not allowed to go in front: IllegalStateException" in log)
        assertEquals(0, starts())
        // The death was counted before the attempt, without a sign of life of the attempt.
        val record = marker.record()
        assertEquals(1, record.deathsInRow)
        assertTrue(record.startedMs > record.heartbeatMs)
    }

    /**
     * Issue #370: Android does not let the service go in front for the alarm that says monitoring
     * ended, while the app posts more than five notifications a second. The notice is posted once,
     * ringing: a quiet post and a ringing one right after it would make the ringing one an update,
     * and Android drops updates above that rate (the "Shedding" of NotificationManagerService).
     * The test keeps the rate up with updates of a notification of its own, from the same package.
     *
     * Without the fix it fails for two reasons, depending on the version. From Android 15 on, a key
     * that is still queued counts as an update: the ringing post is dropped and the notice stands
     * without [Notification.FLAG_INSISTENT]. On Android 13 and 14 only a listed key counts, and with
     * an assistant that delays posts the ringing one may arrive; there the structural assertion
     * fails, that the log holds exactly one post of the notice, ringing.
     */
    @Test
    fun aRefusedForegroundUnderTheEndedAlarmRingsAlsoInABurstOfUpdates() {
        storeCamera()
        open()
        waitForTag("home_start")
        MonitorService.refuseForegroundForTests = true
        // The camera of the run has been deleted meanwhile: the alarm that says monitoring ended.
        leaveAlarmNotification()
        marker.startRun("deleted", SystemClock.elapsedRealtime() - 2_000)
        val burst = UpdateBurst(context).apply { start() }
        try {
            // Long enough for the rate of the package to stand at the limit.
            SystemClock.sleep(UpdateBurst.WARM_UP_MS)
            restart()
            notice()
            // What Android would have taken of a second post has arrived by now.
            SystemClock.sleep(2_000)
        } finally {
            burst.stop()
        }
        val ended = notice()
        assertTrue("the notice rings: flags ${ended.flags}", ended.flags and Notification.FLAG_INSISTENT != 0)
        assertTrue("the notice has the alarm screen", ended.fullScreenIntent != null)
        assertTrue(
            "no alarm notification stands, neither that of the dead process nor a new one:\n${AppGroups.shown(notifications)}",
            notifications.activeNotifications.none { it.notification.channelId == NotificationChannels.ALARM },
        )
        // Android 16 marks a notification it bundles silent, which takes its sound and alarm screen.
        assertTrue("the notice is not made silent: flags ${ended.flags}", ended.flags and FLAG_SILENT == 0)
        // Posted once, ringing: no quiet post before it that would make the ringing one an update.
        val posts = DiagnosticLog.text().lines().filter { "notice: monitoring ended" in it }
        assertEquals(posts.joinToString("\n"), listOf(true), posts.map { "ringing=true" in it })
        assertFalse(MonitorMode.alarmSounding)
    }

    /** A death under the alarm that said monitoring ended, after a crash: the notice rings by itself from the start. */
    @Test
    fun aCrashUnderTheEndedAlarmRingsTheNoticeFirst() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        val now = SystemClock.elapsedRealtime()
        marker.startRun(id, now - 20_000)
        // The record was already over the limit: the alarm that said it was what died.
        marker.counted(deathsInRow = 3, crashesInRow = 3, nowMs = now - 10_000)
        noteCrash(now - 5_000)

        restart()
        waitUntil("the alarm sounds", 10_000) { MonitorMode.alarmSounding }
        assertTrue(notice().flags and Notification.FLAG_INSISTENT != 0)
        // The ringing notice beside the alarm: the notice in the group of the notices, the alarm in none,
        // so the two are never the two notifications without a group that Android groups itself.
        waitUntil("the alarm is posted", 10_000) { notifications.activeNotifications.any { AppGroups.isTheEndedAlarm(it) } }
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
        // Acknowledged: the notice stays, without ringing.
        waitUntil("the notice is quiet", 5_000) { notice().flags and Notification.FLAG_INSISTENT == 0 }
    }

    /**
     * Big run 454: the alarm is acknowledged about 0.1 s after the notice began to ring by itself,
     * while the app posts more than Android takes. A quiet post over the ringing notice would be an
     * update, which Android drops then, and the notice would ring on. It is quiet within 1.5 s and
     * stays so.
     */
    @Test
    fun aQuickAcknowledgeEndsTheRingOfTheNoticeAlsoInABurstOfUpdates() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        val burst = UpdateBurst(context).apply { start() }
        try {
            SystemClock.sleep(UpdateBurst.WARM_UP_MS)
            val now = SystemClock.elapsedRealtime()
            marker.startRun(id, now - 20_000)
            marker.counted(deathsInRow = 3, crashesInRow = 3, nowMs = now - 10_000)
            noteCrash(now - 5_000)
            restart()
            val ringsBy = SystemClock.elapsedRealtime() + 10_000
            while (!(MonitorMode.alarmSounding && noticeFlags().let { it != null && it and Notification.FLAG_INSISTENT != 0 })) {
                assertTrue("the notice rings beside the alarm", SystemClock.elapsedRealtime() < ringsBy)
                SystemClock.sleep(FAST_POLL_MS)
            }

            context.startService(MonitorService.acknowledgeIntent(context))
            val acknowledgedAt = SystemClock.elapsedRealtime()
            while (noticeFlags().let { it == null || it and Notification.FLAG_INSISTENT != 0 }) {
                assertTrue("the notice is quiet: flags ${noticeFlags()}", SystemClock.elapsedRealtime() - acknowledgedAt < QUIET_BY_MS)
                SystemClock.sleep(FAST_POLL_MS)
            }
            Log.i(TAG, "quiet ${SystemClock.elapsedRealtime() - acknowledgedAt} ms after the acknowledgement")
            SystemClock.sleep(1_000)
        } finally {
            burst.stop()
        }
        val ended = notice()
        assertEquals("it stays quiet", 0, ended.flags and Notification.FLAG_INSISTENT)
        assertNull(ended.fullScreenIntent)
        assertEquals(context.getString(R.string.notice_ended_title), ended.extras.getString(Notification.EXTRA_TITLE))
        assertFalse(MonitorMode.alarmSounding)
    }

    /**
     * Big run 454: beside the alarm of the service the notice stands quiet from the start; a quick
     * acknowledgement posts it not again, which was an update Android could drop. One that was
     * swiped away under the alarm comes back.
     */
    @Test
    fun theAcknowledgementPostsTheQuietNoticeOnlyWhenItIsGone() {
        storeCamera()
        open()
        waitForTag("home_start")
        for (swiped in listOf(false, true)) {
            marker.startRun("deleted", SystemClock.elapsedRealtime() - 2_000)
            val from = System.currentTimeMillis()
            restart()
            waitUntil("the alarm sounds, swiped=$swiped", 10_000) { MonitorMode.alarmSounding }
            notice()
            if (swiped) {
                notifications.cancel(Interruption.NOTIFICATION_ID)
                waitUntil("the notice is swiped away", 5_000) { !noticeShown() }
            }
            context.startService(MonitorService.acknowledgeIntent(context))
            waitUntil("the alarm is acknowledged, swiped=$swiped", 10_000) { !MonitorMode.alarmSounding }
            settle(1_000)
            assertEquals("quiet, swiped=$swiped", 0, notice().flags and Notification.FLAG_INSISTENT)
            assertEquals("posts of the notice, swiped=$swiped", if (swiped) 2 else 1, noticePosts(from))
            // The next round begins without it, and past the pace of the posts of this one.
            Interruption.cancel(context)
            waitUntil("the notice is gone", 5_000) { !noticeShown() }
            settle(1_000)
        }
    }

    /**
     * The bound of the two tests above: should Android list the ringing notice for the whole second,
     * the last look cancels it and posts the quiet one all the same, so that no notice is not what is
     * left. The first look is the last one here.
     */
    @Test
    fun theLastLookLeavesTheQuietNoticeStanding() {
        Interruption.notifyEnded(context, Interruption.Ended.REPEATED, afterError = true, ringing = true)
        assertTrue("it rings", notice().flags and Notification.FLAG_INSISTENT != 0)
        // Past the pace of the posts: only the last look is meant here, not a dropped post.
        SystemClock.sleep(2_500)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            Interruption.endedAcknowledged(
                context,
                Interruption.Ended.REPEATED,
                afterError = true,
                afterUpdate = false,
                endedBeforeUpdate = false,
                looksLeft = 0,
            )
        }
        SystemClock.sleep(1_500)
        val left = notifications.activeNotifications.firstOrNull { it.id == Interruption.NOTIFICATION_ID }?.notification
        assertEquals("the notice stands quiet", 0, checkNotNull(left) { "no notice is left" }.flags and Notification.FLAG_INSISTENT)
        assertNull(left.fullScreenIntent)
    }

    /** The flags of the notice at this look; null while it does not stand. */
    private fun noticeFlags(): Int? =
        notifications.activeNotifications.firstOrNull { it.id == Interruption.NOTIFICATION_ID }?.notification?.flags

    /** How often Android took a post of the notice since [fromWallMs], from its event log. */
    private fun noticePosts(fromWallMs: Long): Int =
        Phone.shell("logcat -d -b events -v epoch -T %d.%03d -s notification_enqueue".format(fromWallMs / 1000, fromWallMs % 1000)).lines()
            .count { line ->
                // "notification_enqueue: [10216,4321,<package>,7,NULL,0,Notification(…),1]"
                val fields = line.substringAfter("notification_enqueue: [", "").split(',')
                fields.size > 3 && fields[2] == context.packageName && fields[3] == Interruption.NOTIFICATION_ID.toString()
            }

    /** F25, E1 switched off: "connection is back" keeps the button to acknowledge while the alarm goes on. */
    @Test
    fun withoutSilencingTheBackNoticeKeepsTheAcknowledgeButton() {
        SettingsStore(context).save(AppSettings(silenceAlarmOnReconnect = false))
        val id = storeCamera()
        open()
        waitForTag("home_start")
        val now = SystemClock.elapsedRealtime()
        marker.startRun(id, now - 60 * 60_000L)
        marker.heartbeat(now - 2_000)
        marker.outage(EarlierOutage(now - 42_000, now - 37_000, OutageCause.NO_DATA))

        restart()
        waitUntil("the alarm sounds", 10_000) { MonitorMode.alarmSounding }
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue("the alarm goes on", MonitorMode.alarmSounding)
        waitUntil("the alarm notification says the connection is back", 5_000) {
            alarmNotification()?.extras?.getString(Notification.EXTRA_TITLE) == context.getString(R.string.notice_back_title)
        }
        assertEquals(1, alarmNotification()?.actions?.size)

        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
        // The sound stops a moment before the notice takes the place of the alarm notification,
        // under an id of its own; the alarm notification is cancelled.
        waitUntil("the notice without a button is posted", 5_000) { backNotification() != null && alarmNotification() == null }
        val back = checkNotNull(backNotification())
        assertTrue(back.actions.isNullOrEmpty())
        assertEquals(context.getString(R.string.notice_back_title), back.extras.getString(Notification.EXTRA_TITLE))
    }

    /** Brings the alarm of an outage that was going on at the death back, with E1 off, until the stream is back. */
    private fun alarmWithTheStreamBack(id: String) {
        val now = SystemClock.elapsedRealtime()
        marker.startRun(id, now - 60 * 60_000L)
        marker.heartbeat(now - 2_000)
        marker.outage(EarlierOutage(now - 42_000, now - 37_000, OutageCause.NO_DATA))
        restart()
        waitUntil("the alarm sounds", 10_000) { MonitorMode.alarmSounding }
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the alarm notification says the connection is back", 5_000) { backShownWithButton() }
    }

    private fun backShownWithButton(): Boolean {
        val alarm = alarmNotification() ?: return false
        return alarm.extras.getString(Notification.EXTRA_TITLE) == context.getString(R.string.notice_back_title) &&
            alarm.actions?.size == 1
    }

    /** E1 off: a change of mode while the alarm goes on after the stream is back is no outage and no crash. */
    @Test
    fun aChangeOfModeWhileTheAlarmGoesOnKeepsTheBackNotice() {
        SettingsStore(context).save(AppSettings(silenceAlarmOnReconnect = false))
        val id = storeCamera(audioOnlyInBackground = true)
        open()
        waitForTag("home_start")
        alarmWithTheStreamBack(id)

        // The app goes to the background: after a delay the service changes to sound alone.
        DiagnosticLog.clear()
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        try {
            waitUntil("the mode changes", 30_000) { "stream (audio only)" in DiagnosticLog.text() }
            settle(1_000)
            assertTrue("the service runs on", MonitorMode.state != WatchdogState.OFF)
            assertTrue("the alarm goes on", MonitorMode.alarmSounding)
            assertTrue("the notice keeps its button", backShownWithButton())
            waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
            assertTrue(backShownWithButton())

            context.startService(MonitorService.acknowledgeIntent(context))
            waitUntil("the notice without a button is posted", 10_000) { backNotification() != null && alarmNotification() == null }
            assertEquals(context.getString(R.string.notice_back_title), backNotification()?.extras?.getString(Notification.EXTRA_TITLE))
        } finally {
            instrumentation.runOnMainSync { MonitorMode.set(true) }
        }
    }

    /** E1 off: an outage while the alarm goes on says its cause; the stream back in time says so again. */
    @Test
    fun aShortOutageWhileTheAlarmGoesOnIsToldBothWays() {
        SettingsStore(context).save(AppSettings(silenceAlarmOnReconnect = false))
        // A change of mode (to sound only in the background, F10b) without a way to the camera becomes
        // an outage. Not a background stream that does not answer: since F18b that gives way to the
        // main stream, and there is no outage.
        val id = storeCamera(audioOnlyInBackground = true)
        open()
        waitForTag("home_start")
        alarmWithTheStreamBack(id)

        MonitorService.noHomeNetworkForTests = true
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        try {
            waitUntil("state is INTERRUPTED", 30_000) { MonitorMode.state == WatchdogState.INTERRUPTED }
            waitUntil("the alarm notification says the outage", 5_000) {
                alarmNotification()?.extras?.getString(Notification.EXTRA_TITLE) == context.getString(R.string.alarm_title)
            }
            assertTrue(MonitorMode.alarmSounding)
        } finally {
            // Back to the main stream within the grace period: no notice from the watchdog, but the
            // notification says that the connection is back.
            MonitorService.noHomeNetworkForTests = false
            instrumentation.runOnMainSync { MonitorMode.set(true) }
        }
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the alarm notification says the connection is back", 5_000) { backShownWithButton() }
        assertTrue(MonitorMode.alarmSounding)
    }

    /**
     * E1 off: an outage that reaches the alarm while the alarm goes on says its cause, although no
     * new alarm starts that would write it.
     */
    @Test
    fun anOutageThatReachesTheAlarmWhileTheAlarmGoesOnSaysItsCause() {
        SettingsStore(context).save(AppSettings(silenceAlarmOnReconnect = false))
        // A change of mode (to sound only in the background, F10b) without a way to the camera becomes
        // an outage. Not a background stream that does not answer: since F18b that gives way to the
        // main stream, and there is no outage.
        val id = storeCamera(audioOnlyInBackground = true)
        open()
        waitForTag("home_start")
        alarmWithTheStreamBack(id)

        MonitorService.noHomeNetworkForTests = true
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        try {
            waitUntil("state is INTERRUPTED", 30_000) { MonitorMode.state == WatchdogState.INTERRUPTED }
            // The default grace period, and the ticks of the watchdog.
            waitUntil("state is ALARM", 45_000) { MonitorMode.state == WatchdogState.ALARM }
            assertTrue(MonitorMode.alarmSounding)
            waitUntil("the alarm notification says the cause of now", 5_000) {
                val extras = alarmNotification()?.extras
                extras?.getString(Notification.EXTRA_TITLE) == context.getString(R.string.alarm_title) &&
                    extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() == MonitorMode.causeText
            }
        } finally {
            MonitorService.noHomeNetworkForTests = false
            instrumentation.runOnMainSync { MonitorMode.set(true) }
        }
    }

    /** F42: opened on another screen, the app goes to the home screen to say that monitoring ended. */
    @Test
    fun theHintIsShownAlsoWhenTheAppWasOnTheSettings() {
        val id = storeCamera()
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_back")

        // Meanwhile monitoring ended without a restart, and the notice rings.
        marker.startRun(id, SystemClock.elapsedRealtime() - 30_000)
        Interruption.notifyEnded(context, Interruption.Ended.NOT_RESUMED, afterError = false, ringing = true)
        scenario?.moveToState(Lifecycle.State.CREATED)
        scenario?.moveToState(Lifecycle.State.RESUMED)

        waitForTag("home_ended_hint")
        waitUntil("the notice is gone", 5_000) { !noticeShown() }
    }

    /** A start of the user begins anew: an acknowledged end of monitoring is forgotten. */
    @Test
    fun aStartForgetsTheAcknowledgedEnd() {
        val id = storeCamera()
        open()
        marker.startRun(id, SystemClock.elapsedRealtime() - 30_000)
        marker.endedAcknowledged = true
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, "", cameraId = id))
        waitUntil("monitoring runs", 10_000) { MonitorMode.state != WatchdogState.OFF }
        assertFalse(marker.endedAcknowledged)
    }

    /** F41: the alarm of an interruption keeps its own notification when the stream is back. */
    @Test
    fun theAlarmOfAnInterruptionKeepsItsNotificationWhenTheStreamIsBack() {
        SettingsStore(context).save(AppSettings(silenceAlarmOnReconnect = false))
        val id = storeCamera()
        open()
        waitForTag("home_start")
        marker.startRun(id, signOfLifeAgo(120_000))

        restart()
        waitUntil("the alarm sounds", 10_000) { MonitorMode.alarmSounding }
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        settle(2_000)
        assertEquals(context.getString(R.string.alarm_title_interrupted), alarmNotification()?.extras?.getString(Notification.EXTRA_TITLE))
        // And an unacknowledged one is remembered for another death.
        assertTrue(marker.interruptionAlarm)
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
        assertFalse(marker.interruptionAlarm)
    }

    /** F42: the app opened on a screen without the hint quietens a notice that rings; the hint takes it away. */
    @Test
    fun openingTheAppQuietensTheRingingNoticeAndTheHintTakesItAway() {
        val id = storeCamera()
        marker.startRun(id, SystemClock.elapsedRealtime() - 30_000)
        Interruption.notifyEnded(context, Interruption.Ended.NOT_RESUMED, afterError = false, ringing = true)
        assertTrue(notice().flags and Notification.FLAG_INSISTENT != 0)

        // What the app does when it comes to the front, before any screen shows.
        Interruption.checkOnOpen(context)
        // Posting is handed to Android; the quiet notice arrives a moment later.
        waitUntil("the notice is quiet", 5_000) { notice().flags and Notification.FLAG_INSISTENT == 0 }
        assertNull(notice().fullScreenIntent)
        assertTrue(MonitorMode.endedUnexpectedly)

        open()
        waitForTag("home_ended_hint")
        waitUntil("the notice is gone", 5_000) { !noticeShown() }
    }

    /** F41: the screen for the notice that monitoring ended, and its switch to a real alarm. */
    @Test
    fun theEndedScreenAcknowledgesTheNoticeAndGivesWayToARealAlarm() {
        Interruption.notifyEnded(context, Interruption.Ended.REPEATED, afterError = false, ringing = true)
        val endedIntent = AlarmActivity.endedIntent(
            context,
            context.getString(R.string.alarm_title_ended),
            context.getString(R.string.cause_ended_repeated),
        )
        var alarm = ActivityScenario.launch<AlarmActivity>(endedIntent)
        waitForText(context.getString(R.string.cause_ended_repeated))
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.notice_ended_repeated)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("alarm_acknowledge").performClick()
        waitUntil("the notice is gone", 5_000) { !noticeShown() }
        // The rule lets the screen draw its frames while it waits; without the main screen the
        // helpers of this test only sleep.
        compose.waitUntil(5_000) { alarm.state == Lifecycle.State.DESTROYED }

        // Left via Home, the "ended" screen is brought forward by a later alarm: it follows that one.
        Interruption.notifyEnded(context, Interruption.Ended.REPEATED, afterError = false, ringing = true)
        alarm = ActivityScenario.launch(endedIntent)
        waitForText(context.getString(R.string.cause_ended_repeated))
        // What onNewIntent does with the intent of the alarm notification of the service.
        alarm.onActivity { it.follow(Intent(context, AlarmActivity::class.java)) }
        // No alarm of the service sounds: the screen in its alarm mode closes by itself, and the
        // notice, which it no longer stands for, stays.
        compose.waitUntil(5_000) { alarm.state == Lifecycle.State.DESTROYED }
        assertTrue(noticeShown())

        // The service sounds an alarm while the "ended" screen is shown: the screen follows the
        // alarm, whichever full screen intent came first, and its Acknowledge goes to the service.
        alarm = ActivityScenario.launch(endedIntent)
        waitForText(context.getString(R.string.cause_ended_repeated))
        MonitorMode.causeText = "test cause"
        MonitorMode.alarmTitle = ""
        MonitorMode.alarmSounding = true
        try {
            compose.waitUntil(5_000) { compose.onAllNodesWithText("test cause").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(compose.onAllNodesWithText(context.getString(R.string.alarm_title)).fetchSemanticsNodes().isNotEmpty())
            alarm.onActivity { it.follow(Intent(context, AlarmActivity::class.java)) }
            MonitorService.startResultForTests = null
            compose.onNodeWithTag("alarm_acknowledge").performClick()
            waitUntil("the service is reached", 5_000) { MonitorService.startResultForTests != null }
            // The notice is the service's business, not that of this screen.
            assertTrue(noticeShown())
        } finally {
            MonitorMode.alarmSounding = false
            MonitorMode.causeText = ""
        }
    }

    /** M2: swiping the app away does not silence the alarm that says monitoring ended. */
    @Test
    fun swipingTheAppAwayKeepsTheEndedAlarm() {
        storeCamera()
        open()
        waitForTag("home_start")
        marker.startRun("deleted", SystemClock.elapsedRealtime() - 2_000)

        restart()
        waitUntil("the alarm sounds", 10_000) { MonitorMode.alarmSounding }
        scenario?.onActivity { it.finishAndRemoveTask() }
        // The activity is gone with its task; nothing is left to close.
        scenario = null
        settle(3_000)
        assertTrue("the alarm goes on", MonitorMode.alarmSounding)
        assertTrue(noticeShown())
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
    }

    /** S1: a death during an alarm of a real outage keeps its clock: the alarm sounds again at once. */
    @Test
    fun aDeathDuringAnOutageKeepsItsClock() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        val now = SystemClock.elapsedRealtime()
        marker.startRun(id, now - 60 * 60_000L)
        marker.heartbeat(now - 2_000)
        // The camera was gone 40 s before the death and the alarm sounded.
        marker.outage(EarlierOutage(now - 42_000, now - 37_000, OutageCause.NO_DATA))

        restart()
        waitUntil("the alarm sounds", 10_000) { MonitorMode.alarmSounding }
        // An ordinary alarm about that outage, not the one of the interruption.
        assertEquals(context.getString(R.string.alarm_title), MonitorMode.alarmTitle)
        assertFalse(MonitorMode.alarmOfInterruption)
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertNull("the outage is over", marker.record().outage)
        // The gap is told until sound was back, from the start of the outage: 40 s and more.
        val text = notice().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        val seconds = Regex("\\d+").find(text)?.value?.toInt() ?: 0
        assertTrue(text, seconds >= 42)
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

    /** F42: a start takes the hint away and begins a new run. */
    @Test
    fun aStartEndsTheHint() {
        val id = storeCamera()
        marker.startRun(id, SystemClock.elapsedRealtime() - 30_000)
        marker.counted(deathsInRow = 2, crashesInRow = 1, nowMs = SystemClock.elapsedRealtime() - 30_000)
        open()
        waitForTag("home_ended_hint")
        // The hint stands at once, the start button only once the stored camera is loaded, off the
        // main thread and unseen by Compose's idle state (big run 51234775766, API 35: the tap
        // found no button in one of three runs).
        waitForTag("home_start")

        compose.onNodeWithTag("home_start").performClick()
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue(compose.onAllNodesWithTag("home_ended_hint").fetchSemanticsNodes().isEmpty())
        assertFalse(MonitorMode.endedUnexpectedly)
        assertEquals("a new run without deaths", 0, marker.record().deathsInRow)
    }

    /**
     * A stop by the user is never an interruption: no resume, no notice, no hint, no sign of life
     * after it. While monitoring runs, every command keeps the service sticky.
     */
    @Test
    fun aDeliberateStopLeavesNothingToResume() {
        val id = storeCamera()
        open()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, "", cameraId = id))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertEquals(Service.START_STICKY, MonitorService.startResultForTests)
        for (command in listOf(MonitorService.muteIntent(context), MonitorService.muteIntent(context), MonitorService.acknowledgeIntent(context))) {
            MonitorService.startResultForTests = null
            context.startService(command)
            waitUntil("the command is answered", 5_000) { MonitorService.startResultForTests != null }
            assertEquals(Service.START_STICKY, MonitorService.startResultForTests)
        }
        waitForTag("home_stop")
        compose.onNodeWithTag("home_stop").performClick()
        // Issue #93: "stop" asks first.
        waitForTag("home_stop_confirm")
        MonitorService.startResultForTests = null
        compose.onNodeWithTag("home_stop_confirm").performClick()
        waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
        assertEquals(Service.START_NOT_STICKY, answer())
        DiagnosticLog.clear()

        // No sign of life after the stop.
        settle(ResumePolicy.HEARTBEAT_INTERVAL.inWholeMilliseconds + 2_000)
        assertEquals(0L, marker.record().heartbeatMs)

        restart()
        settle(3_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertTrue(DiagnosticLog.text(), "NotRunning" in DiagnosticLog.text())
        assertEquals(Service.START_NOT_STICKY, MonitorService.startResultForTests)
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

    /** F43: the handler hands the crash on to the one before it, also when its own note fails. */
    @Test
    fun theCrashHandlerKeepsTheChain() {
        val handed = mutableListOf<Throwable>()
        val previous = Thread.UncaughtExceptionHandler { _, error -> handed += error }
        val error = IllegalStateException("test")
        CrashNote.handler(previous) { throw IllegalArgumentException("note failed") }
            .uncaughtException(Thread.currentThread(), error)
        assertEquals(listOf<Throwable>(error), handed)

        var noted: Throwable? = null
        CrashNote.handler(previous) { noted = it }.uncaughtException(Thread.currentThread(), error)
        assertEquals(error, noted)
        assertEquals(2, handed.size)
    }

    /**
     * Issue #98: monitoring ran when the app was updated. The receiver of the update starts the
     * service, which resumes as after a death, says that the app was updated, without a sound, and
     * counts no death: an update is no loop, and a crash noted before it is not taken for its cause.
     * What this does not prove: that Android sends the broadcast after a real update, and that it
     * lets the service go in front from it on every phone.
     */
    @Test
    fun anUpdateResumesMonitoringAndSaysSoQuietly() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        val now = SystemClock.elapsedRealtime()
        marker.startRun(id, now - 3_000)
        noteCrash(now - 2_000)

        update()
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertFalse("no alarm for a short gap", MonitorMode.alarmSounding)
        val notice = notice()
        assertEquals(context.getString(R.string.notice_resumed_title), notice.extras.getString(Notification.EXTRA_TITLE))
        val text = notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text, context.getString(R.string.notice_after_update) in text)
        assertFalse(text, context.getString(R.string.notice_after_error) in text)
        assertEquals(text, MonitorMode.notice)
        // Without a sound: the update was no fault, and nothing is to be done.
        assertEquals(Notification.GROUP_ALERT_SUMMARY, notice.groupAlertBehavior)
        assertTrue(notice.group != null)
        val log = DiagnosticLog.text()
        assertTrue(log, "started after an update of the app" in log)
        assertEquals("an update is no death", 0, marker.record().deathsInRow)
        assertEquals("nor a crash", 0, marker.record().crashesInRow)
    }

    /** Issue #98: monitoring that was stopped in the app stays off after an update. */
    @Test
    fun anUpdateAfterAStopStartsNothing() {
        storeCamera()
        open()
        waitForTag("home_start")
        update()
        settle(2_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertTrue(DiagnosticLog.text(), "app updated, monitoring was running=false" in DiagnosticLog.text())
        assertFalse(noticeShown())
    }

    /**
     * Issue #98: where the phone does not let the service start from the update, the notice that
     * monitoring ended rings like an alarm clock (F41), and names the update.
     */
    @Test
    fun anUpdateThatMayNotStartTheServiceRingsThatMonitoringEnded() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        marker.startRun(id, SystemClock.elapsedRealtime() - 3_000)
        UpdateReceiver.refuseStartForTests = true
        try {
            update()
        } finally {
            UpdateReceiver.refuseStartForTests = false
        }
        val notice = notice()
        assertEquals(NotificationChannels.ENDED, notice.channelId)
        val text = notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text, context.getString(R.string.notice_after_update) in text)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertTrue(DiagnosticLog.text(), "not allowed to start monitoring again" in DiagnosticLog.text())
    }

    /**
     * O12: an acknowledge of the test alarm that comes after the test ended (a second tap, or after
     * the minute) never counts as a command handed over after a death. With a run that looks dead
     * (F42), nothing resumes.
     */
    @Test
    fun aLateAcknowledgeOfTheTestAlarmResumesNothing() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        marker.startRun(id, SystemClock.elapsedRealtime() - 3_000)
        context.startService(MonitorService.acknowledgeTestIntent(context))
        waitUntil("the acknowledge is taken", 10_000) { "test alarm acknowledged after it ended" in DiagnosticLog.text() }
        settle(2_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertFalse(DiagnosticLog.text(), "started again by Android" in DiagnosticLog.text())
    }

    /**
     * Issue #98: a run that fell silent long before the update (stopped from outside, F42) is
     * resumed all the same, but the notice does not blame the update.
     */
    @Test
    fun anUpdateLongAfterTheRunEndedSaysItHadEndedBefore() {
        val id = storeCamera()
        open()
        waitForTag("home_start")
        val now = SystemClock.elapsedRealtime()
        marker.startRun(id, now - 60 * 60_000L)
        marker.heartbeat(now - ResumePolicy.UPDATE_TAKES_AT_MOST.inWholeMilliseconds - 60_000)

        update()
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        // Longer than the time to the alarm: the alarm of the interruption sounds at once.
        assertTrue(MonitorMode.alarmSounding)
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
        val text = notice().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text, context.getString(R.string.notice_after_update_late) in text)
        assertFalse(text, context.getString(R.string.notice_after_update) in text)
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

    /**
     * What Android sends the new version after an update. Only the system may send it, so the test
     * hands it to the receiver itself, on the main thread like Android.
     */
    private fun update() {
        instrumentation.runOnMainSync { UpdateReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED)) }
    }

    /**
     * A sign of life [agoMs] back on the clock that counts from the start of the phone. That clock
     * cannot go back before the start, and a sign of life at or before it counts as none of this
     * start (ResumePolicy.sameBoot): on a device that has not been up that long yet, the test
     * waits until it has, so that the run is the same however long the device has been up.
     */
    private fun signOfLifeAgo(agoMs: Long): Long {
        // settle() swallows whatever ends its wait early, so the clock decides when it is enough.
        while (true) {
            val wait = agoMs + UPTIME_MARGIN_MS - SystemClock.elapsedRealtime()
            if (wait <= 0) break
            settle(wait)
        }
        val signOfLife = SystemClock.elapsedRealtime() - agoMs
        check(signOfLife > 0) { "the device has not been up for $agoMs ms" }
        return signOfLife
    }

    /** What the handler of uncaught exceptions leaves behind; the crash itself would end the tests. */
    private fun noteCrash(atMs: Long) {
        context.getSharedPreferences("crash", Context.MODE_PRIVATE).edit()
            .putString("line", "IllegalStateException at MonitorService.connect:1450")
            .putLong("atMs", atMs)
            .putInt("bootCount", marker.bootCount() ?: -1)
            .commit()
    }

    private fun backNotification(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == MonitorService.NOTIFICATION_BACK }?.notification

    /** The alarm notification of a process that died under an alarm. */
    private fun leaveAlarmNotification() {
        notifications.notify(
            NOTIFICATION_ALARM,
            Notification.Builder(context, NotificationChannels.ALARM)
                .setSmallIcon(R.drawable.ic_stat_monitor)
                .setContentTitle(context.getString(R.string.alarm_title))
                .setOngoing(true)
                .build(),
        )
        waitUntil("the old alarm notification stands", 5_000) { alarmNotification() != null }
    }

    private fun alarmNotification(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ALARM }?.notification

    private fun waitForText(text: String) {
        compose.waitUntilShown("\"$text\"", hasText(text), 10_000)
    }

    private fun noticeShown(): Boolean = notifications.activeNotifications.any { it.id == Interruption.NOTIFICATION_ID }

    private fun notice(): Notification {
        // One look for both: a ringing notice is gone for a moment before it stands quiet.
        var shown: Notification? = null
        waitUntil("the notice is shown", 10_000) {
            shown = notifications.activeNotifications.firstOrNull { it.id == Interruption.NOTIFICATION_ID }?.notification
            shown != null
        }
        return checkNotNull(shown)
    }

    /**
     * What the service answers Android to the command sent last. It shows the new state, or that
     * the alarm sounds, in the middle of the command, and answers only at its end: a stop still
     * writes the marker, stops the player and leaves the front after it says OFF. So a test that
     * has seen the state waits for the answer as well; without that it read the answer to the
     * command before (nightly run 52087786079, issue #375). Set [MonitorService.startResultForTests]
     * to null before sending the command.
     */
    private fun answer(): Int {
        waitUntil("the command is answered", 5_000) { MonitorService.startResultForTests != null }
        return checkNotNull(MonitorService.startResultForTests)
    }

    private fun starts(): Int = DiagnosticLog.text().split("start monitoring,").size - 1

    private fun storeCamera(url: String = cameraUrl, background: String = "", audioOnlyInBackground: Boolean = false, name: String = "Test camera"): String {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(url)) { "the test camera has credentials" }
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(
                name = name,
                mainUrl = RtspUrl.redacted(url),
                backgroundUrl = if (background.isEmpty()) "" else RtspUrl.redacted(background),
                audioOnlyInBackground = audioOnlyInBackground,
            ),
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

    /**
     * Waits until a screen shows [tag]. Right after a pending intent or a closed scenario there may
     * be no activity with Compose for a moment; the rule then throws instead of finding nothing
     * ("No compose hierarchies found", CI 51365071996 at the start check after a tap on the notice),
     * so that moment counts as "not yet", up to the same 10 s.
     */
    private fun waitForTag(tag: String) {
        compose.waitUntil(10_000) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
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
        const val TAG = "ResumeAfterDeathTest"
        const val FAST_POLL_MS = 20L

        /** From the acknowledgement to the quiet notice; the app needs about 0.1 s for it. */
        const val QUIET_BY_MS = 1_500L

        /** `Notification.FLAG_SILENT`, hidden in the SDK: set by Android 16 on what it bundles. */
        const val FLAG_SILENT = 0x20000

        /** Longer than detection and grace period, and long enough to be told in minutes. */
        const val LONG_GAP_MS = 180_000L

        /** How much longer than a dated sign of life the device must have been up. */
        const val UPTIME_MARGIN_MS = 1_000L

        /** The id of the alarm notification of the service. */
        const val NOTIFICATION_ALARM = 2

        /** The id of the ongoing notification of the service. */
        const val NOTIFICATION_ONGOING = 1
        const val ALARM_POLL_MS = 10L

        /** The service's second write comes 500 ms after the first; not a longer wait than this. */
        const val BUTTON_GONE_MS = 1_000L
        const val NO_BUTTON_WATCH_MS = 1_000L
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
