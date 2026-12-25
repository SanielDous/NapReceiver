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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F18b, scenario 12b of section 13.3: a background stream of its own that the camera does not
 * know gives way to the main stream, without an alarm; a failure that is not the stream's own does
 * not. The test camera's path "empty" plays the dead stream: nobody publishes to it, so the server
 * answers DESCRIBE with 404, as a camera does for a profile it no longer has.
 */
@RunWith(AndroidJUnit4::class)
class BackgroundFallbackE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val deadUrl: String = cameraUrl.substringBeforeLast('/') + "/empty"

    /** A stream with a picture and no audio track, the path "silent" of e2e/mediamtx.yml. */
    private val silentUrl: String = cameraUrl.substringBeforeLast('/') + "/silent"
    private var relay: TcpRelay? = null

    /** A working stream other than the main one: the same tone as AAC, without a picture. */
    private val aacUrl: String =
        InstrumentationRegistry.getArguments().getString("aacCameraUrl") ?: (cameraUrl.substringBeforeLast('/') + "/aac")
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        // The default settings: a grace period of 30 s, a detection time of 5 s.
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        MonitorService.backgroundDelayForTestsMs = BACKGROUND_DELAY_MS
    }

    @After
    fun tearDown() {
        MonitorService.noHomeNetworkForTests = false
        MonitorService.backgroundDelayForTestsMs = null
        try {
            instrumentation.runOnMainSync { MonitorMode.set(true) }
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                scenario.close()
                Cleanup.clearStores(context)
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The screen is locked, the app changes to the background stream, and the camera does not know
     * it. The app goes back to the main stream at once and stays there, without an alarm: the
     * notification and the home screen say so quietly, and the log has one line without addresses.
     * Opening and leaving the app again changes nothing: both modes use the main stream now.
     */
    @Test
    fun aDeadBackgroundStreamGivesWayToTheMainStream() {
        start(cameraUrl, deadUrl)
        DiagnosticLog.clear()
        val lockedAt = SystemClock.elapsedRealtime()
        instrumentation.runOnMainSync { MonitorMode.set(false) }

        waitUntil("the background stream failed and the main stream is back", FALLBACK_MS) {
            "background stream failed (stream_refused), the main stream is used for the rest of this run" in DiagnosticLog.text() &&
                MonitorMode.state == WatchdogState.CONNECTED &&
                "mode change to the background stream:" in DiagnosticLog.text()
        }
        val log = DiagnosticLog.text()
        assertTrue("the next attempt went to the main stream: $log", "the next attempt goes to the main stream" in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        // The line of the fallback names no address and no credentials.
        val line = log.lines().single { "background stream failed" in it }
        assertFalse(line, "rtsp" in line || "tester" in line || "secret" in line || "10.0.2.2" in line)

        // Quietly: the line below the state and the home screen say it, with no alarm.
        val short = context.getString(R.string.notification_stream_fallback)
        waitUntil("the notification says the main stream runs", UI_MS) { short in ongoingText() }
        assertEquals(context.getString(R.string.home_stream_fallback), MonitorMode.streamText)

        // Monitoring goes on without an alarm, past the grace period of the change.
        while (SystemClock.elapsedRealtime() - lockedAt < GRACE_MS + WATCH_MARGIN_MS) {
            assertNotEquals("no alarm: ${DiagnosticLog.text()}", WatchdogState.ALARM, MonitorMode.state)
            SystemClock.sleep(POLL_MS)
        }
        assertEquals(DiagnosticLog.text(), WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)

        // Both modes use the main stream for the rest of the run: no change of mode any more.
        DiagnosticLog.clear()
        instrumentation.runOnMainSync { MonitorMode.set(true) }
        SystemClock.sleep(BACKGROUND_DELAY_MS)
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        SystemClock.sleep(BACKGROUND_DELAY_MS + SETTLE_MS)
        val after = DiagnosticLog.text()
        assertFalse("no change of mode: $after", "mode change" in after)
        assertFalse("the background stream is not tried again: $after", "player error" in after)
        assertEquals(after, WatchdogState.CONNECTED, MonitorMode.state)
        assertTrue("still said: ${ongoingText()}", short in ongoingText())
    }

    /**
     * A background stream without an audio track (it was saved unchecked, or the camera's profile
     * lost its sound) gives way to the main stream as well, without an alarm.
     */
    @Test
    fun aBackgroundStreamWithoutSoundGivesWayToTheMainStream() {
        start(cameraUrl, silentUrl)
        DiagnosticLog.clear()
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        waitUntil("the background stream failed and the main stream is back", FALLBACK_MS) {
            "background stream failed (no_audio_track), the main stream is used for the rest of this run" in DiagnosticLog.text() &&
                MonitorMode.state == WatchdogState.CONNECTED &&
                "mode change to the background stream:" in DiagnosticLog.text()
        }
        val log = DiagnosticLog.text()
        assertFalse("no failed start, no alarm: $log", "-> ALARM" in log || "-> OFF" in log)
        assertTrue("the main stream plays with sound: $log", "audio/g711" in log.substringAfter("background stream failed"))
        assertEquals("", MonitorMode.notice)
    }

    /**
     * The main stream fails too after the fallback: the alarm comes when it would have without the
     * fallback, a grace period after the change of mode began, and only once. Both streams go
     * through a relay that gives the sessions opened from now on the camera's answers but no
     * picture and no sound.
     */
    @Test
    fun ifTheMainStreamFailsTooTheAlarmComesOnTime() {
        SettingsStore(context).save(AppSettings(gracePeriodSeconds = SHORT_GRACE_S))
        val camera = Uri.parse(cameraUrl)
        val relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, filtering = true)
        this.relay = relay
        start(relay.route(cameraUrl), relay.route(deadUrl))
        DiagnosticLog.clear()
        relay.mediaDelayMs = TcpRelay.NEVER
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        val toBackground = context.getString(R.string.watchdog_switching_background)
        waitUntil("the change of mode begins", UI_MS) { MonitorMode.watchdogText == toBackground }
        val switchSeenAt = SystemClock.elapsedRealtime()
        waitUntil("the alarm", SHORT_GRACE_S * 1_000L + UI_MS) { MonitorMode.state == WatchdogState.ALARM }
        val alarmAfterMs = SystemClock.elapsedRealtime() - switchSeenAt
        val log = DiagnosticLog.text()
        assertTrue("the fallback came first: $log", "background stream failed (stream_refused)" in log)
        // The switch was seen a moment after it began; the alarm is due a grace period after that
        // beginning, at the next tick of the watchdog.
        assertTrue(
            "the alarm a grace period after the change, not $alarmAfterMs ms: $log",
            alarmAfterMs in SHORT_GRACE_S * 1_000L - SEEN_LATE_MS..SHORT_GRACE_S * 1_000L + TICKS_MS,
        )
        // The alarm that comes is heard: its tone has started on the alarm stream (F23, N3).
        waitUntil("the alarm sound plays on the alarm stream", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
        SystemClock.sleep(SETTLE_MS)
        assertEquals("one alarm: ${DiagnosticLog.text()}", 1, DiagnosticLog.text().lines().count { "alarm, cause" in it })
    }

    /**
     * Scenario 12c, the sequence of a device test: the camera serves its background stream with
     * sound and ends the connection about a second later, every time, while the main stream works.
     * A relay before the background stream plays that camera; the main stream goes to the camera
     * directly. The app goes back to the main stream after the first such session, with its very
     * next attempt, and stays there without an alarm.
     */
    @Test
    fun aBackgroundStreamThatTheCameraEndsAfterASecondGivesWayToTheMainStream() {
        val camera = Uri.parse(cameraUrl)
        val relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, filtering = true)
        this.relay = relay
        relay.mediaLifetimeMs = SHORT_LIFE_MS
        start(cameraUrl, relay.route(cameraUrl))
        DiagnosticLog.clear()
        val lockedAt = SystemClock.elapsedRealtime()
        instrumentation.runOnMainSync { MonitorMode.set(false) }

        // The change was connected when the camera ended it: only a connection after the fallback counts.
        val fallbackSaid = "background stream failed (ended_early), the main stream is used for the rest of this run"
        waitUntil("the background stream ended early and the main stream is back", FALLBACK_MS) {
            val text = DiagnosticLog.text()
            fallbackSaid in text && "-> CONNECTED" in text.substringAfter(fallbackSaid) && MonitorMode.state == WatchdogState.CONNECTED
        }
        val backAfterMs = SystemClock.elapsedRealtime() - lockedAt
        val log = DiagnosticLog.text()
        // As on the phone: the change brought sound, and then the camera ended the connection.
        assertTrue("the change had sound: $log", "mode change to the background stream: first sound after" in log)
        val fallbackLine = log.lines().indexOfFirst { "background stream failed" in it }
        // Media3 does not report the end; should it fail on the end instead, that is the same.
        val endLine = log.lines().indexOfFirst { "the camera ended the connection" in it || "player error" in it }
        assertTrue("the end came first: $log", endLine in 0 until fallbackLine)
        // The background stream was tried once; the very next attempt went to the main stream, said once.
        assertEquals(log, 1, relay.endedConnections.get())
        assertEquals(log, 1, log.lines().count { "the next attempt goes to the main stream" in it })
        assertFalse("no second attempt was needed: $log", "reconnect attempt 2 " in log)
        assertTrue("the main stream plays, with its picture: $log", "video/avc" in log.substringAfter("the next attempt goes to the main stream"))
        // Lock, the delay of the change, the session of a second, one wait and the return of 3 s.
        assertTrue("back after $backAfterMs ms: $log", backAfterMs < PROMPT_RETURN_MS)
        // The line of the fallback names no address and no credentials.
        val line = log.lines()[fallbackLine]
        assertFalse(line, "rtsp" in line || "tester" in line || "secret" in line || "10.0.2.2" in line || "127.0.0.1" in line)

        // Quietly: the line below the state and the home screen say it, with no alarm.
        val short = context.getString(R.string.notification_stream_fallback)
        waitUntil("the notification says the main stream runs", UI_MS) { short in ongoingText() }
        assertEquals(context.getString(R.string.home_stream_fallback), MonitorMode.streamText)

        // Monitoring goes on without an alarm, past the grace period from the end of the session.
        while (SystemClock.elapsedRealtime() - lockedAt < GRACE_MS + WATCH_MARGIN_MS) {
            assertNotEquals("no alarm: ${DiagnosticLog.text()}", WatchdogState.ALARM, MonitorMode.state)
            SystemClock.sleep(POLL_MS)
        }
        val after = DiagnosticLog.text()
        assertEquals(after, WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse("no alarm: $after", "-> ALARM" in after)
        assertFalse(MonitorMode.alarm)
        assertEquals(after, 1, relay.endedConnections.get())
    }

    /**
     * The other side of scenario 12c: a background stream that played for longer than the early
     * end of F18b and then loses the camera, both streams alike, is an outage and no fallback.
     * Both streams go through one relay, the camera's own server; the relay drops every connection
     * and refuses new ones, and lets them through again.
     */
    @Test
    fun aBackgroundStreamThatPlayedAWhileAndLosesTheCameraDoesNotFallBack() {
        val camera = Uri.parse(cameraUrl)
        val relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        this.relay = relay
        start(relay.route(cameraUrl), relay.route(aacUrl))
        DiagnosticLog.clear()
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        // The change has ended and the background stream (AAC) plays with sound. Its first sound may
        // come later than the detection time on a slow emulator: then the change ends as an outage
        // ("no sound") and the same session connects once its sound arrives. Both ways it is the
        // session of the change, and the time it played is counted from its first sound, so both
        // are the precondition: CONNECTED after the line of the change, on the AAC stream.
        waitUntil("the background stream plays", PLAYS_MS) {
            val text = DiagnosticLog.text()
            "mode change to the background stream:" in text && "audio/mp4a-latm" in text &&
                MonitorMode.state == WatchdogState.CONNECTED
        }
        // Longer than the early end (10 s), with a margin.
        SystemClock.sleep(PLAYED_MS)
        val playedLog = DiagnosticLog.text()
        assertEquals(playedLog, WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse("no fallback: $playedLog", "background stream failed" in playedLog)
        assertFalse("no alarm: $playedLog", "-> ALARM" in playedLog)
        // Only the outage from here on: a slow start may have logged lines of its own.
        DiagnosticLog.clear()

        relay.cut()
        waitUntil("the outage, with attempts that find no camera", NO_WAY_MS) {
            MonitorMode.state == WatchdogState.INTERRUPTED && "reconnect attempt 2 " in DiagnosticLog.text()
        }
        val outageLog = DiagnosticLog.text()
        assertFalse("no fallback: $outageLog", "background stream failed" in outageLog)
        assertFalse(outageLog, "the next attempt goes to the main stream" in outageLog)

        relay.pass()
        waitUntil("the background stream is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val log = DiagnosticLog.text()
        assertTrue("the background stream plays again, with AAC: $log", "audio/mp4a-latm" in log.substringAfter("reconnect attempt 2 "))
        assertFalse("no fallback: $log", "background stream failed" in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertEquals("", MonitorMode.streamText)
    }

    /**
     * A change to the background stream while the app has no way to the camera (N4a) fails as
     * "no Wi-Fi" on both streams alike: no fallback. Once the way is back, the attempt goes to the
     * background stream, which works.
     */
    @Test
    fun aFailureOfTheWayDoesNotFallBack() {
        start(cameraUrl, aacUrl)
        DiagnosticLog.clear()
        MonitorService.noHomeNetworkForTests = true
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        waitUntil("the change found no way, more than once", NO_WAY_MS) {
            MonitorMode.state == WatchdogState.INTERRUPTED && "reconnect attempt 2 " in DiagnosticLog.text()
        }
        val noWayLog = DiagnosticLog.text()
        assertEquals(noWayLog, context.getString(R.string.cause_network_lost), MonitorMode.causeText)
        assertFalse("no fallback: $noWayLog", "background stream failed" in noWayLog)
        assertFalse(noWayLog, "the next attempt goes to the main stream" in noWayLog)

        MonitorService.noHomeNetworkForTests = false
        waitUntil("the background stream connects", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val log = DiagnosticLog.text()
        assertTrue("the background stream plays, with AAC: $log", "audio/mp4a-latm" in log)
        assertFalse("no fallback: $log", "background stream failed" in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertEquals("", MonitorMode.streamText)
        assertFalse(ongoingText(), context.getString(R.string.notification_stream_fallback) in ongoingText())
    }

    private fun start(main: String, background: String) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, main, background))
        waitUntil("state is CONNECTED", START_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /** The text of the ongoing notification of the service (its id 1). */
    private fun ongoingText(): String =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ONGOING }
            ?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\"\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val NOTIFICATION_ONGOING = 1
        const val RTSP_PORT = 554
        const val SHORT_GRACE_S = 10

        /** How late the test may see the change begin: its poll and the publishing of the state. */
        const val SEEN_LATE_MS = 1_000L

        /** A tick of the watchdog, the publishing of the state and the poll, for a slow runner. */
        const val TICKS_MS = 3_000L

        /** The change to the background stream follows this long after the app left the screen. */
        const val BACKGROUND_DELAY_MS = 1_000L
        const val START_MS = 30_000L

        /** Change, refusal and the main stream's first sound, well within the grace period of 30 s. */
        const val FALLBACK_MS = 25_000L
        const val GRACE_MS = 30_000L
        const val WATCH_MARGIN_MS = 5_000L
        const val SETTLE_MS = 3_000L
        const val NO_WAY_MS = 20_000L

        /** How long the camera of scenario 12c serves its background stream before it ends it. */
        const val SHORT_LIFE_MS = 1_200L

        /**
         * Scenario 12c: from the lock to the main stream's return, about 1 + 1.5 + 1 + 1 + 3 s, with
         * room for a slow runner. Without its prompt attempt (a wait for a stuck attempt, then 2 s)
         * it takes 5 s more and needs a second attempt, which the test sees in the log.
         */
        const val PROMPT_RETURN_MS = 15_000L

        /**
         * The delay of the change, the longest an attempt that the camera answered waits for its
         * sound with the grace period of 30 s (15 s), the stabilisation time after an outage (3 s),
         * and room for a slow runner.
         */
        const val PLAYS_MS = 30_000L

        /** Longer than the early end of F18b (10 s). */
        const val PLAYED_MS = 13_000L
        const val RECONNECT_MS = 30_000L
        const val UI_MS = 10_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
