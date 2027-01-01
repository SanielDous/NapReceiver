package io.github.sanieldous.napreceiver

import android.Manifest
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
import io.github.sanieldous.napreceiver.playback.LevelMeter
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.time.Duration
import java.time.LocalTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F5, F5a, issue #280 and step B of issue #179 (decision of 23.12.2026): a new session never waits
 * for its picture. Against the test camera ("cam", H.264 with a key frame every 2 s and the 1000 Hz
 * tone in G.711), led through a [TrackRelay].
 *
 * A camera that offers a picture and sends none (the relay drops it from the start): the sound
 * starts in the usual time, the home screen says that there is no picture yet, and after 15 s that
 * no new picture comes; nothing reconnects for it, no decoder is restarted, no outage. When the
 * picture comes after all, it joins the running sound: the first frame within a key frame, and the
 * player never waits 1 s or more for it (N8). Such a picture stays late for good: Media3's H.264
 * reader counts its time from its own first packet, which came 15 s after the sound's, so every
 * frame is 15 s late for the clock of the sound. The test measures what reaches the screen then
 * (frames shown of those that left the decoder, per window) and writes it to the test output.
 *
 * The usual camera: the times of its first start, in the test output, for the comparison before
 * and after the change (first sound, plays, first frame).
 *
 * Every session plays within [SessionTimes.PLAYS_AFTER_SOUND_READY_MS] of its sound being ready.
 *
 * A player that never plays (the video renderer made to hold it from the start, the only thing
 * that still can): the start fails as "sound arrives, but playback does not start", with no
 * alarm and never "connected" (F22a, issue #179, step A).
 */
@RunWith(AndroidJUnit4::class)
class SoundWithoutPictureE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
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
        // The detailed log from the start: which renderer was ready when, and the waits.
        SettingsStore(context).save(SHORT)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TrackRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        // The app must be on screen, otherwise Android does not let it start the service; it stays
        // in front, so that the screen shows the picture.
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
                MonitorService.videoHoldsPlayerForTests = false
                DiagnosticLog.verbose = false
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    @Test
    fun aCameraThatSendsNoPictureStartsWithItsSoundAndThePictureJoinsLater() {
        relay().video = false
        val meter = start()
        val log = DiagnosticLog.text()
        Log.i(TAG, "no picture: ${sessionLine(log)}")
        SessionTimes.assertPlayedSoonAfterSound(log, "start")
        assertFalse("no picture yet: $log", FIRST_FRAME_ON_SCREEN in log)
        assertTrue("the home screen says that there is no picture yet", MonitorMode.pictureAwaited)
        // F8, issue #323: the camera describes a picture track, so it is not told as one without.
        assertFalse("a picture track is described", MonitorMode.noPictureTrack)
        assertTrue("the relay dropped the picture", relay().droppedVideoPackets.get() > 0)
        assertEquals("and passed none of it", 0, relay().videoPackets.get())

        // F5a: the picture is told as not up to date after 15 s; nothing else happens for it.
        DiagnosticLog.verbose = true
        val waits = WaitSpan.begin()
        waitUntil("the picture is told as old", PICTURE_OLD_MS + UI_MS) { MonitorMode.pictureOld }
        val oldLog = DiagnosticLog.text()
        assertTrue("the log says that no video came in: $oldLog", "no video came in" in oldLog)
        assertFalse("no decoder restarted for a picture that never came: $oldLog", "video decoder restarted" in oldLog)
        assertFalse("no decoder off: $oldLog", "video decoder off" in oldLog)
        assertFalse("no outage: $oldLog", "-> INTERRUPTED" in oldLog)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertTrue("the tone still arrives: ${meter.probeDbfs} dBFS", meter.probeDbfs > TONE_HEARD_DBFS)

        // The picture comes after all: it joins the sound that plays.
        val videoAt = SystemClock.elapsedRealtime()
        relay().video = true
        waitUntil("the picture is on the screen", KEY_FRAME_INTERVAL_MS + UI_MS) { FIRST_FRAME_ON_SCREEN in DiagnosticLog.text() }
        val joinedMs = SystemClock.elapsedRealtime() - videoAt
        waitUntil("the notices of an old picture and of none yet go", UI_MS) { !MonitorMode.pictureOld && !MonitorMode.pictureAwaited }
        SystemClock.sleep(SETTLE_MS)
        val joinLog = DiagnosticLog.text()
        Log.i(TAG, "the picture joined ${joinedMs} ms after the relay let it through; waits ${waits.waitsMs(joinLog)} ms")
        waits.assertNoLongWait("the picture joined the running sound", joinLog)
        assertFalse("no outage: $joinLog", "-> INTERRUPTED" in joinLog)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertTrue("the tone still arrives: ${meter.probeDbfs} dBFS", meter.probeDbfs > TONE_HEARD_DBFS)

        // What the late picture looks like: frames shown and frames out of the decoder per window
        // (the camera sends 15 a second; the service counts once a second).
        val windows = (1..LAG_WINDOWS).map {
            val shownBefore = MonitorService.shownVideoFrames
            val outBefore = MonitorService.videoFramesOut
            SystemClock.sleep(LAG_WINDOW_MS)
            (MonitorService.shownVideoFrames - shownBefore) to (MonitorService.videoFramesOut - outBefore)
        }
        val lagLog = DiagnosticLog.text()
        Log.i(TAG, "after the join, per ${LAG_WINDOW_MS} ms (shown, out of the decoder): $windows; " +
            "minute lines: ${lagLog.lines().filter { "video frames" in it }.takeLast(2)}")
        assertTrue("the picture moves in every window after the join: $windows", windows.all { it.first > 0 })
        assertFalse("never told as old after the join: $lagLog", MonitorMode.pictureOld)
    }

    @Test
    fun aPlayerThatNeverPlaysEndsAsAFailedStartWithoutAlarm() {
        // The only thing that can still hold the player before it plays (issue #280).
        MonitorService.videoHoldsPlayerForTests = true
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        val startedAt = SystemClock.elapsedRealtime()
        val seen = linkedMapOf<String, Long>()
        var sound = 0
        waitUntil("the failed start", NOT_PLAYING_END_MS) {
            DiagnosticLog.verbose = true
            val key = "${MonitorMode.state}${if (MonitorMode.alarm) " alarm" else ""}"
            if (key !in seen) seen[key] = SystemClock.elapsedRealtime() - startedAt
            sound = maxOf(sound, MonitorMode.levelMeter?.totalBuffers ?: 0)
            MonitorMode.noticeStartFailed
        }
        val endedAt = SystemClock.elapsedRealtime() - startedAt
        val log = DiagnosticLog.text()
        Log.i(TAG, "a player that never plays: states at ms $seen; start failed after $endedAt ms; sound buffers $sound")
        assertFalse("the player never played: $seen, log: $log", "playback state 3" in log)
        assertTrue("sound was decoded all the same: $seen, log: $log", sound > 0)
        assertFalse("never shown as connected: $seen", WatchdogState.CONNECTED.name in seen)
        assertFalse("never connected: $log", "-> CONNECTED" in log)
        assertFalse("no alarm: $seen, log: $log", "-> ALARM" in log || seen.keys.any { it.endsWith(" alarm") })
        assertTrue("the failed start is logged: $log", "monitoring did not start, cause PLAYBACK_NOT_STARTED" in log)
        assertEquals(
            context.getString(R.string.notice_start_failed_title) + ": " + context.getString(R.string.cause_playback_not_started),
            MonitorMode.notice,
        )
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        // F22a: the start ends the grace period after it began. Sound under way that began before
        // then holds the end for at most the stabilisation time of 3 s from its beginning (a new
        // attempt's first sound just before the grace period ends), so the latest end is grace +
        // 3 s + a tick: 13.5 s measured in the probe of the review of PR #304 (round 2), never an
        // alarm. The bound adds a second tick and the poll for a slow runner.
        val connectingAt = checkNotNull(seen[WatchdogState.CONNECTING.name]) { "connecting: $seen" }
        assertTrue("not later than the rule allows: $seen, ended at $endedAt", endedAt - connectingAt <= NOT_PLAYING_LATEST_END_MS)
    }

    @Test
    fun theUsualCameraPlaysItsSoundInTheUsualTime() {
        start()
        waitUntil("the picture is on the screen", KEY_FRAME_INTERVAL_MS + UI_MS) { FIRST_FRAME_ON_SCREEN in DiagnosticLog.text() }
        val log = DiagnosticLog.text()
        val playsMs = SessionTimes.playsAfter(log, "start").last()
        // The comparison before and after the change of issue #280, from the test output. The
        // session's line is written as it plays; the first frame may come later, timed from it.
        val line = sessionLine(log)
        val frameLine = log.lines().first { FIRST_FRAME_ON_SCREEN in it }
        val frameAfterPlayMs = Duration.between(LocalTime.parse(line.take(TIME_LENGTH)), LocalTime.parse(frameLine.take(TIME_LENGTH))).toMillis()
        Log.i(TAG, "usual camera: $line; first frame on the screen ${playsMs + frameAfterPlayMs} ms after the beginning")
        SessionTimes.assertPlayedSoonAfterSound(log, "start")
    }

    /** Monitoring through the relay until connected and the tone arrives; the level meter. */
    private fun start(): LevelMeter {
        CameraWake.wake(cameraUrl)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val meter = checkNotNull(MonitorMode.levelMeter)
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs > TONE_HEARD_DBFS }
        waitUntil("the log says how the session started", UI_MS) { SESSION_LINE.containsMatchIn(DiagnosticLog.text()) }
        return meter
    }

    private fun sessionLine(log: String): String = log.lines().last { SESSION_LINE.containsMatchIn(it) }

    private fun relay(): TrackRelay = checkNotNull(relay)

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "watchdog \"${MonitorMode.watchdogText}\", cause \"${MonitorMode.causeText}\", notice \"${MonitorMode.notice}\"\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    companion object {
        private const val TAG = "SoundWithoutPictureE2eTest"
        private const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        private const val RTSP_PORT = 554
        private const val ANDROID_17 = 37
        private const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val TEST_TONE_HZ = 1000.0
        private const val TONE_HEARD_DBFS = -30.0
        private const val FIRST_FRAME_ON_SCREEN = "first video frame on the screen"
        private val SESSION_LINE = Regex("start plays: first sound after .*")

        /** "14:48:30.318", the time at the start of each line of the diagnostic log. */
        private const val TIME_LENGTH = 12

        /** T3: the shortest detection time and grace period the settings allow, with the detailed log. */
        private val SHORT = AppSettings(
            detectionTimeSeconds = 3,
            gracePeriodSeconds = 10,
            maxReconnectDelaySeconds = 5,
            diagnosticLog = true,
        )

        private const val GRACE_MS = 10_000L

        /** The grace period, a slow runner and a few ticks: the failed start comes by then. */
        private const val NOT_PLAYING_END_MS = 40_000L

        /** Grace period, the 3 s of sound under way that may hold the end of a start, and two ticks. */
        private const val NOT_PLAYING_LATEST_END_MS = GRACE_MS + 3_000L + 2_000L

        /** After the late picture joined: windows of this length in which its frames are counted. */
        private const val LAG_WINDOWS = 5
        private const val LAG_WINDOW_MS = 2_000L

        /** The test camera's key frame interval (`-g 30` at 15 frames a second). */
        private const val KEY_FRAME_INTERVAL_MS = 2_000L

        /** GatedVideoRenderer.PICTURE_OLD_AFTER_MS. */
        private const val PICTURE_OLD_MS = 15_000L
        private const val SETTLE_MS = 3_000L
        private const val CONNECT_MS = 30_000L
        private const val UI_MS = 15_000L
        private const val POLL_MS = 100L
        private const val LOG_LINES = 40
    }
}
