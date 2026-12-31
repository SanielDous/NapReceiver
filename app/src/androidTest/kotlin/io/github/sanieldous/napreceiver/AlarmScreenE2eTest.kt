package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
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
 * F24, acceptance test 14 and the alarm screen itself (`AlarmActivity`), against the test camera of
 * `e2e/start-camera.sh` through a [TcpRelay]. The first test lets Android open the screen: the phone
 * is dark and locked when the camera goes away, and nothing of the test starts the activity. The
 * others open it as the full screen intent would, on a phone in use, where Android shows the
 * notification at the top instead. Every test leaves the screen on and unlocked.
 */
@RunWith(AndroidJUnit4::class)
class AlarmScreenE2eTest {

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

    /** Set when the test allowed the full screen intent itself; taken back at the end. */
    private var fullScreenAllowedByTest = false

    /** Set when the test switched the lock screen on (without a PIN); switched off again at the end. */
    private var lockScreenOnByTest = false

    /** Set when the test unplugged the phone and set its battery level; reset at the end. */
    private var batterySetByTest = false

    /** The callback that notes when the alarm screen is created; removed at the end. */
    private var callback: ActivityLifecycleCallback? = null

    /** The test opens no activity through the rule; it finds the screens Android opened. */
    @get:Rule
    val compose = createEmptyComposeRule()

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
            Phone.screenOnAndUnlocked()
        } finally {
            if (lockScreenOnByTest) Phone.shell("locksettings set-disabled true")
            if (batterySetByTest) Phone.shell("dumpsys battery reset")
            callback?.let { cb -> instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(cb) } }
            try {
                if (MonitorMode.testAlarmSounding) context.startService(MonitorService.acknowledgeTestIntent(context))
                Cleanup.stopMonitoring(context)
            } finally {
                try {
                    relay?.close()
                } finally {
                    try {
                        Phone.finishAll(AlarmActivity::class.java)
                        scenario?.close()
                        // "Open app" may have opened the app anew, beside the scenario's.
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
        Phone.waitFor("the test alarm is over", UI_MS) { !MonitorMode.testAlarmSounding }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * F24, acceptance test 14, device step 10c: monitoring runs, the screen is off and locked as at
     * night. The camera goes away: after the grace period Android turns the screen on and opens the
     * alarm screen of the full screen intent over the lock screen, with the cause and the time. It
     * can be acknowledged without unlocking: the sound ends, the screen closes, monitoring goes on.
     */
    @Test
    fun theAlarmScreenOpensByItselfOverTheDarkLockedPhone() {
        allowFullScreen()
        useLockScreen()
        startConnected()
        Phone.screenOff()
        // The lock screen comes with the screen off: a swipe to unlock, no PIN, nothing to forget.
        Phone.waitFor("the lock screen is shown", LOCK_MS) { Phone.keyguardLocked() }
        Log.i(TAG, "screen off, lock screen shown")
        assertTrue("no alarm screen before the alarm", Phone.resumed<AlarmActivity>() == null)
        val created = watchCreation()

        relay().cut()
        waitUntil("the alarm", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
        waitUntil("Android turns the screen on and opens the alarm screen", UI_MS) {
            Phone.interactive() && Phone.resumed<AlarmActivity>() != null
        }
        assertTrue("the alarm screen stands over the lock screen", Phone.keyguardLocked())
        val log = DiagnosticLog.text()
        assertTrue("full screen allowed: $log", "full screen allowed=true" in log)
        waitUntil("the alarm sounds on the alarm stream", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
        waitForTag("alarm_acknowledge")
        // F24: the cause and the time since the camera went.
        assertTrue(MonitorMode.causeText.isNotEmpty())
        assertTrue("the cause is shown", compose.onAllNodesWithText(MonitorMode.causeText).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("alarm_since").assertExists()
        // The alarm stands beside the notification of monitoring: Android must not group the two.
        // The alarm is the app's only notification in no group (NotificationGroups), so Android
        // 13 to 15 have nothing to group, and SystemUI passes it on without the 200 ms a member
        // of a group waits there (GroupCoalescer).
        assertTrue("Android grouped the app's notifications itself during the alarm:\n${shown()}", autoGrouped().isEmpty())
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
        AppGroups.assertTheAlarmIsNoGroupMember(notifications)
        val alarm = notifications.activeNotifications.single { AppGroups.isTheMonitoringAlarm(it) }.notification
        assertTrue("the alarm notification has its full screen intent", alarm.fullScreenIntent != null)
        // From the alarm's line in the log, written just before the post, to the alarm screen.
        val toScreenMs = msBetween(alarmLineTime(), checkNotNull(created.get()) { "the alarm screen was created" })
        Log.i(TAG, "alarm to its screen over the lock screen: $toScreenMs ms")
        assertTrue("the alarm screen came $toScreenMs ms after the alarm, at most $ALARM_TO_SCREEN_MS ms", toScreenMs in 0..ALARM_TO_SCREEN_MS)

        compose.onNodeWithTag("alarm_acknowledge").performClick()
        waitUntil("the alarm sound ends", UI_MS) { !Phone.anyAlarmPlayer() && !MonitorMode.alarmSounding }
        waitUntil("the alarm screen closes", UI_MS) { Phone.resumed<AlarmActivity>() == null }
        assertTrue("acknowledged without unlocking", Phone.keyguardLocked())
        // Acknowledged is not over: monitoring runs on and the camera is still away.
        assertEquals(WatchdogState.ALARM, MonitorMode.state)
        // Nothing of the app is left on the alarm channel, also no summary Android made itself
        // (API 35, big run 51774862828: one stayed over the notification of monitoring).
        waitUntilNothingOnAlarmChannel()
        assertTrue("Android grouped the app's notifications itself:\n${shown()}", autoGrouped().isEmpty())

        relay().pass()
        waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /**
     * The alarm screen when the phone is turned (no `configChanges`: it is built anew), and F25:
     * it closes by itself when the camera comes back and the alarm falls silent.
     */
    @Test
    fun theAlarmScreenSurvivesATurnAndClosesWhenTheCameraIsBack() {
        startConnected()
        relay().cut()
        waitUntil("the alarm sounds", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.alarmSounding }
        val first = openAlarmScreen()
        waitForTag("alarm_acknowledge")

        instrumentation.runOnMainSync { first.recreate() }
        waitUntil("the alarm screen is built anew", UI_MS) { Phone.resumed<AlarmActivity>().let { it != null && it !== first } }
        assertNotSame(first, Phone.resumed<AlarmActivity>())
        waitForTag("alarm_acknowledge")
        assertTrue(
            "it still shows the alarm of the service",
            compose.onAllNodesWithText(MonitorMode.alarmTitle).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue("turning acknowledges nothing", MonitorMode.alarmSounding)
        assertTrue("the alarm sound still plays after the turn:\n${Phone.allPlayers()}", Phone.alarmSoundPlays())

        relay().pass()
        waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the alarm sound ends", UI_MS) { !Phone.anyAlarmPlayer() && !MonitorMode.alarmSounding }
        // Through the rule: it lets the screen's own loop run, whose clock it drives.
        compose.waitUntil(UI_MS) { Phone.resumed<AlarmActivity>() == null }
        // F25: the alarm notification goes; nothing of the app stays on the alarm channel.
        waitUntilNothingOnAlarmChannel()
        assertTrue("Android grouped the app's notifications itself:\n${shown()}", autoGrouped().isEmpty())
    }

    /**
     * The alarm beside a second notification that alerts: the battery warning (F28, channel
     * "Warnungen", important like the alarm's). Android 13 to 15 group neither, since the alarm is
     * the app's only notification in no group. Android 16 also bundles the members of groups
     * without a summary of one section 3 s after their post (`GroupHelper`,
     * `DELAY_FORCE_REGROUP_TIME`) and marks them silent; the battery warning stands under the
     * app's own summary of the notices, so it must bundle nothing either (issue #365).
     */
    @Test
    fun theAlarmBesideTheBatteryWarningStaysUngrouped() {
        batterySetByTest = true
        Phone.shell("dumpsys battery unplug")
        Phone.shell("dumpsys battery set level $LOW_BATTERY")
        startConnected()
        waitUntil("the battery warning", BATTERY_MS) { "$LOW_BATTERY %" in MonitorMode.batteryText }
        waitUntil("the battery warning is posted", UI_MS) { batteryWarning() != null }

        relay().cut()
        waitUntil("the alarm sounds", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.alarmSounding }
        waitUntil("the alarm is posted", UI_MS) { notifications.activeNotifications.any { AppGroups.isTheMonitoringAlarm(it) } }
        AppGroups.assertTheAlarmIsNoGroupMember(notifications)
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
        val warning = checkNotNull(batteryWarning())
        assertTrue("the battery warning stands in a group of the app:\n${shown()}", warning.notification.group != null)
        Log.i(TAG, "alarm beside the battery warning, at once:\n${shown()}\n${AppGroups.records(context.packageName)}")
        assertTrue("Android grouped the alarm and the battery warning:\n${shown()}", autoGrouped().isEmpty())

        // Past the time after which Android 16 bundled them before issue #365 (3 s by its source).
        SystemClock.sleep(REGROUP_MS + SETTLE_MS)
        Log.i(
            TAG,
            "alarm beside the battery warning, after ${REGROUP_MS + SETTLE_MS} ms (API ${Build.VERSION.SDK_INT}):\n${shown()}\n" +
                AppGroups.records(context.packageName),
        )
        // Issue #365: on every image, Android 16 included, nothing is bundled and the alarm is not
        // marked silent, which on Android 16 took a later alarm's screen.
        assertTrue("Android grouped the alarm and the battery warning:\n${shown()}", autoGrouped().isEmpty())
        AppGroups.assertTheAlarmIsNoGroupMember(notifications)
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
        val alarm = notifications.activeNotifications.single { AppGroups.isTheMonitoringAlarm(it) }.notification
        assertTrue("the alarm is not marked silent:\n${shown()}", alarm.flags and FLAG_SILENT == 0)
        assertTrue("the alarm notification has its full screen intent", alarm.fullScreenIntent != null)
        assertTrue("the alarm still sounds", MonitorMode.alarmSounding)
        assertTrue("the alarm player is there:\n${Phone.allPlayers()}", Phone.anyAlarmPlayer())

        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm sound ends", UI_MS) { !Phone.anyAlarmPlayer() && !MonitorMode.alarmSounding }
        waitUntil("the alarm notification goes", UI_MS) { notifications.activeNotifications.none { AppGroups.isTheAlarm(it) } }
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
        waitUntilNothingOnAlarmChannel()
        assertTrue("Android grouped the app's notifications itself:\n${shown()}", autoGrouped().isEmpty())
        // The channel of Android's summary from its record: the posted notification keeps the old one.
        Log.i(
            TAG,
            "battery warning after the alarm was acknowledged (API ${Build.VERSION.SDK_INT}):\n${shown()}\n" +
                AppGroups.records(context.packageName),
        )
    }

    /**
     * O12 on the alarm screen: the test alarm shows as a test and is acknowledged there; that ends
     * the test alarm only and starts nothing. "Open app" brings the app and closes the screen,
     * without acknowledging. The wake lock (N6) is held while the test alarm sounds, then released.
     */
    @Test
    fun theTestAlarmIsAcknowledgedOnItsScreenAndOpenAppBringsTheApp() {
        startTestAlarm()
        assertTrue("the test alarm holds the wake lock: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())
        openAlarmScreen()
        waitForTag("alarm_acknowledge")
        assertTrue(
            "it is said as a test",
            compose.onAllNodesWithText(context.getString(R.string.test_alarm_title)).fetchSemanticsNodes().isNotEmpty(),
        )
        compose.onNodeWithTag("alarm_acknowledge").performClick()
        waitUntil("the test alarm ends", UI_MS) { !MonitorMode.testAlarmSounding && !Phone.anyAlarmPlayer() }
        waitUntil("the alarm screen closes", UI_MS) { Phone.resumed<AlarmActivity>() == null }
        assertTrue(DiagnosticLog.text(), "test alarm ended: ACKNOWLEDGED" in DiagnosticLog.text())
        assertEquals("nothing started", WatchdogState.OFF, MonitorMode.state)
        assertFalse(MonitorMode.alarmSounding)
        waitUntil("the wake lock is released", UI_MS) { !Phone.monitorWakeLockHeld() }

        startTestAlarm()
        openAlarmScreen()
        waitForTag("alarm_acknowledge")
        compose.onNodeWithText(context.getString(R.string.action_open_app)).performClick()
        waitUntil("the app comes and the alarm screen closes", UI_MS) {
            Phone.resumed<MainActivity>() != null && Phone.resumed<AlarmActivity>() == null
        }
        assertTrue("opening the app acknowledges nothing", MonitorMode.testAlarmSounding)
        assertTrue("the alarm sound of the test still plays:\n${Phone.allPlayers()}", Phone.alarmSoundPlays())
        context.startService(MonitorService.acknowledgeTestIntent(context))
        waitUntil("the test alarm ends", UI_MS) { !MonitorMode.testAlarmSounding && !Phone.anyAlarmPlayer() }
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun waitUntilNothingOnAlarmChannel() {
        val deadline = SystemClock.elapsedRealtime() + UI_MS
        while (onAlarmChannel().isNotEmpty() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(POLL_MS)
        assertTrue("nothing of the app is left on the alarm channel:\n${shown()}", onAlarmChannel().isEmpty())
    }

    /** The app's notifications on the alarm channel, also a summary Android made for them. */
    private fun onAlarmChannel() = notifications.activeNotifications.filter { it.notification.channelId == NotificationChannels.ALARM }

    private fun autoGrouped() = AppGroups.autoGrouped(notifications)

    /** The battery warning (id 4), not the app's summary, which may stand on the same channel. */
    private fun batteryWarning() = notifications.activeNotifications.singleOrNull { it.id == BATTERY_NOTICE_ID && it.notification.channelId == NotificationChannels.WARNING }

    private fun shown(): String = AppGroups.shown(notifications)

    /** The moment the next alarm screen is created (PRE_ON_CREATE), read with the clock of the log. */
    private fun watchCreation(): AtomicReference<LocalTime?> {
        val created = AtomicReference<LocalTime?>(null)
        val cb = ActivityLifecycleCallback { activity, stage ->
            if (activity is AlarmActivity && stage == Stage.PRE_ON_CREATE) created.compareAndSet(null, LocalTime.now())
        }
        instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(cb) }
        callback = cb
        return created
    }

    /** When the service wrote "alarm, cause …", just after it started the sound and before it posted the alarm. */
    private fun alarmLineTime(): LocalTime {
        val line = DiagnosticLog.text().lines().lastOrNull { "alarm, cause " in it }
            ?: throw AssertionError("no alarm in the log:\n${DiagnosticLog.text()}")
        return LocalTime.parse(line.substringBefore(' '), LOG_TIME)
    }

    /** Milliseconds from [from] to [to], also over midnight. */
    private fun msBetween(from: LocalTime, to: LocalTime): Long {
        val ms = Duration.between(from, to).toMillis()
        return if (ms < -Duration.ofHours(12).toMillis()) ms + Duration.ofDays(1).toMillis() else ms
    }

    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    private fun startTestAlarm() {
        DiagnosticLog.clear()
        context.startService(MonitorService.testAlarmIntent(context))
        // The service writes its line after it started the player, so the sound can be heard a
        // moment before the line is there (big run, trial 8: 13 ms apart, read in between).
        waitUntil("the test alarm sounds on the alarm stream and the service says so", UI_MS) {
            MonitorMode.testAlarmSounding && Phone.alarmAudibleProblem().isEmpty() &&
                "test alarm started" in DiagnosticLog.text()
        }
        assertTrue(DiagnosticLog.text(), "test alarm started, sound available=true" in DiagnosticLog.text())
    }

    /**
     * The alarm screen of the full screen intent. On a phone in use Android shows the notification
     * at the top instead; the test then opens the same activity, as a tap on it would.
     */
    private fun openAlarmScreen(): AlarmActivity {
        Phone.resumed<AlarmActivity>()?.let { return it }
        context.startActivity(Intent(context, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var screen: AlarmActivity? = null
        waitUntil("the alarm screen opens", UI_MS) { Phone.resumed<AlarmActivity>().also { screen = it } != null }
        return checkNotNull(screen)
    }

    /**
     * Android 14 and newer let only some apps use the full screen intent; an app installed by adb
     * usually may. Where it may not, the test allows it and takes that back at the end.
     */
    private fun allowFullScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || notifications.canUseFullScreenIntent()) return
        Phone.shell("appops set ${context.packageName} $FULL_SCREEN_OP allow")
        fullScreenAllowedByTest = true
        waitUntil("the full screen intent is allowed", UI_MS) { notifications.canUseFullScreenIntent() }
    }

    /**
     * The pipeline's emulator has the lock screen switched off (`locksettings get-disabled`); the
     * test switches it on, without a PIN, and off again at the end.
     */
    private fun useLockScreen() {
        if (Phone.shell("locksettings get-disabled").trim() != "true") return
        Phone.shell("locksettings set-disabled false")
        lockScreenOnByTest = true
    }

    private fun waitForTag(tag: String) {
        // While a system window covers the app for a moment there is no screen to look at.
        waitUntil("$tag is shown", UI_MS) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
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
                "sounding ${MonitorMode.alarmSounding}, test ${MonitorMode.testAlarmSounding}, " +
                "interactive ${Phone.interactive()}, locked ${Phone.keyguardLocked()}, players:\n${Phone.allPlayers()}\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val FULL_SCREEN_OP = "USE_FULL_SCREEN_INTENT"

        const val TAG = "AlarmScreenE2eTest"
        val LOG_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

        /**
         * From the alarm to its screen over the dark lock screen. Measured before the change of
         * the groups (API 36, runs 51611713801 and 51621972965, from the alarm's sound): 277 to
         * 356 ms; with the alarm in a group of its own 535 ms (run 51780972951), SystemUI's 200 ms
         * for a member of a group. The bound is a gross net, about three times the measured, for
         * slow runners; it cannot tell those 200 ms from noise. The guard for them is structural:
         * the alarm is no member of a group (AppGroups.assertTheAlarmIsNoGroupMember). The test
         * writes the figure into the log in every run.
         */
        const val ALARM_TO_SCREEN_MS = 1_000L

        /** Android 16 bundles members of groups without a summary 3 s after their post (`DELAY_FORCE_REGROUP_TIME`). */
        const val REGROUP_MS = 3_000L

        /** Android's own, hidden: `Notification.FLAG_SILENT`, set on what Android 16 bundles. */
        const val FLAG_SILENT = 0x20000
        const val SETTLE_MS = 2_000L

        /**

         * F28: off the charger, below the app's highest threshold of the battery warning (30 %) and above

         * Android's own warning (`config_lowBatteryWarningLevel`, 20 %). At or below 20 % the SystemUI of

         * the API 36 image crashes again and again ("Unknown authority com.google.android.flipendo.api"

         * in `LowPowerWarningsController`, CI 51800436613) and starts anew with the lock screen gone.

         */

        const val BATTERY_WARNING_PERCENT = 30

        /** `MonitorService.NOTIFICATION_BATTERY`. */
        const val BATTERY_NOTICE_ID = 4

        const val LOW_BATTERY = 25
        const val BATTERY_MS = 45_000L

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5, lowBatteryPercent = BATTERY_WARNING_PERCENT)
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 10_000L
        const val CONNECT_MS = 30_000L
        const val RECONNECT_MS = 60_000L
        const val SLOW_MARGIN_MS = 15_000L

        /** How long the lock screen may take to come after the screen went off. */
        const val LOCK_MS = 5_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
    }
}
