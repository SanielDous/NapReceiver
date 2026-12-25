package io.github.sanieldous.napreceiver

import android.Manifest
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
 * Issue #312 (decision of 23.12.2026): a player that holds sound and plays none is an outage for
 * every sound format, with grace period and alarm as for every outage. Against the L16 camera of
 * scenario 15 (path "format-l16" of e2e/mediamtx.yml, led through a [TrackRelay]), a format that is
 * not sent continuously (F19a): before the fix its data alone kept it "connected", and a player
 * that waited or stood still while the packets kept coming never brought an alarm.
 *
 * Both sides: (1) the player waits with its sound in hand while the camera's packets keep flowing
 * (the video renderer holds it, a test hook of the debug build) and (2) its playback thread stands
 * still (a test hook) lead to the outage "no sound" and, for (1), to the alarm; (3) the camera
 * sends no sound while the player is healthy, as one with suppression of pauses in a quiet room:
 * connected, no alarm.
 */
@RunWith(AndroidJUnit4::class)
class StuckPlayerE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val url: String = cameraUrl.substringBeforeLast('/') + "/" + L16_PATH
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var relay: TrackRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        // The detailed log: the states of the player, for the positive control of (1).
        SettingsStore(context).save(SHORT.copy(diagnosticLog = true))
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TrackRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        notifications.cancelAll()
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        MonitorService.videoHoldsPlayerForTests = false
        MonitorService.playbackThreadHangsForTests = false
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
                DiagnosticLog.verbose = false
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** (1) The player waits with the camera's sound in hand: outage after the detection time, alarm after the grace period. */
    @Test
    fun aPlayerThatWaitsWithItsSoundAlarms() {
        start()
        val meter = checkNotNull(MonitorMode.levelMeter)
        DiagnosticLog.clear()
        val heldAt = SystemClock.elapsedRealtime()
        MonitorService.videoHoldsPlayerForTests = true
        waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        assertTrue(
            "not before the detection time: ${SystemClock.elapsedRealtime() - heldAt} ms",
            SystemClock.elapsedRealtime() - heldAt >= DETECTION_MS - SLACK_MS,
        )
        assertEquals(context.getString(R.string.cause_no_audio), MonitorMode.causeText)
        // The positive controls: the player waited (buffering), and the camera's sound kept coming.
        // Decoded sound is no control here: each new attempt decodes into the output until it is
        // full, and the waiting player plays none of it.
        assertTrue(DiagnosticLog.text(), "playback state ${PLAYER_BUFFERING}" in DiagnosticLog.text())
        val packets = checkNotNull(relay).audioPackets.get()
        SystemClock.sleep(CHECK_MS)
        assertTrue("the camera's sound keeps arriving", checkNotNull(relay).audioPackets.get() > packets)
        waitUntil("the alarm", DETECTION_MS + GRACE_MS + TICKS_MS - (SystemClock.elapsedRealtime() - heldAt)) {
            MonitorMode.state == WatchdogState.ALARM
        }
        val waited = SystemClock.elapsedRealtime() - heldAt
        assertTrue("the alarm waited detection time and grace period: $waited ms", waited >= DETECTION_MS + GRACE_MS - SLACK_MS)
        waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
        Log.i(TAG, "a player that waits: alarm after $waited ms")

        // The player plays again: the stream comes back and the alarm ends (E1).
        MonitorService.videoHoldsPlayerForTests = false
        waitUntil("back with the sound", RECONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && meter.probeDbfs > TONE_HEARD_DBFS
        }
        waitUntil("no alarm sounds", UI_MS) { !MonitorMode.alarmSounding }
    }

    /**
     * (2) The playback thread stands still while the packets keep coming, as in a decoder that hangs
     * in the system: outage "no sound" at the detection time. Let go again before the stop of the
     * next attempt would wait long behind it, and the stream comes back.
     */
    @Test
    fun aPlaybackThreadThatStandsStillIsAnOutage() {
        start()
        val meter = checkNotNull(MonitorMode.levelMeter)
        DiagnosticLog.clear()
        val hungAt = SystemClock.elapsedRealtime()
        MonitorService.playbackThreadHangsForTests = true
        waitUntil("the playback thread stands still", UI_MS) { "the playback thread stands still for tests" in DiagnosticLog.text() }
        waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        assertTrue(
            "not before the detection time: ${SystemClock.elapsedRealtime() - hungAt} ms",
            SystemClock.elapsedRealtime() - hungAt >= DETECTION_MS - SLACK_MS,
        )
        assertEquals(context.getString(R.string.cause_no_audio), MonitorMode.causeText)
        val packets = checkNotNull(relay).audioPackets.get()
        val buffers = meter.totalBuffers
        SystemClock.sleep(CHECK_MS)
        assertTrue("the camera's sound keeps arriving", checkNotNull(relay).audioPackets.get() > packets)
        assertEquals("nothing is decoded while the thread stands still", buffers, meter.totalBuffers)
        Log.i(TAG, "a playback thread that stands still: outage after ${SystemClock.elapsedRealtime() - hungAt} ms")

        MonitorService.playbackThreadHangsForTests = false
        waitUntil("back with the sound", RECONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && meter.probeDbfs > TONE_HEARD_DBFS
        }
        assertFalse(MonitorMode.alarmSounding)
    }

    /**
     * (3) The other side (F19a): the camera sends its picture and no sound, a camera that suppresses
     * pauses in a quiet room, and the player is healthy. Longer than detection time and grace
     * period together: connected all the time, no alarm.
     */
    @Test
    fun aQuietCameraWithAHealthyPlayerDoesNotAlarm() {
        start()
        val meter = checkNotNull(MonitorMode.levelMeter)
        DiagnosticLog.clear()
        val dropped = checkNotNull(relay).droppedAudioPackets.get()
        val pictures = checkNotNull(relay).videoPackets.get()
        val cutAt = SystemClock.elapsedRealtime()
        checkNotNull(relay).audio = false
        while (SystemClock.elapsedRealtime() < cutAt + DETECTION_MS + GRACE_MS + TICKS_MS) {
            val log = DiagnosticLog.text()
            assertEquals("F19a: no outage for a quiet camera: $log", WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse("no alarm: $log", MonitorMode.alarm)
            SystemClock.sleep(POLL_MS)
        }
        // The positive controls: no sound reached the phone or its speaker, the picture went on.
        val buffers = meter.totalBuffers
        SystemClock.sleep(CHECK_MS)
        assertEquals("no decoded sound while the camera sends none", buffers, meter.totalBuffers)
        assertTrue("the relay dropped the sound", checkNotNull(relay).droppedAudioPackets.get() > dropped)
        assertTrue("the picture went on", checkNotNull(relay).videoPackets.get() > pictures)

        checkNotNull(relay).audio = true
        waitUntil("the sound is heard again", RECONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && meter.probeDbfs > TONE_HEARD_DBFS
        }
        assertFalse(MonitorMode.alarm)
    }

    /** Connected to the L16 camera, its tone heard. */
    private fun start() {
        CameraWake.wake(url)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, checkNotNull(relay).route(url), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val tracks = DiagnosticLog.text().lines().lastOrNull { "tracks: " in it }.orEmpty()
        assertTrue("the camera sends L16: $tracks", "audio/raw selected=true" in tracks)
        val meter = checkNotNull(MonitorMode.levelMeter)
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs > TONE_HEARD_DBFS }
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
                "watchdog \"${MonitorMode.watchdogText}\", cause \"${MonitorMode.causeText}\"\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val TAG = "StuckPlayerE2eTest"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val L16_PATH = "format-l16"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val TEST_TONE_HZ = 1000.0
        const val TONE_HEARD_DBFS = -30.0

        /** Player.STATE_BUFFERING as the service's log writes it. */
        const val PLAYER_BUFFERING = 2

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 10_000L

        /** A few ticks of the watchdog, the late probe of the playback thread and the time to publish the state. */
        const val TICKS_MS = 8_000L

        /** The poll of the test and the tick of the service. */
        const val SLACK_MS = 1_000L
        const val CHECK_MS = 2_000L
        const val CONNECT_MS = 30_000L
        const val RECONNECT_MS = 60_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
    }
}
