package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.stream.LagControl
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * N3, scenario 11, decision of 23.12.2026 (issue #301): sound that fell behind catches up, a sound
 * far behind gets a new connection, and a link that stays too slow is reconnected a bounded number
 * of times before the app says that the sound is delayed. PR #298 measured that without this the
 * player never caught up (5.0 s after 20 s at 80 % of the camera's rate, 10.9 s at 50 %).
 *
 * The delay is made in a [TcpRelay] between the app and the test camera: holding the media for a
 * few seconds, after which the backlog arrives at once and the player holds it (as after a stall or
 * a bandwidth shortage), or a rate below the camera's, so that the backlog stays in the camera's
 * queue. The detection time is the longest the settings allow (15 s), so that a hold is no outage.
 *
 * The oracle does not ask the app how far behind it thinks it is: once the test says the lag is
 * gone, it stops the link and measures for how long the player still plays what it held. That is
 * the sound the player was behind.
 */
@RunWith(AndroidJUnit4::class)
class SoundLagE2eTest {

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
        SettingsStore(context).save(SETTINGS)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, filtering = true)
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
                scenario?.close()
                Cleanup.clearStores(context)
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * Held sound (3 s, after the link held the media) is caught up by playing faster, without a new
     * connection and without an outage, and the player is back at normal speed within
     * [CAUGHT_UP_MS]. Before, the player kept the 3 s for good. 3 s and not more: far behind (5 s)
     * for 10 s would reconnect instead.
     */
    @Test
    fun soundThatFellBehindCatchesUpWithoutANewConnection() {
        startConnected()
        val connections = relay().openedConnections.get()
        DiagnosticLog.clear()
        hold(SHORT_HOLD_MS)
        val releasedAt = SystemClock.elapsedRealtime()
        waitUntil("the player catches up", TICKS_MS) { "catching up at 1.1x" in DiagnosticLog.text() }
        waitUntil("the sound caught up", CAUGHT_UP_MS) { "sound caught up" in DiagnosticLog.text() }
        val caughtUpMs = SystemClock.elapsedRealtime() - releasedAt
        val log = DiagnosticLog.text()
        assertEquals("no new connection: $log", connections, relay().openedConnections.get())
        assertFalse("no outage: $log", "-> INTERRUPTED" in log)

        val held = heldSoundAfterTheLinkStops()
        assertTrue(
            "after catching up ($caughtUpMs ms after the hold) the player held $held ms, not more than " +
                "$HELD_WHEN_CAUGHT_UP_MS: ${DiagnosticLog.text()}",
            held <= HELD_WHEN_CAUGHT_UP_MS,
        )
    }

    /**
     * Probe of run 51410251556: a slow start leaves the sound behind for good (0.6 to 1.97 s there,
     * by how slow the start was; 2.3 s once the camera thinned its picture). Here the link holds
     * picture and sound for the first [SLOW_START_LINK_MS] of the connection, then passes all of it
     * at once, as a slow network at the start does: the player begins with that much buffered and
     * stays as far behind. The app catches that up at
     * 1.1x, without a new connection and without an outage, and holds no more than
     * [HELD_AFTER_SLOW_START_MS] afterwards. Before, the start delay was the session's emptiest
     * buffer and counted as no lag at all: no line "catching up", and the delay stayed.
     *
     * The delay does not come from the player waiting for the picture (issue #179), so the test
     * holds the same before and after the sound starts without waiting for it (#304).
     */
    @Test
    fun aSlowStartThatLeftTheSoundBehindIsCaughtUp() {
        relay().mediaDelayMs = SLOW_START_LINK_MS
        // Cleared before the start: since the sound starts without waiting for the picture (#304),
        // catching up can begin on the tick that connects, before the test saw "Verbunden" (CI run
        // 51568341982: the player ran at 1.1x from its first second, and the line was cleared).
        DiagnosticLog.clear()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        val connections = relay().openedConnections.get()
        val connectedAt = SystemClock.elapsedRealtime()
        waitUntil("the player catches up the slow start", TICKS_MS) { "catching up at 1.1x" in DiagnosticLog.text() }
        waitUntil("the sound caught up", SLOW_START_CAUGHT_UP_MS) { "sound caught up" in DiagnosticLog.text() }
        val caughtUpMs = SystemClock.elapsedRealtime() - connectedAt
        val log = DiagnosticLog.text()
        assertEquals("no new connection: $log", connections, relay().openedConnections.get())
        assertFalse("no outage: $log", "-> INTERRUPTED" in log)

        val held = heldSoundAfterTheLinkStops()
        assertTrue(
            "after catching up ($caughtUpMs ms after the connection) the player held $held ms, not more than " +
                "$HELD_AFTER_SLOW_START_MS: ${DiagnosticLog.text()}",
            held <= HELD_AFTER_SLOW_START_MS,
        )
    }

    /**
     * Sound far behind (8 s) for 10 s gets a new connection, made as a renewal: no outage, no alarm,
     * one new connection, and then the player holds no more than its normal buffer. The gap in the
     * sound at the new connection is measured and named (N8).
     */
    @Test
    fun soundFarBehindGetsANewConnectionThatIsNoOutage() {
        startConnected()
        val connections = relay().openedConnections.get()
        val meter = checkNotNull(MonitorMode.levelMeter)
        DiagnosticLog.clear()
        hold(LONG_HOLD_MS)
        waitUntil("a new connection for the lag", FAR_BEHIND_MS) { "reconnecting to the live stream" in DiagnosticLog.text() }
        // The longest gap in the sound at the new connection, up to when it is connected again.
        var buffers = meter.totalBuffers
        var lastSoundAt = SystemClock.elapsedRealtime()
        var longestGapMs = 0L
        val until = SystemClock.elapsedRealtime() + RENEWAL_MS
        while (SystemClock.elapsedRealtime() < until && "connection renewed:" !in DiagnosticLog.text()) {
            val now = SystemClock.elapsedRealtime()
            val count = meter.totalBuffers
            if (count != buffers) {
                buffers = count
                longestGapMs = maxOf(longestGapMs, now - lastSoundAt)
                lastSoundAt = now
            }
            SystemClock.sleep(SOUND_POLL_MS)
        }
        val log = DiagnosticLog.text()
        assertTrue("connected again: $log", "connection renewed:" in log && ", connected after " in log)
        assertFalse("no outage: $log", "-> INTERRUPTED" in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertEquals("one new connection: $log", connections + 1, relay().openedConnections.get())
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        val held = heldSoundAfterTheLinkStops()
        assertTrue(
            "after the new connection (longest gap in the sound $longestGapMs ms) the player held " +
                "$held ms, not more than $HELD_WHEN_CAUGHT_UP_MS: ${DiagnosticLog.text()}",
            held <= HELD_WHEN_CAUGHT_UP_MS,
        )
    }

    /**
     * A link that carries less than the camera sends (50 %): the backlog grows in the camera's
     * queue, which playing faster cannot win back. The app reconnects, at most three times in
     * 30 minutes, then says on the home screen that the sound is delayed; no outage, no alarm, and
     * no fourth reconnect. The ongoing notification says it too, quietly (decision of the owner of
     * 24.12.2026, issue #348): in its line, on its silent channel, alerting only once, and with no
     * other notification; once the connection does not stand, it is gone again.
     */
    @Test
    fun aLinkTooSlowForTheStreamIsReconnectedBoundedTimesAndTheDelayIsSaid() {
        startConnected()
        // The camera's rate, as it reaches the app.
        val bytesBefore = relay().bytesToApp.get()
        SystemClock.sleep(RATE_SAMPLE_MS)
        val rate = (relay().bytesToApp.get() - bytesBefore) * 1_000 / RATE_SAMPLE_MS
        assertTrue("the camera sends: $rate bytes/s", rate > 0)
        DiagnosticLog.clear()
        val notificationsBefore = notifications.activeNotifications.map { it.id }.toSet()
        relay().cameraBytesPerSecond = rate * SLOW_LINK_PERCENT / 100

        val delayed = context.getString(R.string.home_sound_delayed)
        waitUntil("the app says the sound is delayed", SLOW_LINK_MS) { MonitorMode.delayText == delayed }
        val log = DiagnosticLog.text()
        assertEquals("three new connections for the lag: $log", 3, reconnectsForLag())
        assertTrue("the log says why: $log", "no reconnect left for it in 30 min" in log)
        // None more within the bound, and the hint stays while the link stays slow.
        SystemClock.sleep(NO_FOURTH_MS)
        val after = DiagnosticLog.text()
        assertEquals("no fourth new connection: $after", 3, reconnectsForLag())
        assertEquals(delayed, MonitorMode.delayText)
        assertFalse("no outage: $after", "-> INTERRUPTED" in after)
        assertFalse("no alarm: $after", "-> ALARM" in after)

        // Quietly in the ongoing notification.
        val short = context.getString(R.string.notification_sound_delayed)
        waitUntil("the notification says the sound is delayed", TICKS_MS) { short in ongoingText() }
        val ongoing = checkNotNull(notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ONGOING }).notification
        assertEquals("on the channel of monitoring", NotificationChannels.MONITORING, ongoing.channelId)
        val channel = checkNotNull(notifications.getNotificationChannel(ongoing.channelId))
        assertTrue("a channel without sound: ${channel.importance}", channel.importance <= NotificationManager.IMPORTANCE_LOW)
        assertTrue("it alerts only once", ongoing.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals("no other notification for it", notificationsBefore, notifications.activeNotifications.map { it.id }.toSet())
        // Gone once the connection does not stand (here: the link is cut; within the detection
        // time of 15 s the outage comes, the alarm only after 120 s).
        relay().cut()
        waitUntil("the outage", OUTAGE_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        waitUntil("the notice goes from the notification", TICKS_MS) { short !in ongoingText() }
        // The notification drops it with the state (StatusLine shows it only while connected); the
        // home screen's notice ends at the service's next tick of 1 s (controlLag), so right after
        // the state it may still stand (CI run 51630140096). Within two ticks it is gone.
        waitUntil("the notice goes from the home screen", NOTICE_ENDS_MS) { MonitorMode.delayText == "" }
    }

    /** The text of the ongoing notification of the service. */
    private fun ongoingText(): String =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ONGOING }
            ?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    /**
     * Review of #309: the reconnect for lag on a link too slow for the stream at the default
     * detection time (5 s) and at the shortest (3 s), with the default grace period. The new
     * session must bring its sound within the detection time on that very link, and a renewal that
     * does not ends as an outage. No "Unterbrochen", no alarm; the renewal lines with their times
     * go to the test output either way.
     */
    @Test
    fun aLagReconnectOnASlowLinkIsNoOutageAtTheDefaultDetectionTime() = slowLinkAt(DEFAULT_DETECTION_S)

    @Test
    fun aLagReconnectOnASlowLinkIsNoOutageAtTheShortestDetectionTime() = slowLinkAt(SHORTEST_DETECTION_S)

    private fun slowLinkAt(detectionS: Int) {
        SettingsStore(context).save(AppSettings(detectionTimeSeconds = detectionS))
        startConnected()
        val bytesBefore = relay().bytesToApp.get()
        SystemClock.sleep(RATE_SAMPLE_MS)
        val rate = (relay().bytesToApp.get() - bytesBefore) * 1_000 / RATE_SAMPLE_MS
        assertTrue("the camera sends: $rate bytes/s", rate > 0)
        DiagnosticLog.clear()
        relay().cameraBytesPerSecond = rate * SLOW_LINK_PERCENT / 100
        try {
            // Up to the third reconnect and its end, or an outage, whichever comes first.
            waitUntil("three reconnects for the lag and their ends", SLOW_LINK_MS) {
                "-> INTERRUPTED" in DiagnosticLog.text() || DiagnosticLog.text().lines().count { "connection renewed:" in it } >= 3
            }
            SystemClock.sleep(AFTER_RENEWAL_MS)
            val log = DiagnosticLog.text()
            assertTrue("a reconnect for the lag came (positive control): $log", reconnectsForLag() >= 1)
            assertFalse("detection $detectionS s: no outage at a reconnect for lag: $log", "-> INTERRUPTED" in log)
            assertFalse("detection $detectionS s: no alarm: $log", "-> ALARM" in log)
        } finally {
            // The figures, also on success: how long each renewal took to its first sound.
            DiagnosticLog.text().lines()
                .filter { "reconnecting to the live stream" in it || "connection renewed:" in it || "-> " in it }
                .forEach { Log.i(TAG, "detection $detectionS s: $it") }
        }
    }

    /**
     * Review of #309, F19a: a real lag far behind, then the camera's sound stops while its picture
     * goes on, as a camera that sends no sound in silence (L16 here; Opus and others do so). The
     * reconnect for the lag would fall due 1.5 to 2.5 s into the silence, and its new session would have
     * no sound to bring: an outage and, after the grace period, an alarm that the app made. It waits
     * for a tick at which sound arrives, and by then the lag is under 5 s; no reconnect, no outage.
     */
    @Test
    fun aRealLagFollowedBySilenceOfACameraThatSendsNoSoundInSilenceIsNoReconnect() {
        val url = cameraUrl.substringBeforeLast('/') + "/" + SILENT_FORMAT_PATH
        relay().soundByDescription = true
        CameraWake.wake(url)
        startConnected(url)
        val connections = relay().openedConnections.get()
        DiagnosticLog.clear()
        hold(SILENCE_HOLD_MS)
        waitUntil("the player catches up", TICKS_MS) { "catching up at 1.1x" in DiagnosticLog.text() }
        val behindLine = DiagnosticLog.text().lines().first { "catching up at 1.1x" in it }
        val behindMs = checkNotNull(BEHIND.find(behindLine)).groupValues[1].toLong()
        // Positive control: far enough behind that the 10 s fall due in the silence.
        assertTrue("far behind at the start of catching up: $behindLine", behindMs >= SILENCE_BEHIND_MS)
        SystemClock.sleep(LagControl.FAR_BEHIND_FOR_MS - SILENCE_BEFORE_DUE_MS)
        val withheld = relay().withheldFrames.get()
        val bytes = relay().bytesToApp.get()
        relay().audio = false
        val silentAt = SystemClock.elapsedRealtime()
        // Past the 10 s and the detection time that a renewal would have had for its sound.
        val until = silentAt + SILENCE_BEFORE_DUE_MS + SETTINGS.detectionTimeSeconds * 1_000L + TICKS_MS
        while (SystemClock.elapsedRealtime() < until) {
            val log = DiagnosticLog.text()
            assertFalse("no reconnect into the silence: $log", "reconnecting to the live stream" in log)
            assertEquals("F19a: data keeps the connection: $log", WatchdogState.CONNECTED, MonitorMode.state)
            SystemClock.sleep(POLL_MS)
        }
        assertTrue("the relay dropped the sound", relay().withheldFrames.get() > withheld)
        assertTrue("the picture went on", relay().bytesToApp.get() > bytes)
        relay().audio = true
        val log = DiagnosticLog.text()
        assertEquals("no new connection: $log", connections, relay().openedConnections.get())
        assertFalse("no alarm: $log", "-> ALARM" in log)
    }

    /**
     * Review of #309: a reconnect for lag into a camera that dies at that moment. The alarm comes
     * on time, no later than the detection time and the grace period after the camera went, as for
     * any outage; the renewal grants no time of its own. Proposed counter-proof: the reconnect for
     * lag fed to the watchdog as a stop and a new start instead of a renewal (the watchdog takes a
     * start only when it is off, and a start that never brings sound ends without an alarm, F22a);
     * this test should then turn red. Feeding the start alone changes nothing.
     */
    @Test
    fun aLagReconnectIntoACameraThatDiesAlarmsOnTime() {
        SettingsStore(context).save(DYING_SETTINGS)
        startConnected()
        DiagnosticLog.clear()
        hold(LONG_HOLD_MS)
        waitUntil("a new connection for the lag", FAR_BEHIND_MS) { "reconnecting to the live stream" in DiagnosticLog.text() }
        relay().cut()
        val cutAt = SystemClock.elapsedRealtime()
        val dueMs = (DYING_SETTINGS.detectionTimeSeconds + DYING_SETTINGS.gracePeriodSeconds) * 1_000L
        waitUntil("the alarm", dueMs + ALARM_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
        val alarmMs = SystemClock.elapsedRealtime() - cutAt
        val log = DiagnosticLog.text()
        Log.i(TAG, "alarm $alarmMs ms after the camera died at a reconnect for lag (due within $dueMs ms)")
        assertTrue("the outage was seen: $log", "-> INTERRUPTED" in log)
        waitUntil("the alarm sounds", ALARM_MARGIN_MS) { MonitorMode.alarmSounding }
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun reconnectsForLag(): Int = DiagnosticLog.text().lines().count { "reconnecting to the live stream" in it }

    private fun startConnected(url: String = cameraUrl) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(url), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        // The session's normal buffer, before the test makes it fall behind.
        SystemClock.sleep(SETTLE_MS)
    }

    /** The link holds the media for [ms]; then the backlog arrives at once. */
    private fun hold(ms: Long) {
        relay().holdingMedia = true
        SystemClock.sleep(ms)
        relay().holdingMedia = false
    }

    /**
     * Stops the link and returns for how long sound still reached the speaker: what the player
     * held. Within the detection time (15 s), so the outage does not end the session first.
     */
    private fun heldSoundAfterTheLinkStops(): Long {
        val meter = checkNotNull(MonitorMode.levelMeter)
        val stoppedAt = SystemClock.elapsedRealtime()
        relay().hang()
        var buffers = meter.totalBuffers
        var lastSoundAt = stoppedAt
        while (SystemClock.elapsedRealtime() - stoppedAt < WATCH_HELD_MS) {
            val count = meter.totalBuffers
            if (count != buffers) {
                buffers = count
                lastSoundAt = SystemClock.elapsedRealtime()
            }
            SystemClock.sleep(SOUND_POLL_MS)
        }
        relay().pass()
        return lastSoundAt - stoppedAt
    }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554

        /** The longest detection time, so that a hold of 8 s is no outage; a grace period no test reaches. */
        val SETTINGS = AppSettings(detectionTimeSeconds = 15, gracePeriodSeconds = 120, maxReconnectDelaySeconds = 5)

        const val SETTLE_MS = 5_000L
        const val SHORT_HOLD_MS = 3_000L
        const val LONG_HOLD_MS = 8_000L

        /** Catching up starts within a few ticks of the backlog. */
        const val TICKS_MS = 8_000L

        /** Two ticks of the service (1 s each): the home screen's delay notice ends at the next one after the outage. */
        const val NOTICE_ENDS_MS = 2_000L

        /**
         * 3 s held are caught up to 0.5 s at 1.1x in some 25 s; under 2 s behind after some 10 s.
         * With room for a slow runner.
         */
        const val CAUGHT_UP_MS = 50_000L

        /**
         * The link holds the media this long after the connection opened. Over the 1.5 s at which
         * catching up starts, under the 5 s at which a new connection would come instead, and
         * within the time of an attempt.
         */
        const val SLOW_START_LINK_MS = 3_000L

        /** 3 s caught up to 0.5 s at 1.1x: some 25 s, from the first measure; with room. */
        const val SLOW_START_CAUGHT_UP_MS = 50_000L

        /**
         * After catching up the player holds 0.5 s and what arrived since the last tick; with room.
         * Without catching up it held the start delay, 3 s.
         */
        const val HELD_AFTER_SLOW_START_MS = 1_500L

        /** Far behind for 10 s, from the end of the hold, with room for a slow runner. */
        const val FAR_BEHIND_MS = 25_000L

        /** The renewal has the detection time for its sound. */
        const val RENEWAL_MS = 20_000L

        /**
         * What the player may hold once the lag is gone: the 0.5 s it catches up to above its
         * emptiest buffer of the session, and the buffer itself, with room. A player still 3 s
         * behind holds 3 s and its buffer (0.5 to 1.5 s measured in PR #298) or more.
         */
        const val HELD_WHEN_CAUGHT_UP_MS = 2_500L

        /** How long the test watches the sound after it stopped the link. */
        const val WATCH_HELD_MS = 6_000L

        const val RATE_SAMPLE_MS = 10_000L
        const val SLOW_LINK_PERCENT = 50L

        /**
         * At 50 % (PR #298's cap-50, 10.9 s behind after 20 s), 5 s behind after some 10 s and a new
         * connection 10 s later, three times, then 10 s more: about 75 s. With room for a slow runner.
         */
        const val SLOW_LINK_MS = 180_000L

        /** Longer than one more round of 5 s behind for 10 s would take. */
        const val NO_FOURTH_MS = 30_000L
        const val SOUND_POLL_MS = 50L
        const val POLL_MS = 100L
        const val TAG = "SoundLagE2eTest"
        const val NOTIFICATION_ONGOING = 1

        /** The detection time of [SETTINGS] and a tick, with room. */
        const val OUTAGE_MS = 25_000L

        /** Review of #309: the default detection time and the shortest the settings allow. */
        const val DEFAULT_DETECTION_S = 5
        const val SHORTEST_DETECTION_S = 3

        /** After the last renewal, so that an outage that follows it is seen too. */
        const val AFTER_RENEWAL_MS = 8_000L

        /** A camera whose sound is not sent continuously (F19a), on the test camera. */
        const val SILENT_FORMAT_PATH = "format-l16"

        /** 10 s held: far behind, under the detection time (15 s), so that the hold is no outage. */
        const val SILENCE_HOLD_MS = 10_000L

        /**
         * At least this far behind when catching up starts: 7.5 s at 1.1x lower it by some 0.75 s,
         * and 2.5 s of silence by some 2.75 s, so it is still over 5 s when the 10 s are up.
         */
        const val SILENCE_BEHIND_MS = 8_600L


        /**
         * The silence begins this long before 10 s after the line "catching up": more than two ticks.
         * One, because the 10 s can begin a tick before that line: at the tick in which the hold ends
         * the backlog still counts as the network's, which is far behind but nothing to catch up.
         * One more, because sound that arrived up to a tick ago still lets the reconnect go (big run
         * 52698080606, API 35: it came 9.0 s after the line, half a second into the silence).
         */
        const val SILENCE_BEFORE_DUE_MS = 2_500L
        val BEHIND = Regex("""the sound is behind \((\d+) ms""")

        /** A hold of 8 s is no outage (15 s), and the shortest grace period, so that the alarm comes soon. */
        val DYING_SETTINGS = AppSettings(detectionTimeSeconds = 15, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val ALARM_MARGIN_MS = 3_000L
        const val LOG_LINES = 60
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
