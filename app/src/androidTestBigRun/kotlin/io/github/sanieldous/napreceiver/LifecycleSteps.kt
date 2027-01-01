package io.github.sanieldous.napreceiver

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CallBehavior
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.settings.NoiseVibration
import io.github.sanieldous.napreceiver.core.settings.OtherAudioBehavior
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import io.github.sanieldous.napreceiver.playback.NotificationGroups
import io.github.sanieldous.napreceiver.playback.RestartNotice
import io.github.sanieldous.napreceiver.playback.RestartingNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Block 3 of the big run, the real lifecycle (e2e/big-run/lifecycle.sh): steps the host calls one by
 * one, between which it really kills the process, crashes it, stops it, reboots the phone, installs
 * an update or sends it into Doze. Each step is started with
 *
 *   am instrument -w -r --no-restart -e class io.github.sanieldous.napreceiver.LifecycleSteps#<step> …
 *
 * `--no-restart` attaches to the running process of the app and leaves it running afterwards; a
 * plain `am instrument` would force-stop the app before and after the step. The process must run,
 * so the host opens the app first, or it runs because Android restarted the service.
 *
 * `prepare` also runs against the debug build of the last release (the update from it). It uses only
 * what that build has as well: no resource of the app (their numbers differ between builds), and
 * stores and intents that did not change since (checked with `git diff <tag> -- app/src/main core`).
 *
 * Two things of androidx.test do not fit a process the steps only attach to, and the steps or the
 * host undo them: the runner finishes the activities it saw when a step ends (the host passes
 * `waitForActivitiesToComplete=false`), and it sets the default handler of uncaught exceptions to
 * the one it found when the application was created, which under `--no-restart` it never saw, so
 * to null: a crash afterwards would leave the process alive with a dead main thread and no crash
 * note (see [keepCrashHandler]).
 *
 * Arguments (`-e`): `case` names the case in the evidence; `reminder` (on/off) for `prepare`;
 * `after` (kill, crash, update) for `expectResumed`; `strict` (true/false) for `expectContinued`;
 * `grace` and `detection` (seconds) for `prepare`, `grace` also for `expectResumed`; `names=other` for
 * `prepare` stores every setting that is kept as the name of an enum constant away from its default
 * (the update to the build with R8, issue #417).
 */
@RunWith(AndroidJUnit4::class)
class LifecycleSteps {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()
    private val context: Context = instrumentation.targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val case: String = arguments.getString("case") ?: "unnamed"

    /**
     * A stored camera pointing at the test camera, a setting that is not the default (so that its
     * survival can be seen), monitoring started as the start button starts it, and left running.
     */
    @Test
    fun prepare() = step("prepare") {
        check(MonitorMode.state == WatchdogState.OFF) { "monitoring already runs: the case did not begin clean" }
        val url = arguments.getString("cameraUrl") ?: DEFAULT_CAMERA_URL
        val camera = store(url)
        start(camera)
        waitUntil("monitoring is connected", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val marker = MonitoringMarker(context)
        waitUntil("the marker names the run", 5_000) { marker.wasMonitoring && marker.cameraId == camera.id }
        report("prepared camera ${camera.id}, reminder ${arguments.getString("reminder") ?: "off"}")
    }

    /**
     * F41, F43, F44: monitoring runs again for the same stored camera with the stored settings, and
     * once connected the notice says that it was interrupted, naming a crash or the update.
     */
    @Test
    fun expectResumed() = step("expectResumed") {
        val after = arguments.getString("after") ?: "kill"
        waitUntil("monitoring is connected again", RESUME_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val camera = storedCamera()
        val marker = MonitoringMarker(context)
        assertTrue("the marker still says monitoring runs", marker.wasMonitoring)
        assertEquals("the run is of the stored camera", camera.id, marker.cameraId)
        assertEquals(
            "the stored setting survived",
            arguments.getString("grace")?.toInt() ?: GRACE_S,
            SettingsStore(context).load().gracePeriodSeconds,
        )
        val log = DiagnosticLog.text()
        val expectedLine = if (after == "update") "started after an update of the app" else "started again by Android after the process ended"
        assertTrue("the log says how the service started: $expectedLine", expectedLine in log)
        if (after == "crash") assertTrue("F43: the log names the last crash", "last crash:" in log)

        waitUntil("the notice that monitoring runs again", NOTICE_MS) {
            notifications.activeNotifications.any { it.id == Interruption.NOTIFICATION_ID }
        }
        val notice = notifications.activeNotifications.first { it.id == Interruption.NOTIFICATION_ID }.notification
        val title = notice.extras.getString(Notification.EXTRA_TITLE).orEmpty()
        val text = notice.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        report("notice: \"$title\" / \"$text\", in the app: \"${MonitorMode.notice}\"")
        assertEquals("F41: the title of the notice", context.getString(R.string.notice_resumed_title), title)
        val error = context.getString(R.string.notice_after_error)
        val update = context.getString(R.string.notice_after_update)
        when (after) {
            "crash" -> assertTrue("F41, F43: the notice names the error: $text", error in text)
            "update" -> assertTrue("F44: the notice names the update: $text", update in text)
            else -> {
                assertFalse("a kill is no crash: $text", error in text)
                assertFalse("a kill is no update: $text", update in text)
            }
        }
        if (after != "crash") assertFalse("only a crash is named as an error: $text", error in text)
        // F41: also in the app, for when notifications are not allowed.
        assertEquals("F41: the notice is also in the app", text, MonitorMode.notice)
        // A gap of seconds is shorter than detection time and grace period: no alarm.
        assertFalse("no alarm for a short gap", MonitorMode.alarmSounding)
        if (after == "update") {
            // F44: the notice comes without a sound.
            assertEquals("F44: no sound", Notification.GROUP_ALERT_SUMMARY, notice.groupAlertBehavior)
        }
    }

    /** The stored camera and settings of [prepare], without a start. */
    @Test
    fun storeOnly() = step("storeOnly") {
        val camera = store(arguments.getString("cameraUrl") ?: DEFAULT_CAMERA_URL)
        report("stored camera ${camera.id}")
    }

    /**
     * F41, issue #316: the playback thread stands still for good. The alarm comes; the acknowledgement
     * follows 3 s after this step, so that the step has ended when the app kills its process.
     */
    @Test
    fun wedge() = step("wedge") {
        assertEquals("monitoring is connected", WatchdogState.CONNECTED, MonitorMode.state)
        MonitorService.playbackThreadHangsForTests = true
        waitUntil("the alarm sounds", ALARM_MS) { MonitorMode.alarmSounding }
        waitUntil("the wedge is seen", WEDGE_MS) {
            "playback wedged: a stop of the player not carried out for" in DiagnosticLog.text()
        }
        // Null is what a process has that no test touched: the kill is the real one.
        assertTrue("no stand-in for the end of the process", MonitorService.processEndForTests == null)
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({ app.startService(MonitorService.acknowledgeIntent(app)) }, ACKNOWLEDGE_AFTER_MS)
        report("the alarm sounds, wedge seen, acknowledgement in $ACKNOWLEDGE_AFTER_MS ms")
    }

    /** After [wedge], in the process Android started: the alarm sounded again, the camera is back, the notice names the error. */
    @Test
    fun expectResumedAfterWedge() = step("expectResumedAfterWedge") {
        waitUntil("monitoring is connected again", RESUME_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val log = DiagnosticLog.text()
        val restarted = "started again by Android after the process ended: Resume, last crash: PlaybackWedged"
        assertTrue("F41: the log says why the process ended", restarted in log)
        assertTrue("the alarm of the outage sounded again", "alarm, cause " in log.substringAfter(restarted))
        assertTrue("N4: nothing of the old log survived", "playback wedged: a stop" !in log)
        waitUntil("the alarm ends with the camera", NOTICE_MS) { !MonitorMode.alarmSounding }
        waitUntil("the notice names the error", NOTICE_MS) { context.getString(R.string.notice_after_error) in MonitorMode.notice }
        val marker = MonitoringMarker(context)
        assertTrue("the marker still says monitoring runs", marker.wasMonitoring)
        assertEquals("the run is of the stored camera", storedCamera().id, marker.cameraId)
        assertTrue(
            "\"monitoring is restarting\" is gone",
            notifications.activeNotifications.none { it.id == RestartingNotice.NOTIFICATION_ID },
        )
    }

    /** Issue #316 with monitoring off: a start in a process whose playback is stuck. The app is in front. */
    @Test
    fun wedgeAtStart() = step("wedgeAtStart") {
        MonitorService.playbackThreadHangsForTests = true
        start(storedCamera())
        val told = context.getString(R.string.notice_start_failed_title) + ": " + context.getString(R.string.start_failed_wedged)
        waitUntil("the failed start says what to do", ALARM_MS) {
            assertFalse("F22a: no alarm for a failed start", MonitorMode.alarmSounding)
            MonitorMode.notice == told
        }
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertTrue("no stand-in for the end of the process", MonitorService.processEndForTests == null)
    }

    /** After [wedgeAtStart], in the process of the app opened anew: no hint of an interrupted run, and the start works. */
    @Test
    fun startAgain() = step("startAgain") {
        assertFalse("a new process", MonitorService.playbackThreadHangsForTests)
        assertEquals("nothing was resumed", WatchdogState.OFF, MonitorMode.state)
        assertFalse("F42: nothing was interrupted", MonitorMode.endedUnexpectedly)
        start(storedCamera())
        waitUntil("monitoring is connected", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /**
     * F42: the app was opened after its process was stopped from outside; nothing restarted it. The
     * home screen says that monitoring does not run any more and was not stopped in the app (the
     * host reads the screen itself, before this step). With `reminder=on`: no reminder of 14.3, the
     * phone did not restart.
     */
    @Test
    fun expectEndedHint() = step("expectEndedHint") {
        assertEquals("nothing restarted monitoring", WatchdogState.OFF, MonitorMode.state)
        waitUntil("the app knows monitoring ended", NOTICE_MS) { MonitorMode.endedUnexpectedly }
        DiagnosticLog.text().lines().filter { "phone restarted" in it }.forEach { report("log: $it") }
        if (arguments.getString("reminder") == "on") {
            assertFalse(
                "14.3: no reminder of a restart, the phone did not restart",
                notifications.activeNotifications.any { it.id == RestartNotice.NOTIFICATION_ID },
            )
        }
        assertTrue("F42: the marker stays until the hint is seen", MonitoringMarker(context).wasMonitoring)
        storedCamera()
        assertEquals("the stored setting survived", GRACE_S, SettingsStore(context).load().gracePeriodSeconds)
    }

    /**
     * 14.3, section 7: after a restart of the phone monitoring does not start by itself. The app was
     * opened by the host after it looked at the notification: the notification is gone, and the home
     * screen has no hint of F42 (that is for a run of this start of the phone).
     */
    @Test
    fun expectAfterReboot() = step("expectAfterReboot") {
        assertEquals("section 7: monitoring did not start by itself", WatchdogState.OFF, MonitorMode.state)
        storedCamera()
        val settings = SettingsStore(context).load()
        assertEquals("the stored setting survived", GRACE_S, settings.gracePeriodSeconds)
        assertEquals("the reminder setting survived", arguments.getString("reminder") == "on", settings.startAfterBoot)
        waitUntil("14.3: the reminder goes once the app is open", NOTICE_MS) {
            notifications.activeNotifications.none { it.id == RestartNotice.NOTIFICATION_ID }
        }
        SystemClock.sleep(SETTLE_MS)
        assertFalse("F42: no hint for a run of an earlier start of the phone", MonitorMode.endedUnexpectedly)
        DiagnosticLog.text().lines().filter { "phone restarted" in it }.forEach { report("log: $it") }
    }

    /** Marks the log before the host changes the state of the phone; monitoring must be connected. */
    @Test
    fun mark() = step("mark") {
        waitUntil("monitoring is connected", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        DiagnosticLog.add(MARK_TAG, "$MARK_LINE $case")
    }

    /**
     * Since the last [mark]: monitoring is still connected, and the watchdog saw no outage (an outage
     * is seen when no sound arrived for the detection time). With `strict=false` it only records.
     */
    @Test
    fun expectContinued() = step("expectContinued") {
        val strict = arguments.getString("strict") != "false"
        val lines = DiagnosticLog.text().lines()
        val start = lines.indexOfLast { "$MARK_TAG: $MARK_LINE" in it }
        assertTrue("the mark is in the log", start >= 0)
        val since = lines.drop(start + 1)
        val changes = since.filter { "Watchdog: " in it && (" -> " in it || "network lost" in it || "reconnect" in it) }
        changes.forEach { report("since the mark: $it") }
        report("state now ${MonitorMode.state}, alarm ${MonitorMode.alarmSounding}, ${since.size} log lines since the mark")
        if (!strict) return@step
        assertEquals("monitoring is still connected", WatchdogState.CONNECTED, MonitorMode.state)
        assertTrue("no outage since the mark: ${changes.joinToString(" | ")}", changes.none { " -> " in it || "network lost" in it })
        assertFalse("no alarm", MonitorMode.alarmSounding)
    }

    /** The outage of the camera that went away is an alarm: it sounds, and its notification stands. */
    @Test
    fun expectAlarm() = step("expectAlarm") {
        waitUntil("the alarm sounds", ALARM_MS) { MonitorMode.alarmSounding && Phone.alarmAudibleProblem().isEmpty() }
        waitUntil("the notification of the alarm stands", ALARM_STANDS_BY_MS) { alarmNotice() != null }
        assertAlarmNotice()
        assertEquals("the outage goes on", WatchdogState.ALARM, MonitorMode.state)
    }

    /**
     * F41, issue #370: in the process Android started after the old one died under that alarm, at
     * `killedAt` (epoch milliseconds of the phone). Nobody opened the app or tapped anything. The
     * outage keeps its clock, so the alarm is due at once and is heard again by itself; from
     * [ALARM_STANDS_BY_MS] after its start its notification, posted anew, and its screen stand at
     * every look. The step attaches seconds after the restart and reads the start in the app's log.
     */
    @Test
    fun expectAlarmAgain() = step("expectAlarmAgain") {
        val killedAt = checkNotNull(arguments.getString("killedAt")) { "killedAt is missing" }.toLong()
        waitUntil("the alarm is heard again", killedAt + ALARM_AGAIN_MS - System.currentTimeMillis()) {
            MonitorMode.alarmSounding && Phone.alarmAudibleProblem().isEmpty()
        }
        report("the alarm was heard at the latest ${System.currentTimeMillis() - killedAt} ms after the kill")
        val starts = alarmStarts()
        assertEquals("one alarm began in this process: $starts", 1, starts.size)
        val began = LocalTime.parse(starts.single().substringBefore(' '))
        val killed = Instant.ofEpochMilli(killedAt).atZone(ZoneId.systemDefault()).toLocalTime()
        val afterKill = Math.floorMod(Duration.between(killed, began).toMillis(), DAY_MS)
        report("the alarm began $afterKill ms after the kill, ${killedAt + afterKill - processStartedAt()} ms after the start of the process")
        assertTrue("the alarm began within $ALARM_AGAIN_MS ms of the kill: $afterKill ms", afterKill <= ALARM_AGAIN_MS)

        val judgedFrom = killedAt + afterKill + ALARM_STANDS_BY_MS
        val until = maxOf(judgedFrom, System.currentTimeMillis()) + ALARM_WATCH_MS
        var looks = 0
        while (System.currentTimeMillis() < until) {
            assertTrue("the alarm goes on sounding", MonitorMode.alarmSounding)
            val now = System.currentTimeMillis()
            val shown = notifications.activeNotifications.firstOrNull { it.id == ALARM_ID }
            if (now >= judgedFrom) {
                looks++
                val since = "${now - killedAt - afterKill} ms after it began"
                if (shown == null) throw AssertionError("issue #370: the alarm sounds without its notification, $since")
                assertTrue("the notification is a new one, $since", shown.postTime > killedAt)
                assertTrue("the alarm screen is in front, the phone is on, $since", Phone.interactive() && alarmScreenOnTop())
            }
            SystemClock.sleep(LOOK_MS)
        }
        report("$looks looks, the notification and the screen of the alarm at each")
        assertAlarmNotice()
        assertEquals("the alarm is audible", "", Phone.alarmAudibleProblem())
        assertEquals("the outage goes on", WatchdogState.ALARM, MonitorMode.state)
        assertFalse("F41: it is the alarm of the outage, not of the interruption", MonitorMode.alarmOfInterruption)
        assertEquals("still one alarm: ${alarmStarts()}", 1, alarmStarts().size)
        val log = DiagnosticLog.text()
        log.lines().filter { "resuming monitoring" in it || "alarm, cause" in it || "posted again" in it }.forEach { report("log: $it") }
        assertTrue("the service was started by Android", "started again by Android after the process ended" in log)
    }

    /**
     * F41, issue #395: the process died once too often in a row, the last time under an alarm nobody
     * acknowledged, at `killedAt`. The process Android started now resumes nothing: it says by an alarm
     * that monitoring ended. Only the sound is judged here; the host looks at the screen next, and
     * [endedAlarmStands] at the notifications.
     */
    @Test
    fun expectEndedAlarm() = step("expectEndedAlarm") {
        val killedAt = checkNotNull(arguments.getString("killedAt")) { "killedAt is missing" }.toLong()
        waitUntil("the service has decided", killedAt + ALARM_AGAIN_MS - System.currentTimeMillis()) {
            "started again by Android after the process ended: " in DiagnosticLog.text()
        }
        val decided = DiagnosticLog.text().lines().first { "started again by Android after the process ended: " in it }
        report("log: $decided")
        assertTrue("the service gives up after these deaths, it does not resume: $decided", "GiveUp" in decided)
        waitUntil("the alarm that monitoring ended is heard", killedAt + ALARM_AGAIN_MS - System.currentTimeMillis()) {
            MonitorMode.alarmSounding && Phone.alarmAudibleProblem().isEmpty()
        }
        report("the alarm was heard at the latest ${System.currentTimeMillis() - killedAt} ms after the death")
        assertEquals("the title of the alarm", context.getString(R.string.alarm_title_ended), MonitorMode.alarmTitle)
        assertEquals("the cause of the alarm", context.getString(R.string.cause_ended_repeated), MonitorMode.causeText)
        assertEquals("monitoring is off", WatchdogState.OFF, MonitorMode.state)
        assertFalse("nothing was resumed", "resuming monitoring" in DiagnosticLog.text())
    }

    /**
     * The alarm of [expectEndedAlarm] at every look over [ENDED_WATCH_MS], past the 3 s after which
     * Android 16 bundles: exactly one notification of an alarm, under the id of this one, neither
     * bundled nor made silent; beside it the notice, quiet and without an alarm screen of its own.
     */
    @Test
    fun endedAlarmStands() = step("endedAlarmStands") {
        val until = SystemClock.elapsedRealtime() + ENDED_WATCH_MS
        var looks = 0
        while (SystemClock.elapsedRealtime() < until) {
            looks++
            val shown = AppGroups.shown(notifications)
            val alarms = notifications.activeNotifications.filter { it.notification.channelId == NotificationChannels.ALARM }
            assertEquals("one notification of an alarm stands:\n$shown", 1, alarms.size)
            val alarm = alarms.single()
            assertTrue("it is the one of this alarm:\n$shown", AppGroups.isTheEndedAlarm(alarm))
            assertEquals("its title", MonitorMode.alarmTitle, alarm.notification.extras.getString(Notification.EXTRA_TITLE))
            assertNotNull("it has the alarm screen", alarm.notification.fullScreenIntent)
            assertEquals("Android did not make it silent:\n$shown", 0, alarm.notification.flags and FLAG_SILENT)
            assertTrue("Android bundled nothing:\n$shown", AppGroups.autoGrouped(notifications).isEmpty())
            val notice = notifications.activeNotifications.firstOrNull { it.id == Interruption.NOTIFICATION_ID }?.notification
                ?: throw AssertionError("the notice that monitoring ended stands beside the alarm:\n$shown")
            assertEquals("the notice is quiet", Notification.GROUP_ALERT_SUMMARY, notice.groupAlertBehavior)
            assertTrue("the notice has no alarm screen", notice.fullScreenIntent == null)
            assertTrue("the alarm goes on", MonitorMode.alarmSounding)
            SystemClock.sleep(LOOK_MS)
        }
        report("$looks looks, one notification of the alarm (11) and the quiet notice (7) at each")
        assertEquals("the alarm is audible", "", Phone.alarmAudibleProblem())
    }

    /** "Acknowledge" ends the alarm of [expectEndedAlarm]; the notice stays, monitoring stays off. */
    @Test
    fun acknowledgeEnded() = step("acknowledgeEnded") {
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is silent", 10_000) { !MonitorMode.alarmSounding && Phone.alarmPlayers().none { Phone.started(it) } }
        waitUntil("no notification of an alarm stands", ALARM_GONE_MS) {
            notifications.activeNotifications.none { it.notification.channelId == NotificationChannels.ALARM }
        }
        val until = SystemClock.elapsedRealtime() + ALARM_STAYS_AWAY_MS
        while (SystemClock.elapsedRealtime() < until) {
            val shown = AppGroups.shown(notifications)
            assertFalse("the alarm stays acknowledged", MonitorMode.alarmSounding)
            assertTrue("only the notice and its summary stand:\n$shown", notifications.activeNotifications.all { it.id in setOf(Interruption.NOTIFICATION_ID, NotificationGroups.SUMMARY_ID) })
            assertTrue("the notice stays:\n$shown", notifications.activeNotifications.any { it.id == Interruption.NOTIFICATION_ID })
            SystemClock.sleep(LOOK_MS)
        }
        assertEquals("monitoring stays off", WatchdogState.OFF, MonitorMode.state)
    }

    private fun alarmStarts(): List<String> = DiagnosticLog.text().lines().filter { "Watchdog: alarm, cause" in it }

    private fun processStartedAt(): Long =
        System.currentTimeMillis() - SystemClock.elapsedRealtime() + Process.getStartElapsedRealtime()

    /** The alarm screen is the top activity of a task of the app; the host asks Android whether it is resumed. */
    private fun alarmScreenOnTop(): Boolean = context.getSystemService(ActivityManager::class.java).appTasks
        .any { runCatching { it.taskInfo?.topActivity?.className }.getOrNull() == AlarmActivity::class.java.name }

    private fun assertAlarmNotice() {
        val notice = checkNotNull(alarmNotice()) { "issue #370: the alarm sounds without its notification" }
        report("alarm notification: \"${notice.extras.getString(Notification.EXTRA_TITLE)}\" / \"${notice.extras.getCharSequence(Notification.EXTRA_TEXT)}\"")
        assertNotNull("the notification has the alarm screen", notice.fullScreenIntent)
        assertEquals(
            "the notification has \"acknowledge\"",
            listOf(context.getString(R.string.action_acknowledge)),
            notice.actions.orEmpty().map { it.title.toString() },
        )
    }

    /** "Acknowledge" after the restart: the sound and the notification go, and the notification stays away. */
    @Test
    fun acknowledge() = step("acknowledge") {
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is silent", 10_000) { !MonitorMode.alarmSounding && Phone.alarmPlayers().none { Phone.started(it) } }
        waitUntil("the notification of the alarm is gone", ALARM_GONE_MS) { alarmNotice() == null }
        val until = SystemClock.elapsedRealtime() + ALARM_STAYS_AWAY_MS
        while (SystemClock.elapsedRealtime() < until) {
            assertFalse("the alarm stays acknowledged", MonitorMode.alarmSounding)
            assertTrue("the notification of the alarm stays away", alarmNotice() == null)
            SystemClock.sleep(LOOK_MS)
        }
        assertEquals("monitoring still runs, the outage goes on", WatchdogState.ALARM, MonitorMode.state)
        assertTrue("the notification of monitoring stands", notifications.activeNotifications.any { it.id == MONITOR_ID })
    }

    /** The camera is back: monitoring is connected again, and no alarm is left. */
    @Test
    fun expectBack() = step("expectBack") {
        waitUntil("monitoring is connected again", RESUME_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the notification of the alarm is gone", NOTICE_MS) { alarmNotice() == null }
        assertFalse("no alarm", MonitorMode.alarmSounding)
        storedCamera()
    }

    private fun alarmNotice(): Notification? = notifications.activeNotifications.firstOrNull { it.id == ALARM_ID }?.notification

    /** Ends what a case left: monitoring, an alarm, the stores, the notifications. */
    @Test
    fun cleanup() = step("cleanup") {
        if (MonitorMode.alarmSounding && MonitorMode.state == WatchdogState.OFF) {
            context.startService(MonitorService.acknowledgeIntent(context))
            waitUntil("the alarm is acknowledged", 10_000) { !MonitorMode.alarmSounding }
        }
        if (MonitorMode.state != WatchdogState.OFF) {
            context.startService(MonitorService.stopIntent(context))
            waitUntil("monitoring is off", 20_000) { MonitorMode.state == WatchdogState.OFF }
        }
        Cleanup.clearStores(context)
        notifications.cancelAll()
        MonitorMode.notice = ""
        MonitorMode.endedUnexpectedly = false
    }

    /** The stored camera and settings of [prepare]. */
    private fun store(url: String): Camera {
        SetupMarker(context).finished = true
        val defaults = AppSettings()
        val otherNames = arguments.getString("names") == "other"
        SettingsStore(context).save(
            AppSettings(
                alarmVolume = if (otherNames) AlarmVolume.ALWAYS_MAXIMUM else defaults.alarmVolume,
                otherAudioBehavior = if (otherNames) OtherAudioBehavior.DUCK_OTHER_AUDIO else defaults.otherAudioBehavior,
                callBehavior = if (otherNames) CallBehavior.DUCK else defaults.callBehavior,
                noiseVibration = if (otherNames) NoiseVibration.ALWAYS else defaults.noiseVibration,
                theme = if (otherNames) Theme.entries.first { it != defaults.theme } else defaults.theme,
                gracePeriodSeconds = arguments.getString("grace")?.toInt() ?: GRACE_S,
                detectionTimeSeconds = arguments.getString("detection")?.toInt() ?: AppSettings().detectionTimeSeconds,
                startAfterBoot = arguments.getString("reminder") == "on",
                // F8a: leaving the app must not keep it on screen in a small window.
                pictureInPicture = false,
            ),
        )
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(url)) { "the test camera has credentials" }
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = CAMERA_NAME, mainUrl = RtspUrl.redacted(url)),
            credentials = Credentials(user, password),
        )
        store.save(camera)
        store.selectedId = camera.id
        return camera
    }

    private fun start(camera: Camera) {
        // What the start button sends (MainActivity.startMonitoring), past the checks before the start.
        ContextCompat.startForegroundService(
            context,
            MonitorService.startIntent(
                context,
                camera.mainStreamUrl,
                camera.backgroundStreamUrl,
                camera.settings.audioOnlyInBackground,
                cameraId = camera.id,
            ),
        )
    }

    private fun storedCamera(): Camera {
        val store = CameraStore(context)
        val cameras = store.all()
        assertEquals("the one stored camera survived", 1, cameras.size)
        val camera = cameras.single()
        assertEquals(CAMERA_NAME, camera.settings.name)
        val url = Uri.parse(arguments.getString("cameraUrl") ?: DEFAULT_CAMERA_URL)
        assertEquals("its address survived", url.host, Uri.parse(camera.mainStreamUrl).host)
        assertNotNull("its credentials can be read", RtspUrl.credentialsIn(camera.mainStreamUrl))
        return camera
    }

    /**
     * The runner sets the default handler of uncaught exceptions back to what it saw when the
     * application was created; attached with `--no-restart` it saw nothing and sets null once the
     * step has ended. A thread puts the app's handler (CrashNote, then Android's) back right after.
     */
    private fun keepCrashHandler() {
        val app = Thread.getDefaultUncaughtExceptionHandler()
        if (app == null) {
            report("no default handler of uncaught exceptions at the start of the step")
            return
        }
        Thread {
            val deadline = SystemClock.elapsedRealtime() + HANDLER_WAIT_MS
            while (SystemClock.elapsedRealtime() < deadline) {
                val now = Thread.getDefaultUncaughtExceptionHandler()
                if (now !== app) {
                    if (now == null) Thread.setDefaultUncaughtExceptionHandler(app)
                    return@Thread
                }
                SystemClock.sleep(HANDLER_POLL_MS)
            }
        }.apply {
            name = "LifecycleSteps-handler"
            isDaemon = true
        }.start()
    }

    /** Runs a step and keeps the app's log and the state for the host, whatever the outcome. */
    private fun step(name: String, body: () -> Unit) {
        report("step $name of case $case: state ${MonitorMode.state}, alarm ${MonitorMode.alarmSounding}")
        keepCrashHandler()
        var failure: Throwable? = null
        try {
            body()
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            runCatching {
                @Suppress("DEPRECATION")
                val folder = File(context.externalMediaDirs.first(), FOLDER).apply { mkdirs() }
                File(folder, "$case.$name.txt").writeText(
                    buildString {
                        appendLine("step: $name, case: $case, outcome: ${failure?.let { "failed: ${it.message}" } ?: "passed"}")
                        appendLine("state: ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"")
                        appendLine()
                        append(DiagnosticLog.text())
                    },
                )
            }.onFailure { Log.w(TAG, "could not keep the log", it) }
        }
    }

    private fun report(line: String) = Log.i(TAG, "[$case] $line")

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val TAG = "LifecycleSteps"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val CAMERA_NAME = "Lifecycle camera"

        /** Not the default of 30 s, so that the survival of the settings shows. */
        const val GRACE_S = 45
        const val CONNECT_MS = 60_000L

        /** Android restarts a sticky service after about a second; the first connection takes seconds. */
        const val RESUME_MS = 90_000L
        const val NOTICE_MS = 20_000L

        /** The notification of the alarm (MonitorService, NOTIFICATION_ALARM). */
        const val ALARM_ID = 2

        /** The notification of the running service (MonitorService). */
        const val MONITOR_ID = 1

        /** From the kill to the alarm: Android restarts the service after a second or more. To be tightened with the measured times. */
        const val ALARM_AGAIN_MS = 30_000L

        /** The app posts the notification at most 2 s after the sound and looks once more 1 s later. */
        const val ALARM_STANDS_BY_MS = 4_000L
        const val ALARM_WATCH_MS = 6_000L
        const val ALARM_GONE_MS = 2_000L
        const val ALARM_STAYS_AWAY_MS = 4_000L

        /** Past the 3 s after a post when Android 16 looks for something to bundle, with room. */
        const val ENDED_WATCH_MS = 6_000L

        /** Hidden: `Notification.FLAG_SILENT`. */
        const val FLAG_SILENT = 0x20000
        const val LOOK_MS = 100L
        const val DAY_MS = 86_400_000L

        /** Detection time 10 s and GRACE_S, with room; a start that fails takes the grace period as well. */
        const val ALARM_MS = 120_000L
        const val WEDGE_MS = 45_000L
        const val ACKNOWLEDGE_AFTER_MS = 3_000L
        const val SETTLE_MS = 2_000L
        const val POLL_MS = 200L
        const val HANDLER_WAIT_MS = 60_000L
        const val HANDLER_POLL_MS = 10L
        const val LOG_LINES = 40
        const val MARK_TAG = "BigRun"
        const val MARK_LINE = "lifecycle mark"

        /** Below the app's media folder; e2e/big-run/lifecycle.sh fetches it. */
        const val FOLDER = "bigrun-lifecycle"
    }
}
