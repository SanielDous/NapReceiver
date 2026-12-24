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
 * Issue #350: the alarm screen closes by itself over the lock screen also when the alarm ends in
 * the very moment Android shows the screen there. In CI run 51588141339 (API 36) a `finish()` asked
 * between the screen's resume and the lock screen moving aside for it did not take: the screen
 * stayed in front, over the lock screen, until the phone was unlocked ten seconds later.
 *
 * The test lets Android open the alarm screen over the dark, locked phone, as at night, and ends
 * the alarm the way the alarm notification's button does, at a sweep of moments after the screen
 * resumed. The screen closes through its own loop (the app's own close, not a `finish()` of the
 * test). For each moment the screen must be gone within [CLOSE_MS] without unlocking, with the lock
 * screen still there, the alarm silent and its notification gone. Every moment is tried, and a
 * failure lists all moments with what happened at each, so that the window shows. No compose rule:
 * the screen's loop runs on the real clock, as on a phone.
 *
 * Not reproduced through the app's own close in CI 51602791003: the screen's loop starts with its
 * first composition, so it asked the finish only after Android had the first frame (446 to 756 ms
 * after the resume) and the screen always closed within a second. The stale screen of 51588141339
 * came from a `finish()` of the test about 50 ms after the resume, before that frame. The test
 * keeps the app's close out of that window: a check moved to `onCreate` or `onResume` would fall in.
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
            callback?.let { cb -> instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(cb) } }
            main.removeCallbacksAndMessages(null)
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
                        Phone.finishAll(AlarmActivity::class.java)
                        scenario?.close()
                        Phone.finishAll(MainActivity::class.java)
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

    /** What happened to the alarm screen at one moment of the sweep, in ms after its resume. */
    private class Moment(val offsetMs: Long) {
        @Volatile var resumedAt = 0L
        @Volatile var acknowledgedAt = 0L
        @Volatile var finishingAt = 0L
        @Volatile var pausedAt = 0L
        @Volatile var destroyedAt = 0L
        @Volatile var activity: Activity? = null
        var problem: String? = null

        private fun rel(at: Long) = if (at == 0L) "-" else "+${at - resumedAt}"

        override fun toString(): String =
            "offset $offsetMs ms: acknowledged ${rel(acknowledgedAt)}, finish asked ${rel(finishingAt)}, " +
                "paused ${rel(pausedAt)}, destroyed ${rel(destroyedAt)} -> ${problem ?: "closed"}"
    }

    /**
     * Issue #350: the alarm ends right as its screen appears over the lock screen (the button of
     * the notification, at 0 to 500 ms after the screen resumed). The screen closes by itself,
     * without unlocking, at every one of these moments.
     */
    @Test
    fun theAlarmScreenClosesOverTheLockScreenWhenTheAlarmEndsAsItAppears() {
        allowFullScreen()
        useLockScreen()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }

        val moments = OFFSETS_MS.map { offset -> Moment(offset).also { sweep(it) } }
        moments.forEach { Log.i(TAG, it.toString()) }
        val failed = moments.filter { it.problem != null }
        assertTrue(
            "the alarm screen stayed over the lock screen at ${failed.size} of ${moments.size} moments " +
                "(${failed.joinToString { "${it.offsetMs} ms" }}):\n${moments.joinToString("\n")}",
            failed.isEmpty(),
        )
    }

    /** One alarm with its screen over the dark, locked phone, ended [moment] after the screen resumed. */
    private fun sweep(moment: Moment) {
        relay().pass()
        waitUntil("the camera is back before the alarm at ${moment.offsetMs} ms", RECONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED
        }
        waitUntil("no alarm screen is left before the alarm at ${moment.offsetMs} ms", UI_MS) { alarmScreens().isEmpty() }
        Phone.screenOff()
        Phone.waitFor("the lock screen is shown", LOCK_MS) { Phone.keyguardLocked() }
        watch(moment)

        relay().cut()
        waitUntil("the alarm at ${moment.offsetMs} ms", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) {
            MonitorMode.state == WatchdogState.ALARM && MonitorMode.alarmSounding
        }
        waitUntil("Android opens the alarm screen and the alarm is acknowledged at ${moment.offsetMs} ms", UI_MS) {
            moment.acknowledgedAt != 0L
        }
        val deadline = moment.acknowledgedAt + CLOSE_MS
        while (SystemClock.elapsedRealtime() < deadline && moment.destroyedAt == 0L) SystemClock.sleep(POLL_MS)
        moment.problem = when {
            moment.destroyedAt == 0L -> "still there ${CLOSE_MS} ms after the alarm ended (resumed: ${Phone.resumed<AlarmActivity>() != null})"
            !Phone.keyguardLocked() -> "the lock screen went away"
            MonitorMode.alarmSounding -> "the alarm still sounds"
            alarmNotificationShown() -> "the alarm notification is still shown"
            else -> null
        }
        Log.i(TAG, moment.toString())
        stopWatching()
        if (moment.problem != null) {
            // Unlocking is what took the stale screen away in run 51588141339; the next moment
            // starts without it.
            Phone.screenOnAndUnlocked()
            waitUntil("the stale alarm screen goes after unlocking", UI_MS) { alarmScreens().isEmpty() }
            moment.problem = moment.problem + "; gone after unlocking"
        }
    }

    /**
     * Watches the next alarm screen: when it resumes, the alarm is acknowledged after the moment's
     * offset, on the main thread as the notification's button would reach the service; the moment
     * the screen is asked to finish, pauses and is destroyed are written down.
     */
    private fun watch(moment: Moment) {
        val cb = ActivityLifecycleCallback { activity, stage ->
            if (activity !is AlarmActivity) return@ActivityLifecycleCallback
            val now = SystemClock.elapsedRealtime()
            if (stage == Stage.RESUMED && moment.resumedAt == 0L) {
                moment.resumedAt = now
                moment.activity = activity
                val acknowledge = Runnable {
                    moment.acknowledgedAt = SystemClock.elapsedRealtime()
                    context.startService(MonitorService.acknowledgeIntent(context))
                }
                if (moment.offsetMs == 0L) {
                    acknowledge.run()
                } else {
                    main.postDelayed(acknowledge, moment.offsetMs)
                }
                watchFinishing(moment, activity)
            }
            if (stage == Stage.PAUSED && activity === moment.activity && moment.pausedAt == 0L) moment.pausedAt = now
            if (stage == Stage.DESTROYED && activity === moment.activity && moment.destroyedAt == 0L) moment.destroyedAt = now
        }
        callback = cb
        instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(cb) }
    }

    /** Writes down when the screen is first asked to finish, read every few ms on the main thread. */
    private fun watchFinishing(moment: Moment, activity: Activity) {
        main.post(
            object : Runnable {
                override fun run() {
                    if (activity.isFinishing) {
                        moment.finishingAt = SystemClock.elapsedRealtime()
                    } else if (SystemClock.elapsedRealtime() - moment.resumedAt < WATCH_FINISH_MS) {
                        main.postDelayed(this, FINISH_POLL_MS)
                    }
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

        /**
         * When the alarm ends, in ms after the screen resumed. In run 51588141339 the lock screen
         * began to move aside 240 ms after the resume and was done after 440 ms; in the test of the
         * dark phone of the same run, 330 and 555 ms. The screen's loop looks every 250 ms.
         */
        val OFFSETS_MS = listOf(0L, 50L, 100L, 150L, 200L, 300L, 500L)

        /** How long the screen may take to close after the alarm ended, without unlocking. */
        const val CLOSE_MS = 4_000L
        const val WATCH_FINISH_MS = 6_000L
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
