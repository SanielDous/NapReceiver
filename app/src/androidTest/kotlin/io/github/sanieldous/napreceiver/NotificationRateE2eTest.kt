package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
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
 * F11, section 8.1 "Medienkarte": the ongoing notification follows the state without writing
 * itself more often than Android takes. Android sheds an app's updates of notifications while
 * their rate is above five a second (`NotificationManagerService`, "Package enqueue rate is …
 * Shedding …"), and then also the updates of the alarm notification and the moves of the channel
 * migration. The service wrote the ongoing notification on every change, up to five times within
 * 12 ms (CI run 51351116915). Now the same content is not written again, two writes lie at least
 * half a second apart, a change in between is written at the end of that half second, and the
 * removal of the "stop" button at the alarm is written at once. Against the test camera of
 * `e2e/start-camera.sh`, through a relay that can cut it.
 *
 * What Android writes to its logs: `notification_enqueue` in the event log lists the posts it
 * took (not the ones it shed), so the count per second shows the pace; "Shedding" in the system
 * log shows a shed one, at most once in 5 s for the whole phone, hence the quiet time before.
 */
@RunWith(AndroidJUnit4::class)
class NotificationRateE2eTest {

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
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                notifications.cancelAll()
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * Taps on the media card in quick succession, each of which changes the notification: the
     * question whether to stop (its text and its two answers) and its cancel. Android sheds none of
     * the app's updates; the notification is written several times, never twice within the half
     * second, and at the end, within a second of the last tap, it shows the last state.
     */
    @Test
    fun aBurstOfChangesIsPacedAndEndsInTheLastState() {
        startConnected()
        MediaCard(instrumentation).use { card ->
            waitUntil("the card offers mute and stop", UI_MS) { card.buttons == NORMAL }
            SystemClock.sleep(QUIET_MS)
            val fromWallMs = System.currentTimeMillis()
            val burstStart = SystemClock.elapsedRealtime()
            repeat(ROUNDS) {
                card.tap(MonitorService.ACTION_STOP)
                SystemClock.sleep(TAP_PAUSE_MS)
                card.tap(MonitorService.ACTION_CANCEL)
                SystemClock.sleep(TAP_PAUSE_MS)
            }
            card.tap(MonitorService.ACTION_STOP)
            val lastTap = SystemClock.elapsedRealtime()
            Log.i(TAG, "${ROUNDS * 2 + 1} taps in ${lastTap - burstStart} ms")

            // The last state, well within the five seconds the question stands (F11).
            waitUntil("the notification asks whether to stop", FINAL_MS) {
                ongoingText() == askStop() && ongoingActions() == answers()
            }
            assertTrue(
                "the last state stood within ${FINAL_MS} ms of the last tap",
                SystemClock.elapsedRealtime() - lastTap <= FINAL_MS,
            )
            // Room for a write that would still come; it must be in the log as well.
            SystemClock.sleep(TRAIL_MS)

            assertNothingShed(fromWallMs)
            val writes = ongoingWrites(fromWallMs)
            val shown = writes.map { it - fromWallMs }
            Log.i(TAG, "writes of the ongoing notification at $shown ms")
            assertTrue("the notification was written more than once in the burst: $shown ms", writes.size >= 2)
            val closest = writes.zipWithNext { a, b -> b - a }.minOrNull() ?: Long.MAX_VALUE
            assertTrue("no two writes closer than $MIN_GAP_MS ms: $shown ms", closest >= MIN_GAP_MS)
            val busiest = writes.maxOf { start -> writes.count { it in start until start + WINDOW_MS } }
            assertTrue("at most $MAX_PACED_PER_SECOND writes in any second: $shown ms", busiest <= MAX_PACED_PER_SECOND)
        }
    }

    /**
     * Issue #370: muting and unmuting in quick succession on the card, as MonitoringE2eTest
     * does, where Android was seen shedding the app's updates of this notification on main
     * ("Package enqueue rate is 5.47 … Shedding …|1|"), which could leave it with a wrong state for
     * good. Each round asks, confirms (muted) and unmutes; the last round stays muted. Android sheds
     * none of the app's updates, and within a second of the last tap the notification says muted,
     * with the "stop" button, like the card.
     */
    @Test
    fun aBurstOfMuteTapsEndsInTheTrueState() {
        startConnected()
        MediaCard(instrumentation).use { card ->
            waitUntil("the card offers mute and stop", UI_MS) { card.buttons == NORMAL }
            SystemClock.sleep(QUIET_MS)
            val fromWallMs = System.currentTimeMillis()
            repeat(MUTE_ROUNDS) {
                card.tap(MonitorService.ACTION_MUTE)
                card.tap(MonitorService.ACTION_CONFIRM)
                SystemClock.sleep(TAP_PAUSE_MS)
                // Muted, the same button unmutes at once.
                card.tap(MonitorService.ACTION_MUTE)
                SystemClock.sleep(TAP_PAUSE_MS)
            }
            card.tap(MonitorService.ACTION_MUTE)
            card.tap(MonitorService.ACTION_CONFIRM)
            val lastTap = SystemClock.elapsedRealtime()
            waitUntil("the monitor is muted", FINAL_MS) { MonitorMode.volume == 0f }

            val muted = context.getString(R.string.watchdog_connected_muted)
            val stop = listOf(context.getString(R.string.action_stop))
            waitUntil("the notification says muted", FINAL_MS) { ongoingTitle() == muted && ongoingActions() == stop }
            assertTrue(
                "the true state stood within ${FINAL_MS} ms of the last tap",
                SystemClock.elapsedRealtime() - lastTap <= FINAL_MS,
            )
            assertEquals("the card says the same", muted, card.title)
            // A write that would still come must not take the state back.
            val watchUntil = SystemClock.elapsedRealtime() + STALE_WATCH_MS
            while (SystemClock.elapsedRealtime() < watchUntil) {
                assertEquals("the notification stays muted", muted, ongoingTitle())
                SystemClock.sleep(POLL_MS)
            }

            assertNothingShed(fromWallMs)
            val writes = ongoingWrites(fromWallMs)
            val shown = writes.map { it - fromWallMs }
            Log.i(TAG, "writes of the ongoing notification at $shown ms")
            assertTrue("the log shows the writes of the burst", writes.isNotEmpty())
            val busiest = writes.maxOf { start -> writes.count { it in start until start + WINDOW_MS } }
            assertTrue("at most $MAX_PACED_PER_SECOND writes in any second: $shown ms", busiest <= MAX_PACED_PER_SECOND)
        }
    }

    /**
     * Stopped while a change waits for its half second: the notification goes with monitoring
     * and no write comes after it.
     */
    @Test
    fun aStopWhileAWriteWaitsLeavesNoNotification() {
        val startWallMs = System.currentTimeMillis()
        startConnected()
        MediaCard(instrumentation).use { card ->
            waitUntil("the card offers mute and stop", UI_MS) { card.buttons == NORMAL }
            SystemClock.sleep(QUIET_MS)
            val fromWallMs = System.currentTimeMillis()
            // The first change is written at once (unless a change of the level came just before),
            // the next ones wait for the rest of the half second, and the stop comes before it ends.
            card.tap(MonitorService.ACTION_STOP)
            card.tap(MonitorService.ACTION_CANCEL)
            card.tap(MonitorService.ACTION_STOP)
            card.tap(MonitorService.ACTION_CONFIRM)
            val stoppedWallMs = System.currentTimeMillis()
            waitUntil("monitoring is off", UI_MS) { MonitorMode.state == WatchdogState.OFF }
            SystemClock.sleep(GHOST_WATCH_MS)

            assertFalse("no ongoing notification after the stop", notifications.activeNotifications.any { it.id == ONGOING_ID })
            val writes = ongoingWrites(fromWallMs)
            val shown = writes.map { it - fromWallMs }
            Log.i(TAG, "writes of the ongoing notification at $shown ms, stopped at ${stoppedWallMs - fromWallMs} ms")
            // Not passed unseen: the log shows the writes of this run, at least the one in front.
            assertTrue("the log shows the writes of the run", ongoingWrites(startWallMs).isNotEmpty())
            assertTrue(
                "no write after the stop at ${stoppedWallMs - fromWallMs} ms: $shown ms",
                writes.none { it > stoppedWallMs + LOG_LAG_MS },
            )
            assertNothingShed(fromWallMs)
        }
    }

    /**
     * F11, F24: an alarm that begins while the card is tapped quickly. The alarm notification
     * comes, the ongoing notification has the alarm's title and no button within a second, and no
     * write of before comes after it with a "stop" button again.
     */
    @Test
    fun anAlarmDuringABurstIsShownAtOnceAndNothingOlderFollows() {
        startConnected()
        MediaCard(instrumentation).use { card ->
            waitUntil("the card offers mute and stop", UI_MS) { card.buttons == NORMAL }
            SystemClock.sleep(QUIET_MS)
            val fromWallMs = System.currentTimeMillis()
            relay().cut()
            val deadline = SystemClock.elapsedRealtime() + ALARM_MS
            var stop = true
            while (MonitorMode.state != WatchdogState.ALARM) {
                assertTrue("the alarm comes within $ALARM_MS ms", SystemClock.elapsedRealtime() < deadline)
                card.tap(if (stop) MonitorService.ACTION_STOP else MonitorService.ACTION_CANCEL)
                stop = !stop
                SystemClock.sleep(TAP_PAUSE_MS)
            }
            val alarmSeen = SystemClock.elapsedRealtime()
            val alarm = context.getString(R.string.card_alarm)
            waitUntil("the alarm notification and the ongoing one without a button", ALARM_SHOWN_MS) {
                notifications.activeNotifications.any { it.id == ALARM_ID } &&
                    ongoingTitle() == alarm && ongoingActions().isEmpty()
            }
            Log.i(TAG, "alarm shown ${SystemClock.elapsedRealtime() - alarmSeen} ms after the state")
            // Nothing older comes after it: watched over more than the half second of the pace.
            val watchUntil = SystemClock.elapsedRealtime() + STALE_WATCH_MS
            while (SystemClock.elapsedRealtime() < watchUntil) {
                assertEquals("the ongoing notification keeps the alarm's title", alarm, ongoingTitle())
                assertEquals("and no button beside the alarm", emptyList<String>(), ongoingActions())
                SystemClock.sleep(POLL_MS)
            }
            assertTrue("the alarm sounds", MonitorMode.alarmSounding)
            assertNothingShed(fromWallMs)
            Log.i(TAG, "writes of the ongoing notification at ${ongoingWrites(fromWallMs).map { it - fromWallMs }} ms")
        }
    }

    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun askStop(): String = context.getString(R.string.notification_confirm_stop)

    private fun answers(): List<String> =
        listOf(context.getString(R.string.action_cancel), context.getString(R.string.action_confirm))

    private fun assertNothingShed(fromWallMs: Long) {
        val shed = shell("logcat -d -b system -v epoch -T ${seconds(fromWallMs)}").lines()
            .filter { "Shedding" in it && "|${context.packageName}|" in it }
        assertTrue("Android shed no update of the app: $shed", shed.isEmpty())
    }

    /** The times (wall clock, ms) at which Android took a post of the ongoing notification. */
    private fun ongoingWrites(fromWallMs: Long): List<Long> =
        shell("logcat -d -b events -v epoch -T ${seconds(fromWallMs)} -s notification_enqueue").lines()
            // "1766469702.716  1234  1250 I notification_enqueue: [10216,4321,<package>,1,NULL,0,Notification(…),1]"
            .mapNotNull { line ->
                val fields = line.substringAfter("notification_enqueue: [", "").split(',')
                if (fields.size < 4 || fields[2] != context.packageName || fields[3] != ONGOING_ID.toString()) return@mapNotNull null
                line.trim().substringBefore(' ').toDoubleOrNull()?.let { (it * 1000).toLong() }
            }
            .filter { it >= fromWallMs }

    private fun seconds(wallMs: Long): String = "%d.%03d".format(wallMs / 1000, wallMs % 1000)

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    private fun ongoing(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == ONGOING_ID }?.notification

    private fun ongoingTitle(): String = ongoing()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

    private fun ongoingText(): String = ongoing()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    private fun ongoingActions(): List<String> = ongoing()?.actions.orEmpty().map { it.title.toString() }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", " +
                "notification \"${ongoingTitle()}\" / \"${ongoingText()}\" ${ongoingActions()}",
        )
    }

    private companion object {
        const val TAG = "NotificationRateTest"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554

        /** Short times, as in OutageE2eTest: the alarm comes about 13 s after the cut. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)

        const val ONGOING_ID = 1
        const val ALARM_ID = 2

        /** Longer than Android's 5 s between two "Shedding" lines, so that one in the test is logged. */
        const val QUIET_MS = 6_000L

        /** 41 taps over about two seconds: more changes than the pace lets through. */
        const val ROUNDS = 20
        const val TAP_PAUSE_MS = 30L

        /** Three taps per round (ask, mute, unmute), and two more that leave it muted: 32 taps. */
        const val MUTE_ROUNDS = 10

        /** The pace is 500 ms; the times in the log are Android's, taken a little after the post. */
        const val MIN_GAP_MS = 400L
        const val WINDOW_MS = 1_000L
        const val MAX_PACED_PER_SECOND = 3

        /** The last change waits at most 500 ms. */
        const val FINAL_MS = 1_000L
        const val TRAIL_MS = 1_000L

        /** More than the 500 ms a waiting write would take, with room. */
        const val GHOST_WATCH_MS = 1_500L

        /** Android logs a post a little after the app made it. */
        const val LOG_LAG_MS = 200L

        const val ALARM_MS = 45_000L
        const val ALARM_SHOWN_MS = 1_000L
        const val STALE_WATCH_MS = 2_000L
        const val CONNECT_MS = 30_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 50L
        val NORMAL = listOf(MonitorService.ACTION_MUTE, MonitorService.ACTION_STOP)
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
