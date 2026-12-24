package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The alarm of the service as the phone sees it, against the test camera of `e2e/start-camera.sh`
 * through a [TcpRelay]: F26, an acknowledged alarm comes again while the camera stays away; N6,
 * the service holds its wake lock from the start to the end of monitoring; F23 and acceptance test
 * 8, the alarm sounds on the alarm stream with "Do not disturb" on. The sound is read from
 * Android's list of active playbacks ([Phone]), not from the flag of the app.
 */
@RunWith(AndroidJUnit4::class)
class AlarmRepeatE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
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
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                try {
                    // A test that ended in an alarm leaves the screen of the alarm open.
                    Phone.finishAll(AlarmActivity::class.java)
                    scenario?.close()
                } finally {
                    Cleanup.clearStores(context)
                    notifications.cancelAll()
                    MonitorMode.notice = ""
                }
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * F26 with the shortest repeat the settings allow (1 minute), N6 along the way. The camera goes
     * away, the alarm sounds and is acknowledged: the sound ends, the alarm notification goes, and
     * the attempts go on. The camera stays away: one minute after the acknowledgement, not before,
     * the service starts the alarm sound again and posts the alarm notification again. The wake
     * lock is held connected, during the outage, during the alarm and after the acknowledgement,
     * and released once monitoring is stopped.
     */
    @Test
    fun anAcknowledgedAlarmSoundsAgainWhileTheCameraStaysAway() {
        startConnected()
        assertTrue("connected, the wake lock is held: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())

        val cutAt = SystemClock.elapsedRealtime()
        relay().cut()
        waitUntil("the outage is seen", DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        assertTrue("during the outage, the wake lock is held: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())
        waitUntil("the alarm", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
        assertTrue("the alarm waited for the grace period", SystemClock.elapsedRealtime() - cutAt >= GRACE_MS - CLOCK_TOLERANCE_MS)
        waitUntil("the alarm sounds on the alarm stream", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
        assertTrue("during the alarm, the wake lock is held: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())
        waitUntil("the alarm notification is shown", UI_MS) { alarmNotification() != null }

        val acknowledgedAt = SystemClock.elapsedRealtime()
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm sound ends", UI_MS) { !Phone.anyAlarmPlayer() }
        assertFalse(MonitorMode.alarmSounding)
        waitUntil("the alarm notification goes", UI_MS) { alarmNotification() == null }
        // Acknowledged is not over: the camera is still away, and the app goes on trying.
        assertEquals(WatchdogState.ALARM, MonitorMode.state)
        assertTrue("after the acknowledgement, the wake lock is held: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())
        val attemptsAtAcknowledge = attemptLines()

        // Silent until the repeat is due: watched, not slept, so a sound too early fails at once.
        while (SystemClock.elapsedRealtime() - acknowledgedAt < REPEAT_MS - EARLY_TOLERANCE_MS) {
            assertFalse("no alarm sound before the repeat is due: ${DiagnosticLog.text()}", Phone.anyAlarmPlayer())
            SystemClock.sleep(POLL_MS)
        }
        waitUntil("the alarm sounds again", REPEAT_MARGIN_MS + EARLY_TOLERANCE_MS) { Phone.alarmSoundPlays() }
        val repeatedAfterMs = SystemClock.elapsedRealtime() - acknowledgedAt
        assertTrue("the repeat came after $repeatedAfterMs ms, not before a minute", repeatedAfterMs >= REPEAT_MS - EARLY_TOLERANCE_MS)
        val problem = Phone.alarmAudibleProblem()
        assertTrue("the repeated alarm sounds on the alarm stream: $problem", problem.isEmpty())
        waitUntil("the service says the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
        waitUntil("the alarm notification is back", UI_MS) { alarmNotification() != null }
        val log = DiagnosticLog.text()
        assertEquals("two alarms of the service: $log", 2, log.lines().count { "alarm, cause " in it })
        assertFalse("the player said the alarm sound did not play: $log", "alarm sound is not playing" in log)
        assertTrue("the attempts went on after the acknowledgement: $log", attemptLines() > attemptsAtAcknowledge)
        assertTrue("during the repeated alarm, the wake lock is held: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())

        Cleanup.stopMonitoring(context)
        waitUntil("the alarm sound ends with monitoring", UI_MS) { !Phone.anyAlarmPlayer() }
        waitUntil("the wake lock is released after the stop", UI_MS) { !Phone.monitorWakeLockHeld() }
    }

    /**
     * F23, acceptance test 8: with "Do not disturb" on (priority only, which lets alarms through,
     * as Android does by default), the alarm of an outage plays on the alarm stream and is not
     * muted. A sound on any other usage (media, notification, ringtone) would be silenced by it.
     * Do not disturb is switched off again in every case.
     */
    @Test
    fun theAlarmSoundsWithDoNotDisturbOn() {
        startConnected()
        // The pipeline's emulator has it off; switched off at the end, as it was.
        assertEquals("Do not disturb is off before the test", "0", Phone.shell("settings get global zen_mode").trim())
        try {
            Phone.shell("cmd notification set_dnd priority")
            waitUntil("Do not disturb is on", UI_MS) {
                notifications.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY
            }
            val policy = notifications.notificationPolicy
            assertTrue(
                "the emulator's Do not disturb lets alarms through: $policy",
                policy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS != 0,
            )
            relay().cut()
            waitUntil("the alarm", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
            waitUntil("the alarm sounds on the alarm stream, not muted", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
            // Held a few seconds: Do not disturb mutes a player that starts, a moment after it starts.
            val end = SystemClock.elapsedRealtime() + HOLD_MS
            while (SystemClock.elapsedRealtime() < end) {
                val problem = Phone.alarmAudibleProblem()
                assertTrue("the alarm keeps sounding with Do not disturb: $problem", problem.isEmpty())
                SystemClock.sleep(POLL_MS)
            }
            waitUntil("the alarm notification is posted", UI_MS) { alarmNotification() != null }
            context.startService(MonitorService.acknowledgeIntent(context))
            waitUntil("the alarm sound ends", UI_MS) { !Phone.anyAlarmPlayer() }
        } finally {
            Phone.shell("cmd notification set_dnd off")
            waitUntil("Do not disturb is off again", UI_MS) {
                notifications.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
            }
        }
        assertFalse(DiagnosticLog.text(), "alarm sound is not playing" in DiagnosticLog.text())
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    private fun alarmNotification(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ALARM_ID }?.notification
            ?.takeIf { it.category == Notification.CATEGORY_ALARM }

    private fun attemptLines(): Int = DiagnosticLog.text().lines().count { "reconnect attempt " in it }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "sounding ${MonitorMode.alarmSounding}, players:\n${Phone.allPlayers()}\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val NOTIFICATION_ALARM_ID = 2

        /** T3: the shortest detection time, grace period and repeat the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5, alarmRepeatMinutes = 1)
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 10_000L
        const val REPEAT_MS = 60_000L

        /**
         * The test takes the time of the acknowledgement before it sends it, so the service's own
         * minute ends later than the test's; a second covers the tick of the watchdog.
         */
        const val EARLY_TOLERANCE_MS = 1_000L

        /** After the minute: a tick of the watchdog and the start of the player, for a slow runner. */
        const val REPEAT_MARGIN_MS = 15_000L
        const val CONNECT_MS = 30_000L
        const val SLOW_MARGIN_MS = 15_000L
        const val UI_MS = 15_000L
        const val HOLD_MS = 3_000L
        const val CLOCK_TOLERANCE_MS = 100L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
    }
}
