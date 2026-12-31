package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.service.notification.StatusBarNotification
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
import io.github.sanieldous.napreceiver.playback.NotificationGroups
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicReference

/**
 * F24, F24a, F26, issue #365: Android 16 bundled the alarm with another notification of the app
 * that alerts (here the battery warning, F28) under a summary of its own and marked every bundled
 * notification silent (`Notification.FLAG_SILENT`, 0x20000). By SystemUI's source a notification
 * with that mark gets no full screen intent and no heads-up, and while Android's summary stands, a
 * new notification of that section is bundled before SystemUI sees it. Seen on API 36 (big run
 * 51793924493): a second alarm after the camera came back, and the repeat of an acknowledged alarm
 * (F26), opened no screen over the dark lock screen. With the notices under the app's own summary
 * (NotificationGroups), Android bundles nothing on any image, and both open their screen.
 *
 * The tests run on every image. They write the later alarm's flags, group key, the time to its
 * screen and what `dumpsys notification` says of the app's notifications into the log. Every test
 * leaves the screen on and unlocked.
 */
@RunWith(AndroidJUnit4::class)
class AlarmBesideBundleE2eTest {

    /** Outermost: a failed tear-down never hides the test's own failure in the report. */
    @get:Rule(order = Int.MIN_VALUE)
    val firstFailure = FirstFailureFirst()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var fullScreenAllowedByTest = false
    private var lockScreenOnByTest = false
    private var noticesChannelDeletedByTest = false
    private var callback: ActivityLifecycleCallback? = null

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
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            // The lock screen the test switched on goes first, so that unlocking cannot wait on it.
            if (lockScreenOnByTest) Phone.shell("locksettings set-disabled true")
            Phone.screenOnAndUnlocked()
        } finally {
            Phone.shell("dumpsys battery reset")
            // The channel of the notices comes back with the settings it had (it is restored, not new).
            if (noticesChannelDeletedByTest) NotificationChannels.ensure(context)
            callback?.let { cb -> instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(cb) } }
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
                        if (fullScreenAllowedByTest) Phone.shell("appops set ${context.packageName} $FULL_SCREEN_OP default")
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

    /**
     * The first alarm beside the battery warning, acknowledged; Android 16 bundles them. The camera
     * comes back, the phone goes dark and locked, the camera goes away again: the second alarm
     * must open its screen over the lock screen by itself and sound.
     */
    @Test
    fun aSecondAlarmOpensItsScreenWhileAndroidsBundleStands() {
        firstAlarmBesideTheBatteryWarningAcknowledged()

        relay().pass()
        waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        record("camera back, before the second alarm")
        darkAndLocked()
        val created = watchCreation()

        relay().cut()
        waitUntil("the second alarm", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
        expectTheScreenOverTheLock("the second alarm", created)

        // The app's summary goes with the last notice: on the charger the battery warning goes.
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the second alarm notification goes", UI_MS) { alarm() == null }
        Phone.shell("dumpsys battery set ac 1")
        waitUntil("the battery warning goes on the charger", BATTERY_MS) { warning() == null }
        waitUntil("the app's summary goes with the last notice", UI_MS) { AppGroups.summary(notifications) == null }
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
    }

    /**
     * Review of #366: the channel "Hinweise" switched off. The summary stands on the channel of the
     * notice it was posted for (here the battery warning's), so it stays, Android bundles nothing,
     * and the second alarm opens its screen. The emulator cannot switch a channel off as the user
     * does; the test deletes it, which takes what stands on it away and drops every later post on it
     * as a switched-off channel does (`NotificationManagerService` finds no channel). With the
     * summary on "Hinweise", the battery warning would stand without it and be bundled with the
     * alarm after 3 s (issue #365). The channel is restored in the tear-down.
     */
    @Test
    fun aSecondAlarmOpensItsScreenWhileTheNoticesChannelIsOff() {
        firstAlarmBesideTheBatteryWarningAcknowledged {
            notifications.deleteNotificationChannel(NotificationChannels.NOTICES)
            noticesChannelDeletedByTest = true
            assertTrue("the channel of the notices is gone", notifications.getNotificationChannel(NotificationChannels.NOTICES) == null)
            val summary = AppGroups.summary(notifications)
            assertTrue(
                "the summary stands on the battery warning's channel:\n${AppGroups.shown(notifications)}",
                summary?.notification?.channelId == NotificationChannels.WARNING,
            )
        }

        relay().pass()
        waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        record("camera back, before the second alarm, channel of the notices off")
        darkAndLocked()
        val created = watchCreation()

        relay().cut()
        waitUntil("the second alarm", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
        expectTheScreenOverTheLock("the second alarm with the channel of the notices off", created)
        assertTrue(
            "the channel of the notices stayed off for the whole test",
            notifications.getNotificationChannel(NotificationChannels.NOTICES) == null,
        )
    }

    /**
     * F26 with the shortest repeat (1 minute): the first alarm beside the battery warning,
     * acknowledged; Android 16 bundles them. The camera stays away, the phone goes dark and locked:
     * the repeat must open its screen over the lock screen by itself and sound.
     */
    @Test
    fun theRepeatOpensItsScreenWhileAndroidsBundleStands() {
        val acknowledgedAt = firstAlarmBesideTheBatteryWarningAcknowledged()
        darkAndLocked()
        val created = watchCreation()

        val wait = REPEAT_MS - (SystemClock.elapsedRealtime() - acknowledgedAt) + REPEAT_MARGIN_MS
        waitUntil("the repeat sounds", wait) { MonitorMode.alarmSounding }
        expectTheScreenOverTheLock("the repeat", created)
    }

    /** Returns when the alarm was acknowledged (elapsed realtime). [beforeAlarm] runs once the battery warning stands. */
    private fun firstAlarmBesideTheBatteryWarningAcknowledged(beforeAlarm: () -> Unit = {}): Long {
        allowFullScreen()
        Phone.shell("dumpsys battery unplug")
        Phone.shell("dumpsys battery set level $LOW_BATTERY")
        startConnected()
        waitUntil("the battery warning", BATTERY_MS) { "$LOW_BATTERY %" in MonitorMode.batteryText }
        waitUntil("the battery warning is posted", UI_MS) { warning() != null }
        AppGroups.assertNoNoticeWithoutSummary(notifications)
        beforeAlarm()

        relay().cut()
        waitUntil("the first alarm sounds", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.alarmSounding }
        waitUntil("the first alarm is posted", UI_MS) { alarm() != null }
        record("first alarm, at once")
        // Android 16 bundled them some seconds after the post before issue #365 (3 s by its source;
        // within 5 s seen). Now nothing may be bundled on any image.
        val bundled = waitFor(BUNDLE_MS) { androidsSummary() != null }
        record("first alarm, after waiting up to $BUNDLE_MS ms for Android's bundle: bundled=$bundled")
        assertTrue("Android bundles nothing (issue #365):\n${AppGroups.shown(notifications)}\n${appRecords()}", AppGroups.autoGrouped(notifications).isEmpty())
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
        assertTrue("the first alarm is not marked silent:\n${AppGroups.shown(notifications)}", checkNotNull(alarm()).notification.flags and FLAG_SILENT == 0)

        context.startService(MonitorService.acknowledgeIntent(context))
        val acknowledgedAt = SystemClock.elapsedRealtime()
        waitUntil("the first alarm sound ends", UI_MS) { !Phone.anyAlarmPlayer() && !MonitorMode.alarmSounding }
        waitUntil("the first alarm notification goes", UI_MS) { alarm() == null }
        SystemClock.sleep(SETTLE_MS)
        record("first alarm acknowledged: Android's summary stands=${androidsSummary() != null}")
        assertTrue("Android bundles nothing after the acknowledge:\n${AppGroups.shown(notifications)}", AppGroups.autoGrouped(notifications).isEmpty())
        return acknowledgedAt
    }

    private fun expectTheScreenOverTheLock(which: String, created: AtomicReference<LocalTime?>) {
        // At first sight, before anything else can change it.
        val first = waitFor(UI_MS) { alarm() != null }
        record("$which, at first sight (posted=$first)")
        alarm()?.let { assertTrue("$which is not marked silent:\n${AppGroups.shown(notifications)}", it.notification.flags and FLAG_SILENT == 0) }
        val opened = waitFor(UI_MS) { Phone.interactive() && Phone.resumed<AlarmActivity>() != null }
        record("$which, after waiting for its screen (opened=$opened)")
        assertTrue(
            "$which opens its screen over the lock screen by itself while Android's bundle stood " +
                "(API ${Build.VERSION.SDK_INT}):\n${AppGroups.shown(notifications)}\n${appRecords()}",
            opened,
        )
        assertTrue("$which's screen stands over the lock screen", Phone.keyguardLocked())
        val screenAt = checkNotNull(created.get()) { "the alarm screen was created" }
        Log.i(TAG, "$which to its screen over the lock screen: ${msBetween(alarmLineTime(), screenAt)} ms")
        waitUntil("$which sounds on the alarm stream", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
    }

    private fun darkAndLocked() {
        useLockScreen()
        Phone.screenOff()
        waitUntil("the lock screen is shown", LOCK_MS) { Phone.keyguardLocked() }
        assertTrue("no alarm screen before the alarm", Phone.resumed<AlarmActivity>() == null)
    }

    /** Writes what the app's notifications look like, by the app's view and by `dumpsys notification`. */
    private fun record(moment: String) {
        Log.i(TAG, "$moment (API ${Build.VERSION.SDK_INT}):\n${AppGroups.shown(notifications)}")
        Log.i(TAG, "$moment, dumpsys notification:\n${appRecords()}")
        AppGroups.assertNoNoticeWithoutSummary(notifications)
    }

    /**
     * The lines of `dumpsys notification` about the app's notifications: Android's record of a
     * summary carries the channel Android moved it to, which the posted notification does not say.
     */
    private fun appRecords(): String {
        val out = StringBuilder()
        var inApp = false
        for (line in Phone.shell("dumpsys notification --noredact").lines()) {
            if ("NotificationRecord(" in line) inApp = context.packageName in line
            if (inApp && RECORD_FIELDS.any { it in line }) out.append(line.trim()).append('\n')
        }
        return out.toString().ifEmpty { "(no record of the app)" }
    }

    private fun alarm(): StatusBarNotification? = notifications.activeNotifications.firstOrNull { AppGroups.isTheMonitoringAlarm(it) }

    private fun warning(): StatusBarNotification? =
        notifications.activeNotifications.firstOrNull { it.notification.channelId == NotificationChannels.WARNING && it.id != NotificationGroups.SUMMARY_ID }

    private fun androidsSummary(): StatusBarNotification? =
        notifications.activeNotifications.firstOrNull { it.notification.flags and FLAG_AUTOGROUP_SUMMARY != 0 }

    private fun watchCreation(): AtomicReference<LocalTime?> {
        val created = AtomicReference<LocalTime?>(null)
        val cb = ActivityLifecycleCallback { activity, stage ->
            if (activity is AlarmActivity && stage == Stage.PRE_ON_CREATE) created.compareAndSet(null, LocalTime.now())
        }
        instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(cb) }
        callback = cb
        return created
    }

    private fun alarmLineTime(): LocalTime {
        val line = DiagnosticLog.text().lines().lastOrNull { "alarm, cause " in it }
            ?: throw AssertionError("no alarm in the log:\n${DiagnosticLog.text()}")
        return LocalTime.parse(line.substringBefore(' '), LOG_TIME)
    }

    private fun msBetween(from: LocalTime, to: LocalTime): Long {
        val ms = Duration.between(from, to).toMillis()
        return if (ms < -Duration.ofHours(12).toMillis()) ms + Duration.ofDays(1).toMillis() else ms
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    private fun allowFullScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || notifications.canUseFullScreenIntent()) return
        Phone.shell("appops set ${context.packageName} $FULL_SCREEN_OP allow")
        fullScreenAllowedByTest = true
        waitUntil("the full screen intent is allowed", UI_MS) { notifications.canUseFullScreenIntent() }
    }

    private fun useLockScreen() {
        if (lockScreenOnByTest || Phone.shell("locksettings get-disabled").trim() != "true") return
        Phone.shell("locksettings set-disabled false")
        lockScreenOnByTest = true
    }

    /** Whether [condition] became true within [timeoutMs]; no failure of its own. */
    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(POLL_MS)
        }
        return condition()
    }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        if (waitFor(timeoutMs, condition)) return
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "sounding ${MonitorMode.alarmSounding}, interactive ${Phone.interactive()}, locked ${Phone.keyguardLocked()}\n" +
                AppGroups.shown(notifications) + "\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val FULL_SCREEN_OP = "USE_FULL_SCREEN_INTENT"
        const val TAG = "AlarmBesideBundleE2eTest"
        val LOG_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

        /** Android's own, hidden: `Notification.FLAG_AUTOGROUP_SUMMARY` and `Notification.FLAG_SILENT`. */
        const val FLAG_AUTOGROUP_SUMMARY = 0x400
        const val FLAG_SILENT = 0x20000

        /** What `dumpsys notification` says of a record that matters here. */
        val RECORD_FIELDS = listOf("NotificationRecord(", "key=", "groupKey=", "flags=", "mId=", "channel", "importance=", "mSound")

        /** T3: the shortest times the settings allow, and the shortest repeat (F26). */
        val SHORT = AppSettings(
            detectionTimeSeconds = 3,
            gracePeriodSeconds = 10,
            maxReconnectDelaySeconds = 5,
            alarmRepeatMinutes = 1,
            lowBatteryPercent = BATTERY_WARNING_PERCENT,
        )
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 10_000L
        const val CONNECT_MS = 30_000L
        const val RECONNECT_MS = 60_000L
        const val SLOW_MARGIN_MS = 15_000L
        const val REPEAT_MS = 60_000L
        const val REPEAT_MARGIN_MS = 15_000L

        /**

         * F28: off the charger, below the app's highest threshold of the battery warning (30 %) and above

         * Android's own warning (`config_lowBatteryWarningLevel`, 20 %). At or below 20 % the SystemUI of

         * the API 36 image crashes again and again ("Unknown authority com.google.android.flipendo.api"

         * in `LowPowerWarningsController`, CI 51800436613) and starts anew with the lock screen gone.

         */

        const val BATTERY_WARNING_PERCENT = 30

        const val LOW_BATTERY = 25
        const val BATTERY_MS = 45_000L

        /** Android 16 bundled 3 s after the post by its source; seen within 5 s. */
        const val BUNDLE_MS = 8_000L
        const val SETTLE_MS = 2_000L
        const val LOCK_MS = 5_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
    }
}
