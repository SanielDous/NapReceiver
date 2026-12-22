package io.github.sanieldous.napreceiver

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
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
import io.github.sanieldous.napreceiver.playback.RestartNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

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
 * `after` (kill, crash, update) for `expectResumed`; `strict` (true/false) for `expectContinued`.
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
        SetupMarker(context).finished = true
        SettingsStore(context).save(
            AppSettings(
                gracePeriodSeconds = GRACE_S,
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
        assertEquals("the stored setting survived", GRACE_S, SettingsStore(context).load().gracePeriodSeconds)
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
