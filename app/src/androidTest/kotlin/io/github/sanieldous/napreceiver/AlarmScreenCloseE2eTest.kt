package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewTreeObserver
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #350: the alarm screen over the lock screen, when what it shows is over as it appears.
 *
 * In CI run 51588141339 (API 36) a test called `finish()` on the alarm screen about 50 ms after
 * Android resumed it over the lock screen, before its first frame. The screen stayed in front until
 * the phone was unlocked ten seconds later. Why that finish stayed pending is not known; it is one
 * sample.
 *
 * The app finishes the screen by itself only in the screen's own loop, which waits for the first draw
 * of its window ([FirstDraw]). Until issue #425 it checked as soon as its content was composed, and
 * in one of 140 tries that came before the first draw (big run 53105396451, API 33). That order is
 * made certain in [AlarmScreenFirstDrawTest], which holds the draw back; here it is left to Android,
 * over the lock screen. This test lets Android open the screen over the dark, locked phone, as at night, and
 * ends the alarm in three ways:
 *
 * - [Way.EARLY], the case of #350: the alarm is over before the screen is even created. In the
 *   callback before `onCreate` the test clears the flag the screen reads (`alarmSounding`), as the
 *   service would on an acknowledge a moment earlier, and sends that acknowledge; the service's
 *   command alone would reach the main thread behind the launch and might come after the first
 *   frame. Repeated, so that most tries are with a warm process.
 * - [Way.LATE]: the acknowledge of the notification's button, 500 ms after the resume, on a screen
 *   that is shown (the control).
 * - [Way.CAMERA]: the way to the camera opens as the screen resumes; the camera comes back some
 *   seconds later, and F25 silences the alarm.
 *
 * For each try the test records when the alarm was silent, the screen's first draw (and whether it
 * was silent and already finishing then), when the screen was seen finishing (read every few ms on
 * the main thread, so a little late), paused and destroyed. Each try must show: the screen drawn
 * before it was finished; for [Way.EARLY], the alarm silent before that first draw (else the try did
 * not test the case and fails); the screen destroyed within [CLOSE_MS] of the silence, without
 * unlocking; the lock screen still there, the alarm silent, its notification gone, and for an
 * acknowledge the service's own log line of it. "First draw" is the start of the window's first
 * draw pass on the main thread, not the frame the system counts as shown. All tries run,
 * and a failure lists them all. No compose rule: the screen's loop runs on the real clock.
 *
 * A finish before the first draw fails the try even when the screen then closes: that is the moment
 * of the one stale screen seen so far.
 */
@RunWith(AndroidJUnit4::class)
class AlarmScreenCloseE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var callback: ActivityLifecycleCallback? = null
    private var fullScreenAllowedByTest = false
    private var lockScreenOnByTest = false

    @Before
    fun setUp() {
        Phone.screenOnAndUnlocked()
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SettingsStore(context).save(SHORT)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        notifications.cancelAll()
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            stopWatching()
            Phone.screenOnAndUnlocked()
        } finally {
            if (lockScreenOnByTest) Phone.shell("locksettings set-disabled true")
            try {
                Cleanup.stopMonitoring(context)
            } finally {
                try {
                    relay?.close()
                } finally {
                    try {
                        Cleanup.closeScreens(scenario)
                        if (fullScreenAllowedByTest) {
                            Phone.shell("appops set ${context.packageName} $FULL_SCREEN_OP default")
                        }
                    } finally {
                        Cleanup.clearStores(context)
                        notifications.cancelAll()
                        MonitorMode.notice = ""
                    }
                }
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    private enum class Way { EARLY, LATE, CAMERA }

    /** What happened in one try. Times in ms of `elapsedRealtime`; 0 = not (yet) seen. */
    private class Moment(val way: Way, val index: Int) {
        @Volatile var createdAt = 0L
        @Volatile var resumedAt = 0L
        @Volatile var silencedAt = 0L
        @Volatile var firstDrawAt = 0L
        @Volatile var silentAtFirstDraw: Boolean? = null
        @Volatile var finishingAtFirstDraw: Boolean? = null
        @Volatile var finishingSeenAt = 0L
        @Volatile var pausedAt = 0L
        @Volatile var destroyedAt = 0L
        @Volatile var activity: Activity? = null
        val problems = mutableListOf<String>()

        private fun rel(at: Long) = if (at == 0L || createdAt == 0L) "-" else "+${at - createdAt}"

        override fun toString(): String =
            "try $index $way (ms after the screen's creation): resumed ${rel(resumedAt)}, silenced ${rel(silencedAt)}, " +
                "first draw ${rel(firstDrawAt)} (silent $silentAtFirstDraw, finishing $finishingAtFirstDraw), " +
                "finishing seen ${rel(finishingSeenAt)}, paused ${rel(pausedAt)}, destroyed ${rel(destroyedAt)}" +
                " -> " + (if (problems.isEmpty()) "closed" else problems.joinToString("; "))
    }

    /**
     * Issue #350: the alarm is over before its screen is created (four tries, three with a warm
     * process), is acknowledged on the shown screen, or ends as the camera comes back. Each time the
     * screen closes by itself over the lock screen, never before it was drawn.
     */
    @Test
    fun theAlarmScreenClosesOverTheLockScreenWhenTheAlarmEndsAsItAppears() {
        allowFullScreen()
        useLockScreen()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }

        val moments = WAYS.mapIndexed { index, way -> Moment(way, index + 1).also { attempt(it) } }
        moments.forEach { Log.i(TAG, it.toString()) }
        val failed = moments.filter { it.problems.isNotEmpty() }
        assertTrue(
            "${failed.size} of ${moments.size} tries failed (${failed.joinToString { "${it.index} ${it.way}" }}):\n" +
                moments.joinToString("\n"),
            failed.isEmpty(),
        )
    }

    /** One alarm with its screen over the dark, locked phone, ended in [moment]'s way. */
    private fun attempt(moment: Moment) {
        val name = "try ${moment.index} ${moment.way}"
        relay().pass()
        waitUntil("the camera is back before $name", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("no alarm screen is left before $name", UI_MS) { alarmScreens().isEmpty() }
        Phone.screenOff()
        Phone.waitFor("the lock screen is shown", LOCK_MS) { Phone.keyguardLocked() }
        watch(moment)
        // Only this try's lines, so that its acknowledge can be read from the service's log.
        DiagnosticLog.clear()

        relay().cut()
        // The callback may end the alarm as soon as the screen comes: the screen counts as well.
        waitUntil("the alarm of $name", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) {
            moment.createdAt != 0L || (MonitorMode.state == WatchdogState.ALARM && MonitorMode.alarmSounding)
        }
        waitUntil("Android opens the alarm screen for $name", UI_MS) { moment.createdAt != 0L }
        waitUntil("the alarm of $name falls silent", if (moment.way == Way.CAMERA) RECONNECT_MS else UI_MS) {
            moment.silencedAt != 0L
        }
        val deadline = moment.silencedAt + CLOSE_MS
        while (SystemClock.elapsedRealtime() < deadline && moment.destroyedAt == 0L) SystemClock.sleep(POLL_MS)

        if (moment.destroyedAt == 0L) {
            moment.problems += "still there $CLOSE_MS ms after the alarm fell silent (resumed: ${Phone.resumed<AlarmActivity>() != null})"
        }
        if (moment.firstDrawAt == 0L) moment.problems += "never drawn"
        if (moment.finishingAtFirstDraw == true) moment.problems += "finished before its first draw"
        if (moment.way == Way.EARLY && moment.silentAtFirstDraw != true) {
            moment.problems += "the alarm was not silent before the first draw: the case of #350 was not tested"
        }
        if (!Phone.keyguardLocked()) moment.problems += "the lock screen went away"
        if (MonitorMode.alarmSounding) moment.problems += "the alarm still sounds"
        if (moment.way != Way.CAMERA) {
            // EARLY cleared the flag itself: that the service took the acknowledge shows in its log.
            val logUntil = SystemClock.elapsedRealtime() + UI_MS
            while (ACKNOWLEDGED !in DiagnosticLog.text() && SystemClock.elapsedRealtime() < logUntil) SystemClock.sleep(POLL_MS)
            if (ACKNOWLEDGED !in DiagnosticLog.text()) moment.problems += "the service never logged \"$ACKNOWLEDGED\""
        }
        // The service's acknowledge or the camera's return takes the notification away a moment later.
        val notificationUntil = SystemClock.elapsedRealtime() + UI_MS
        while (alarmNotificationShown() && SystemClock.elapsedRealtime() < notificationUntil) SystemClock.sleep(POLL_MS)
        if (alarmNotificationShown()) moment.problems += "the alarm notification is still shown"
        Log.i(TAG, moment.toString())
        stopWatching()
        if (moment.destroyedAt == 0L) {
            // Unlocking took the stale screen away in run 51588141339; the next try starts without it.
            Phone.screenOnAndUnlocked()
            waitUntil("the stale alarm screen goes after unlocking", UI_MS) { alarmScreens().isEmpty() }
            moment.problems += "gone after unlocking"
        }
    }

    /**
     * Watches the next alarm screen: ends the alarm in the moment's way, and writes down the first
     * draw, the silence, the finish, the pause and the destruction of that screen.
     */
    private fun watch(moment: Moment) {
        val cb = ActivityLifecycleCallback { activity, stage ->
            if (activity !is AlarmActivity) return@ActivityLifecycleCallback
            val now = SystemClock.elapsedRealtime()
            if (stage == Stage.PRE_ON_CREATE && moment.createdAt == 0L) {
                moment.createdAt = now
                moment.activity = activity
                if (moment.way == Way.EARLY) {
                    // Before the screen exists: what the service's acknowledge sets, then that acknowledge.
                    MonitorMode.alarmSounding = false
                    context.startService(MonitorService.acknowledgeIntent(context))
                }
                poll(moment, activity)
            }
            if (activity !== moment.activity) return@ActivityLifecycleCallback
            if (stage == Stage.CREATED) watchFirstDraw(moment, activity)
            if (stage == Stage.RESUMED && moment.resumedAt == 0L) {
                moment.resumedAt = now
                when (moment.way) {
                    Way.LATE -> main.postDelayed({ context.startService(MonitorService.acknowledgeIntent(context)) }, LATE_MS)
                    Way.CAMERA -> relay().pass()
                    Way.EARLY -> Unit
                }
            }
            if (stage == Stage.PAUSED && moment.pausedAt == 0L) moment.pausedAt = now
            if (stage == Stage.DESTROYED && moment.destroyedAt == 0L) moment.destroyedAt = now
        }
        callback = cb
        instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(cb) }
    }

    /** The first draw of the screen's window, with what held at that moment. */
    private fun watchFirstDraw(moment: Moment, activity: Activity) {
        val decor = activity.window.decorView
        val listener = object : ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                if (moment.firstDrawAt != 0L) return
                moment.firstDrawAt = SystemClock.elapsedRealtime()
                moment.silentAtFirstDraw = !MonitorMode.alarmSounding
                moment.finishingAtFirstDraw = activity.isFinishing
                val self = this
                // A draw listener must not be removed while it is called. Ask the view again: the
                // observer it had before it was attached was merged into the window's.
                main.post { decor.viewTreeObserver.takeIf { it.isAlive }?.removeOnDrawListener(self) }
            }
        }
        decor.viewTreeObserver.addOnDrawListener(listener)
    }

    /** Every few ms on the main thread: when the alarm is silent and when the screen is finishing. */
    private fun poll(moment: Moment, activity: Activity) {
        main.post(
            object : Runnable {
                override fun run() {
                    val now = SystemClock.elapsedRealtime()
                    if (moment.silencedAt == 0L && !MonitorMode.alarmSounding) moment.silencedAt = now
                    if (moment.finishingSeenAt == 0L && activity.isFinishing) moment.finishingSeenAt = now
                    val done = moment.destroyedAt != 0L || now - moment.createdAt > WATCH_MS
                    if (!done) main.postDelayed(this, FINISH_POLL_MS)
                }
            },
        )
    }

    private fun stopWatching() {
        callback?.let { cb -> instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(cb) } }
        callback = null
        main.removeCallbacksAndMessages(null)
    }

    /** The alarm screens that still live, in any stage but destroyed. */
    private fun alarmScreens(): List<Activity> =
        Stage.values().filter { it != Stage.DESTROYED }.flatMap { Phone.activitiesIn(it) }.filterIsInstance<AlarmActivity>()

    private fun alarmNotificationShown(): Boolean =
        notifications.activeNotifications.any { it.notification.channelId == NotificationChannels.ALARM }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun allowFullScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || notifications.canUseFullScreenIntent()) return
        Phone.shell("appops set ${context.packageName} $FULL_SCREEN_OP allow")
        fullScreenAllowedByTest = true
        waitUntil("the full screen intent is allowed", UI_MS) { notifications.canUseFullScreenIntent() }
    }

    /** The pipeline's emulator has the lock screen switched off; the test switches it on, without a PIN. */
    private fun useLockScreen() {
        if (Phone.shell("locksettings get-disabled").trim() != "true") return
        Phone.shell("locksettings set-disabled false")
        lockScreenOnByTest = true
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "sounding ${MonitorMode.alarmSounding}, interactive ${Phone.interactive()}, " +
                "locked ${Phone.keyguardLocked()}\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val FULL_SCREEN_OP = "USE_FULL_SCREEN_INTENT"
        const val TAG = "AlarmScreenCloseE2eTest"

        /** The service's line for an acknowledge of a real alarm (`MonitorService.acknowledgeAlarm`). */
        const val ACKNOWLEDGED = "alarm acknowledged"

        /** The tries in order: the first is the first alarm screen of this test, the others are warm. */
        val WAYS = listOf(Way.EARLY, Way.EARLY, Way.LATE, Way.EARLY, Way.CAMERA, Way.EARLY)

        /** The acknowledge of [Way.LATE], after the resume. */
        const val LATE_MS = 500L

        /** How long the screen may take to close after the alarm fell silent, without unlocking. */
        const val CLOSE_MS = 4_000L
        const val WATCH_MS = 90_000L
        const val FINISH_POLL_MS = 5L

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 10_000L
        const val CONNECT_MS = 30_000L
        const val RECONNECT_MS = 60_000L
        const val SLOW_MARGIN_MS = 15_000L
        const val LOCK_MS = 5_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 20L
        const val LOG_LINES = 40
    }
}
