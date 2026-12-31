package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.resume.ResumePolicy
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.EarlierOutage
import io.github.sanieldous.napreceiver.core.watchdog.OutageCause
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F41, issue #370: an alarm that sounds has its notification, with "acknowledge" and the alarm
 * screen, also after a restart under an alarm nobody acknowledged. The resumed run cancels the
 * notification of the process that died and posts its own under the same id; Android drops a post
 * that comes before it handled the cancel while the app posts more than about five a second.
 *
 * The death of the process is simulated as in [ResumeAfterDeathTest]: its alarm notification
 * stands, the marker says the alarm was not acknowledged, and the service gets the command that
 * stands for Android's restart. That Android is slow with the cancel is simulated too
 * ([MonitorService.oldAlarmListedForTests]); a real one is a matter of milliseconds.
 */
@RunWith(AndroidJUnit4::class)
class AlarmAfterRestartE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val marker = MonitoringMarker(context)
    private var scenario: ActivityScenario<MainActivity>? = null
    private var relay: TcpRelay? = null
    private var burst: UpdateBurst? = null
    private var fullScreenAllowedByTest = false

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
        notifications.cancelAll()
        NotificationChannels.ensure(context)
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        MonitorService.oldAlarmListedForTests = false
        MonitorService.oldAlarmWaitForTestsMs = null
        MonitorService.alarmStandsForTestsMs = null
        burst?.stop()
        try {
            Phone.screenOnAndUnlocked()
        } finally {
            try {
                // The alarm that says monitoring ended has no monitoring to stop.
                if (MonitorMode.alarmSounding && MonitorMode.state == WatchdogState.OFF) {
                    context.startService(MonitorService.acknowledgeIntent(context))
                    Phone.waitFor("the alarm is acknowledged", UI_MS) { !MonitorMode.alarmSounding }
                }
                Cleanup.stopMonitoring(context)
            } finally {
                relay?.close()
                Phone.finishAll(AlarmActivity::class.java)
                scenario?.close()
                Phone.finishAll(MainActivity::class.java)
                if (fullScreenAllowedByTest) Phone.shell("appops set ${context.packageName} $FULL_SCREEN_OP default")
                marker.wasMonitoring = false
                Cleanup.clearStores(context)
                notifications.cancelAll()
                MonitorMode.notice = ""
                MonitorMode.endedUnexpectedly = false
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The alarm goes on after the restart, on a phone with the screen off, while the app posts more
     * than Android takes: its notification is a new one, stands while the alarm sounds, and opens
     * the alarm screen.
     */
    @Test
    fun theAlarmAfterARestartHasItsNotificationAndItsScreen() {
        allowFullScreen()
        val oldPostedAt = leaveUnacknowledgedAlarm()
        Phone.screenOff()
        burst = UpdateBurst(context).apply { start() }
        SystemClock.sleep(UpdateBurst.WARM_UP_MS)

        restart()
        waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
        waitUntil("the notification of the alarm is a new one", WAIT_ENDS_MS) {
            alarmPostedAt().let { it != null && it != oldPostedAt }
        }
        checkNotNull(burst).stop()
        waitUntil("the alarm screen opens", UI_MS) { Phone.resumed<AlarmActivity>() != null }
        val until = SystemClock.elapsedRealtime() + STANDS_WATCH_MS
        while (SystemClock.elapsedRealtime() < until) {
            assertAlarmStands()
            SystemClock.sleep(POLL_MS)
        }
        assertTrue("the alarm sounds", MonitorMode.alarmSounding)
    }

    /**
     * Android still lists the old notification: the sound does not wait for it. An acknowledgement
     * or a stop during the wait ends it; no notification of the alarm appears afterwards.
     */
    @Test
    fun theEndOfTheAlarmDuringTheWaitLeavesNoNotification() {
        for (stop in listOf(false, true)) {
            leaveUnacknowledgedAlarm()
            MonitorService.oldAlarmListedForTests = true
            // Longer than a slow emulator needs from the alarm to the tap.
            MonitorService.oldAlarmWaitForTestsMs = LONG_WAIT_MS
            restart()
            waitUntil("the alarm sounds, stop=$stop", UI_MS) { MonitorMode.alarmSounding }
            waitUntil("the old notification is gone, stop=$stop", UI_MS) { alarmPostedAt() == null }

            context.startService(if (stop) MonitorService.stopIntent(context) else MonitorService.acknowledgeIntent(context))
            waitUntil("the alarm ends, stop=$stop", UI_MS) { !MonitorMode.alarmSounding }
            waitUntil("no notification of the alarm stands, stop=$stop", UI_MS) { alarmPostedAt() == null }
            // Android lists the old one no longer: a wait that went on would post now.
            MonitorService.oldAlarmListedForTests = false
            val until = SystemClock.elapsedRealtime() + WAIT_ENDS_MS
            while (SystemClock.elapsedRealtime() < until) {
                assertNull("no notification of the alarm after its end, stop=$stop", alarmPostedAt())
                SystemClock.sleep(POLL_MS)
            }
            Cleanup.stopMonitoring(context)
        }
    }

    /** Should Android list the old notification without end, the alarm gets its own after the wait (2 s, longer here); its sound came before. */
    @Test
    fun theWaitForTheOldNotificationHasAnEnd() {
        leaveUnacknowledgedAlarm()
        MonitorService.oldAlarmListedForTests = true
        MonitorService.oldAlarmWaitForTestsMs = AUDIBLE_WAIT_MS
        restart()
        waitUntil("the old notification is gone and the alarm sounds", UI_MS) { MonitorMode.alarmSounding && alarmPostedAt() == null }
        waitUntil("the alarm is audible", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
        assertNull("the sound came before the notification", alarmPostedAt())
        waitUntil("the notification of the alarm comes", AUDIBLE_WAIT_MS + UI_MS) { alarmPostedAt() != null }
        assertAlarmStands()
    }

    /** What is left when Android dropped the post: the alarm sounds, its notification is gone. It comes back, once. */
    @Test
    fun aLostNotificationOfTheAlarmComesBack() {
        val oldPostedAt = leaveUnacknowledgedAlarm()
        // Time for a slow emulator to play the tone and take the notification away before the look.
        MonitorService.alarmStandsForTestsMs = AUDIBLE_WAIT_MS
        restart()
        waitUntil("the alarm sounds and has its own notification", UI_MS) {
            MonitorMode.alarmSounding && alarmPostedAt().let { it != null && it != oldPostedAt }
        }
        waitUntilTheToneIsSaidPlaying()
        val firstPostedAt = alarmPostedAt()
        assertTrue("not posted again yet", "posted again" !in DiagnosticLog.text())
        notifications.cancel(ALARM_ID)
        waitUntil("the notification of the alarm is back", AUDIBLE_WAIT_MS + UI_MS) { alarmPostedAt().let { it != null && it != firstPostedAt } }
        assertAlarmStands()
        assertTrue("by the look of the service", "posted again" in DiagnosticLog.text())
        assertEquals("it alerts again", 0, checkNotNull(alarm()).flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }

    /**
     * The wait for the old notification ran out, and the first look after the post still saw the old
     * one, which Android then takes away together with the lost post: the second look brings the
     * notification of the alarm back.
     */
    @Test
    fun afterAWaitThatRanOutTheSecondLookBringsTheNotificationBack() {
        val oldPostedAt = leaveUnacknowledgedAlarm()
        MonitorService.oldAlarmListedForTests = true
        MonitorService.oldAlarmWaitForTestsMs = SHORT_WAIT_MS
        MonitorService.alarmStandsForTestsMs = LOOK_MS
        restart()
        waitUntil("the alarm sounds and has its own notification", UI_MS) {
            MonitorMode.alarmSounding && alarmPostedAt().let { it != null && it != oldPostedAt }
        }
        val firstPostedAt = alarmPostedAt()
        // The second look takes this delay, with time for the steps below. On the main thread: behind
        // the call that posted and planned the first look.
        InstrumentationRegistry.getInstrumentation().runOnMainSync { MonitorService.alarmStandsForTestsMs = AUDIBLE_WAIT_MS }
        SystemClock.sleep(LOOK_MS + STANDS_WATCH_MS)
        waitUntilTheToneIsSaidPlaying()
        assertTrue("the first look saw one and posted nothing", "posted again" !in DiagnosticLog.text())

        MonitorService.oldAlarmListedForTests = false
        notifications.cancel(ALARM_ID)
        waitUntil("the notification of the alarm is back", AUDIBLE_WAIT_MS + UI_MS) { alarmPostedAt().let { it != null && it != firstPostedAt } }
        assertAlarmStands()
        assertTrue("by the look of the service", "posted again" in DiagnosticLog.text())
        assertEquals("it alerts again", 0, checkNotNull(alarm()).flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }

    /** An alarm without a restart is posted at once, whatever Android lists, and not again. */
    @Test
    fun anOrdinaryAlarmIsPostedAtOnceAndNotAgain() {
        val relay = startConnected()
        MonitorService.oldAlarmListedForTests = true
        MonitorService.alarmStandsForTestsMs = LOOK_MS
        relay.cut()
        waitUntil("the alarm sounds", ALARM_MS) { MonitorMode.alarmSounding }
        waitUntil("its notification stands at once", AT_ONCE_MS) { alarmPostedAt() != null }
        // From here on the look of the service sees what Android lists.
        MonitorService.oldAlarmListedForTests = false
        SystemClock.sleep(LOOK_MS + STANDS_WATCH_MS)
        assertAlarmStands()
        assertTrue("not posted again", "posted again" !in DiagnosticLog.text())
    }

    /**
     * The text of the alarm changes while its notification waits (here: the stream is back and the
     * alarm goes on, E1 off). The change does not go out before the wait ends, and is not lost.
     */
    @Test
    fun aChangeOfTheTextDuringTheWaitIsPostedAtItsEnd() {
        SettingsStore(context).save(SHORT.copy(silenceAlarmOnReconnect = false))
        leaveUnacknowledgedAlarm()
        // An ordinary outage whose alarm is due, in place of the interruption.
        marker.interruptionAlarm = false
        val now = SystemClock.elapsedRealtime()
        marker.outage(EarlierOutage(now - 42_000, now - 37_000, OutageCause.NO_DATA))
        MonitorService.oldAlarmListedForTests = true
        MonitorService.oldAlarmWaitForTestsMs = LONG_WAIT_MS
        restart()
        waitUntil("the stream is back while the alarm goes on", CONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && MonitorMode.alarmSounding && MonitorMode.notice.isNotEmpty()
        }
        SystemClock.sleep(STANDS_WATCH_MS)
        assertNull("the change waits as well", alarmPostedAt())

        MonitorService.oldAlarmListedForTests = false
        waitUntil("the notification of the alarm comes", UI_MS) { alarmPostedAt() != null }
        assertAlarmStands()
        val shown = checkNotNull(alarm())
        assertEquals(context.getString(R.string.notice_back_title), shown.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("it alerts", 0, shown.flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }

    /**
     * A phone that does not start the service again after the death under an alarm: the user starts
     * monitoring, and the old alarm notification goes. The next alarm is a new notification, which
     * opens the alarm screen; an update of the old one would not.
     */
    @Test
    fun theFirstAlarmAfterAStartByTheUserOpensItsScreen() {
        allowFullScreen()
        val oldPostedAt = leaveUnacknowledgedAlarm()
        val relay = startConnected()
        val goneAtTheStart = alarmPostedAt() != oldPostedAt
        Phone.screenOff()
        relay.cut()
        waitUntil("the alarm sounds", ALARM_MS) { MonitorMode.alarmSounding }
        waitUntil("the alarm screen opens", UI_MS) { Phone.resumed<AlarmActivity>() != null }
        assertAlarmStands()
        assertTrue("the old notification went with the start", goneAtTheStart)
    }

    /**
     * Issue #395: the process died once too often in a row, the last time under an alarm nobody
     * acknowledged. The alarm that says monitoring ended is a new notification, although the old
     * alarm's still stands, and opens the alarm screen on a phone with the screen off.
     */
    @Test
    fun theAlarmAfterTooManyDeathsOpensItsScreen() {
        endMonitoringUnderTheOldAlarm {
            marker.counted(deathsInRow = ResumePolicy.MAX_DEATHS_IN_ROW - 1, crashesInRow = 0, nowMs = SystemClock.elapsedRealtime() - 3_000)
        }
        assertEquals(context.getString(R.string.cause_ended_repeated), MonitorMode.causeText)

        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", UI_MS) { !MonitorMode.alarmSounding }
        assertNoAlarmNotificationComesBack()
    }

    /** Issue #395, the same without a stored camera to resume; then the user starts monitoring under this alarm. */
    @Test
    fun theAlarmWithoutACameraToResumeOpensItsScreen() {
        endMonitoringUnderTheOldAlarm { marker.startRun("deleted", SystemClock.elapsedRealtime() - 3_000) }
        assertEquals(context.getString(R.string.cause_ended_not_resumed), MonitorMode.causeText)

        Phone.screenOnAndUnlocked()
        startConnected()
        assertTrue("the start ends the alarm", !MonitorMode.alarmSounding)
        assertNoAlarmNotificationComesBack()
    }

    /** Restarts under the old alarm with what [record] adds to the marker, up to the open screen of the alarm "monitoring ended". */
    private fun endMonitoringUnderTheOldAlarm(record: () -> Unit) {
        allowFullScreen()
        leaveUnacknowledgedAlarm()
        record()
        Phone.screenOff()

        restart()
        waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
        assertEquals(context.getString(R.string.alarm_title_ended), MonitorMode.alarmTitle)
        waitUntil("the alarm is audible", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
        // The notice beside it is quiet and has no alarm screen that could open in its place.
        waitUntil("the notice stands", UI_MS) { notice() != null }
        assertNull("the notice opens no screen", checkNotNull(notice()).fullScreenIntent)
        waitUntil("the alarm screen opens", UI_MS) { Phone.resumed<AlarmActivity>() != null }

        // Past the 3 s after which Android 16 looks a second time for something to bundle.
        val until = SystemClock.elapsedRealtime() + BUNDLED_BY_MS
        while (SystemClock.elapsedRealtime() < until) {
            val alarm = alarmsShown().singleOrNull()
                ?: throw AssertionError("one alarm notification stands, not two or none:\n${AppGroups.shown(notifications)}")
            assertTrue("under the id of this alarm:\n${AppGroups.shown(notifications)}", AppGroups.isTheEndedAlarm(alarm))
            assertEquals("that of this alarm", context.getString(R.string.alarm_title_ended), alarm.notification.extras.getString(Notification.EXTRA_TITLE))
            assertTrue("with the alarm screen", alarm.notification.fullScreenIntent != null)
            assertEquals("not made silent", 0, alarm.notification.flags and FLAG_SILENT)
            assertTrue("Android bundled nothing:\n${AppGroups.shown(notifications)}", AppGroups.autoGrouped(notifications).isEmpty())
            SystemClock.sleep(POLL_MS)
        }
        assertTrue("the alarm goes on", MonitorMode.alarmSounding)
    }

    private fun notice(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == Interruption.NOTIFICATION_ID }?.notification

    /** Every notification on the channel of the alarm, whatever its id. */
    private fun alarmsShown(): List<StatusBarNotification> =
        notifications.activeNotifications.filter { it.notification.channelId == NotificationChannels.ALARM }

    private fun assertNoAlarmNotificationComesBack() {
        waitUntil("no alarm notification stands", UI_MS) { alarmsShown().isEmpty() }
        val until = SystemClock.elapsedRealtime() + STANDS_WATCH_MS
        while (SystemClock.elapsedRealtime() < until) {
            assertTrue("none comes back:\n${AppGroups.shown(notifications)}", alarmsShown().isEmpty())
            SystemClock.sleep(POLL_MS)
        }
    }

    /**
     * The tone plays, and the notification says nothing else. While the tone is missing or has just
     * come, the service writes that sentence into the notification or out of it: a post of its own,
     * which would bring back a notification the test took away.
     */
    private fun waitUntilTheToneIsSaidPlaying() {
        val missing = context.getString(R.string.alarm_tone_missing)
        waitUntil("the tone plays and the notification does not say it is missing", UI_MS) {
            Phone.alarmAudibleProblem().isEmpty() && !MonitorMode.alarmToneMissing &&
                alarm()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.contains(missing) == false
        }
    }

    private fun startConnected(): TcpRelay {
        val camera = Uri.parse(cameraUrl)
        val relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT).also { this.relay = it }
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay.route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        return relay
    }

    /** The alarm notification of a process that died under an alarm nobody acknowledged; its post time. */
    private fun leaveUnacknowledgedAlarm(): Long {
        val id = storeCamera()
        // Each restart from a calm rate of posts, whatever run ended just before: the end of one run
        // and the resume of the next with its alarm are more posts at once than Android takes, and
        // it dropped an update of the ongoing notification (CI 52787097942, 6 posts a second).
        // A real death does not need this calm: planning the restart, Android itself removes the
        // service's ongoing notification, so that the new process posts it as a new one, which is
        // never dropped, and about a second passes until then. The death simulated here lacks both.
        SystemClock.sleep(RATE_FALLS_MS)
        notifications.notify(
            ALARM_ID,
            Notification.Builder(context, NotificationChannels.ALARM)
                .setSmallIcon(R.drawable.ic_stat_monitor)
                .setContentTitle(context.getString(R.string.alarm_title_interrupted))
                .setCategory(Notification.CATEGORY_ALARM)
                .setOngoing(true)
                .build(),
        )
        waitUntil("the old notification stands", UI_MS) { alarmPostedAt() != null }
        val postedAt = checkNotNull(alarmPostedAt())
        marker.startRun(id, SystemClock.elapsedRealtime() - 3_000)
        marker.interruptionAlarm = true
        return postedAt
    }

    /** What stands for Android's start of a sticky service after the death of its process. */
    private fun restart() {
        context.startService(
            Intent(context, MonitorService::class.java).setAction(MonitorService.ACTION_RESTARTED_FOR_TESTS),
        )
    }

    private fun assertAlarmStands() {
        val shown = checkNotNull(alarm()) { "an alarm sounds without its notification:\n${DiagnosticLog.text()}" }
        assertTrue("with the alarm screen", shown.fullScreenIntent != null)
        assertEquals("with one button", listOf(context.getString(R.string.action_acknowledge)), shown.actions.orEmpty().map { it.title.toString() })
    }

    private fun alarm(): Notification? = notifications.activeNotifications.firstOrNull { it.id == ALARM_ID }?.notification

    private fun alarmPostedAt(): Long? = notifications.activeNotifications.firstOrNull { it.id == ALARM_ID }?.postTime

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

    /** As in [AlarmScreenE2eTest]: where Android 14 and newer do not allow it yet, for this test. */
    private fun allowFullScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || notifications.canUseFullScreenIntent()) return
        Phone.shell("appops set ${context.packageName} $FULL_SCREEN_OP allow")
        fullScreenAllowedByTest = true
        waitUntil("the full screen intent is allowed", UI_MS) { notifications.canUseFullScreenIntent() }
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
                "sounding ${MonitorMode.alarmSounding}, log:\n${DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n")}",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554

        /** Short times: an ordinary alarm comes about 13 s after the cut. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)

        /** `MonitorService.NOTIFICATION_ALARM`. */
        const val ALARM_ID = 2
        const val UI_MS = 10_000L
        const val CONNECT_MS = 30_000L
        const val ALARM_MS = 40_000L
        const val POLL_MS = 20L

        /**
         * After this long without a post, Android's moving average (0.7 of the old value on Android
         * 15, the rest from the gap) lets five posts in a row through, whatever came before.
         */
        const val RATE_FALLS_MS = 4_000L

        /** The app waits 2 s for the old notification and looks once more 1 s after its post; with room. */
        const val WAIT_ENDS_MS = 4_000L

        /** For [MonitorService.oldAlarmWaitForTestsMs]: past everything the test does meanwhile. */
        const val LONG_WAIT_MS = 60_000L

        /** The same, where the test sees its end: past the first sound on a slow emulator. */
        const val AUDIBLE_WAIT_MS = 15_000L

        /** The same, where nothing has to happen before it ends. */
        const val SHORT_WAIT_MS = 1_000L

        /** For [MonitorService.alarmStandsForTestsMs]. */
        const val LOOK_MS = 5_000L

        /** Well below the 2 s of the wait: this alarm must not wait. */
        const val AT_ONCE_MS = 1_000L

        /** Past the app's look 1 s after the post. */
        const val STANDS_WATCH_MS = 2_000L

        /** Past the 3 s after a post when Android 16 looks again, with room. */
        const val BUNDLED_BY_MS = 5_000L

        /** Hidden: `Notification.FLAG_SILENT`. */
        const val FLAG_SILENT = 0x20000
        const val LOG_LINES = 25
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val FULL_SCREEN_OP = "USE_FULL_SCREEN_INTENT"
    }
}
