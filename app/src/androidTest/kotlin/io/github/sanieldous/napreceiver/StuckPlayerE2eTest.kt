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
import io.github.sanieldous.napreceiver.playback.PlayerProbe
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
 * sends no sound while the player is healthy, as one with suppression of pauses in a quiet room,
 * and Media3's audio renderer stays ready all the while (a test hook keeps the sink "pending", as
 * Media3's own sink is while its output runs dry): connected, no alarm; (4) the camera sends one
 * sound packet every 400 ms, as Opus with DTX does in silence, and the player plays them:
 * connected, no alarm.
 *
 * The hold is judged by the sound packets that keep arriving, never by the renderer (review of PR
 * #364): (3) shows the renderer's word is not taken, (4) that sparse packets a player plays are no hold.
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
        MonitorService.soundSinkPendingForTests = false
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
        assertTrue("the log says by which sign: ${DiagnosticLog.text()}", "sound packets of the camera arriving for " in DiagnosticLog.text())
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
        assertTrue("the log says by which sign: ${DiagnosticLog.text()}", "the playback thread has not answered for " in DiagnosticLog.text())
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
     * period together, and than the 30 s after which Media3's own detector of a stuck player gives an
     * error on an emulator (10 s on a phone; the app switches it off): connected all the time, no alarm. Its audio renderer stays ready all the
     * while, as on a phone whose output does not run dry in Media3's eyes: the sink says it has
     * sound to play (a test hook), so that the test does not rest on the emulator, whose output is
     * taken away every ~570 ms of silence and lets the player flap (run 51815009218).
     */
    @Test
    fun aQuietCameraWithAHealthyPlayerDoesNotAlarm() {
        start()
        val meter = checkNotNull(MonitorMode.levelMeter)
        DiagnosticLog.clear()
        val dropped = checkNotNull(relay).droppedAudioPackets.get()
        val pictures = checkNotNull(relay).videoPackets.get()
        MonitorService.soundSinkPendingForTests = true
        val cutAt = SystemClock.elapsedRealtime()
        checkNotNull(relay).audio = false
        var readySinceMs: Long? = null
        var longestReadyMs = 0L
        while (SystemClock.elapsedRealtime() < cutAt + QUIET_MS) {
            val log = DiagnosticLog.text()
            assertEquals("F19a: no outage for a quiet camera: $log", WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse("no alarm: $log", MonitorMode.alarm)
            val now = SystemClock.elapsedRealtime()
            if (playbackState() == PLAYER_READY) {
                val since = readySinceMs ?: now.also { readySinceMs = it }
                longestReadyMs = maxOf(longestReadyMs, now - since)
            } else {
                readySinceMs = null
            }
            SystemClock.sleep(POLL_MS)
        }
        MonitorService.soundSinkPendingForTests = false
        // The positive control of the hook: the player stood ready, its audio renderer with it,
        // longer than Media3's detector waits, while no sound reached it. Only the debug build has the probe
        // that reads the player's state; on a release build (block 10 of the big run) this control is missing.
        if (BuildConfig.DEBUG) {
            assertTrue("the player stood ready through the silence: longest $longestReadyMs ms", longestReadyMs > MEDIA3_STUCK_MS)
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

    /**
     * (4) The camera sends one sound packet every 400 ms and drops the rest, as one with Opus DTX
     * in silence; the player decodes and plays each. Longer than detection time and grace period:
     * connected all the time, no alarm. What is asserted besides: the sparse packets kept arriving
     * (so the hold's first sign held all the time) and decoded sound kept reaching the level tap
     * (so it is the decoded sound that keeps the stream, as it would for a real DTX camera).
     */
    @Test
    fun aCameraWithSparseSoundPacketsThatThePlayerPlaysDoesNotAlarm() {
        start()
        val meter = checkNotNull(MonitorMode.levelMeter)
        DiagnosticLog.clear()
        val passed = checkNotNull(relay).audioPackets.get()
        val sparseAt = SystemClock.elapsedRealtime()
        checkNotNull(relay).audioEveryMs = SPARSE_MS
        var buffers = meter.totalBuffers
        var lastDecodedAt = sparseAt
        var longestWithoutSoundMs = 0L
        while (SystemClock.elapsedRealtime() < sparseAt + DETECTION_MS + GRACE_MS + TICKS_MS) {
            val log = DiagnosticLog.text()
            assertEquals("sparse packets that are played are no outage: $log", WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse("no alarm: $log", MonitorMode.alarm)
            val now = SystemClock.elapsedRealtime()
            if (meter.totalBuffers > buffers) {
                buffers = meter.totalBuffers
                lastDecodedAt = now
            }
            longestWithoutSoundMs = maxOf(longestWithoutSoundMs, now - lastDecodedAt)
            SystemClock.sleep(POLL_MS)
        }
        val sent = checkNotNull(relay).audioPackets.get() - passed
        val window = SystemClock.elapsedRealtime() - sparseAt
        checkNotNull(relay).audioEveryMs = 0
        assertTrue("the sparse packets kept arriving: $sent in $window ms", sent >= window / SPARSE_MS / 2)
        assertTrue("decoded sound kept coming: longest pause $longestWithoutSoundMs ms", longestWithoutSoundMs < DETECTION_MS)
        waitUntil("the tone is heard again", RECONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && meter.probeDbfs > TONE_HEARD_DBFS
        }
        assertFalse(MonitorMode.alarm)
    }

    /** The state of the service's player, read on the main thread ([PlayerProbe], debug builds). */
    private fun playbackState(): Int? {
        var state: Int? = null
        instrumentation.runOnMainSync { state = PlayerProbe.playbackState() }
        return state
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

        /** Player.STATE_READY. */
        const val PLAYER_READY = 3

        /** ExoPlayer.DEFAULT_STUCK_PLAYING_DETECTION_TIMEOUT_MS on an emulator (Media3 1.11.1). */
        const val MEDIA3_STUCK_MS = 30_000L

        /** The silence of a quiet camera: longer than that limit, with room for the first seconds and the last polls. */
        const val QUIET_MS = 36_000L

        /** One sound packet in this many ms, as Opus with DTX sends in silence. */
        const val SPARSE_MS = 400L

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
