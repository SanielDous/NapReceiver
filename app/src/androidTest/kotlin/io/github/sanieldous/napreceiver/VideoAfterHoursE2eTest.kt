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
import io.github.sanieldous.napreceiver.core.stream.SessionRenewal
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
 * Issue #150, F5b: Media3 1.11.1 lets the times of the video fall back to the start of a
 * connection 13 h 15 min 22 s into it, against the test camera of `e2e/start-camera.sh` behind a
 * [TcpRelay] that brings that moment within seconds ([TcpRelay.videoTimesFallBackAfterMs]).
 *
 * First without the renewal, to show what the relay provokes: the picture stops while the sound
 * plays on. Then the renewal as the app runs it, with its hours shortened to seconds: renewed
 * before the limit, the picture never stops; held up past it, the picture comes back with the
 * renewal. The sound is never gone for longer than a change of mode and nothing counts as an outage.
 */
@RunWith(AndroidJUnit4::class)
class VideoAfterHoursE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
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
        SetupMarker(context).finished = true
        SettingsStore(context).save(QUICK)
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, filtering = true)
        // The app stays in front, so that the screen shows the picture.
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
                MonitorService.sessionRenewalForTests = null
                MonitorService.sessionRenewalOffForTests = false
                DiagnosticLog.verbose = false
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The positive control: without the renewal the video's times fall back, the picture stops
     * moving and stays so, while the sound plays on without a gap and the connection stands.
     */
    @Test
    fun withoutTheRenewalThePictureStopsWhenTheVideoTimesFallBack() {
        MonitorService.sessionRenewalOffForTests = true
        relay().videoTimesFallBackAfterMs = FALL_BACK_MS
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        val before = framesShownIn(MEASURE_MS)
        assertEquals("the times have not fallen back yet", 0, relay().videoTimesFellBack.get())
        waitUntil("the video's times fall back", FALL_BACK_MS + UI_MS) { relay().videoTimesFellBack.get() > 0 }
        val shownAtFallBack = MonitorService.shownVideoFrames
        val gapMs = SoundWatch().watch(STOPPED_WATCH_MS)
        val after = MonitorService.shownVideoFrames - shownAtFallBack
        val log = DiagnosticLog.text()
        note("without the renewal: $before frames shown in $MEASURE_MS ms before, $after in $STOPPED_WATCH_MS ms after; longest sound gap $gapMs ms")
        assertTrue("frames were shown before: $before", before > 0)
        assertTrue(
            "the picture stopped: $before frames in $MEASURE_MS ms before, $after in $STOPPED_WATCH_MS ms after. " +
                "If it no longer stops after a change of Media3, RtpReaderUtils.toSampleTimeUs may count past " +
                "32 bits now: check, and the renewal of F5b may go. Log: $log",
            after * MEASURE_MS * STOPPED_SHARE < before * STOPPED_WATCH_MS,
        )
        assertSoundFlowed(gapMs)
        assertFalse("nothing was renewed: $log", RENEWED in log || RENEWING in log)
        assertFalse("no outage: $log", "-> INTERRUPTED" in log)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * The renewal before the limit, as the app runs it with hours shortened to seconds: renewed
     * twice, each connection before its video's times fall back, so the picture never stops. Each
     * renewal is a change like one of mode: the sound is back within the detection time, nothing
     * counts as an outage, and the state is "connected" again.
     */
    @Test
    fun aRenewalBeforeTheLimitKeepsThePictureMoving() {
        MonitorService.sessionRenewalForTests = SessionRenewal.Timing(quietFromMs = 4_000, dueFromMs = RENEW_MS, limitMs = LIMIT_MS)
        relay().videoTimesFallBackAfterMs = FALL_BACK_MS
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        // Window after window, the picture moves, across at least two renewals.
        val shown = mutableListOf<Long>()
        val sound = SoundWatch()
        repeat(WINDOWS) {
            val from = MonitorService.shownVideoFrames
            sound.watch(WINDOW_MS)
            shown += MonitorService.shownVideoFrames - from
        }
        val gapMs = sound.longestMs
        waitUntil("connected again", UI_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val log = DiagnosticLog.text()
        val renewals = Regex("connection renewed: first sound after (\\d+) ms, connected after (\\d+) ms").findAll(log).toList()
        note("renewed before the limit: frames shown per $WINDOW_MS ms $shown; longest sound gap $gapMs ms; ${renewals.map { it.value }}")
        assertTrue("renewed at least twice: $log", renewals.size >= 2)
        assertTrue("at its latest time: $log", "renewing the connection after 0 h 0 min, at its latest time, quiet or not" in log)
        assertEquals("no connection got as far as the fall-back of its video: $log", 0, relay().videoTimesFellBack.get())
        assertTrue("the picture moved in every window: $shown, log: $log", shown.all { it > 0 })
        assertFalse("no outage, no alarm: $log", "-> INTERRUPTED" in log || "-> ALARM" in log || "player error" in log)
        assertFalse("never stood still: $log", STOOD_STILL in log)
        assertTrue("the sound was back within the detection time: $gapMs ms", gapMs < DETECTION_MS)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * Held up past the limit (on a phone by an alarm), the picture stands still from the fall-back
     * on; the renewal comes as soon as it may and brings it back, the sound never stops for longer
     * than a change.
     */
    @Test
    fun aRenewalPastTheLimitBringsThePictureBack() {
        // Only past the limit, as if an alarm had held it up until then.
        MonitorService.sessionRenewalForTests = SessionRenewal.Timing(quietFromMs = LATER_MS, dueFromMs = LATER_MS, limitMs = LATE_LIMIT_MS)
        relay().videoTimesFallBackAfterMs = FALL_BACK_MS
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the video's times fall back", FALL_BACK_MS + UI_MS) { relay().videoTimesFellBack.get() > 0 }
        val atFallBack = MonitorService.shownVideoFrames
        val sound = SoundWatch()
        val deadline = SystemClock.elapsedRealtime() + LATE_LIMIT_MS + UI_MS
        while (RENEWED !in DiagnosticLog.text()) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("not renewed: ${DiagnosticLog.text()}")
            sound.watch(POLL_MS)
        }
        val stoodStill = MonitorService.shownVideoFrames - atFallBack
        val afterRenewal = MonitorService.shownVideoFrames
        sound.watch(MEASURE_MS)
        val gapMs = sound.longestMs
        val back = MonitorService.shownVideoFrames - afterRenewal
        val log = DiagnosticLog.text()
        note("renewed past the limit: $stoodStill frames shown between fall-back and renewal, $back in $MEASURE_MS ms after; longest sound gap $gapMs ms")
        assertTrue("renewed past the limit: $log", "past the limit, held up until now" in log)
        assertTrue("the picture is back after the renewal: $back frames, log: $log", back > 0)
        assertFalse("no outage, no alarm: $log", "-> INTERRUPTED" in log || "-> ALARM" in log || "player error" in log)
        assertTrue("the sound was back within the detection time: $gapMs ms", gapMs < DETECTION_MS)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
    }

    /** The frames shown on the screen within [ms]; the service counts them once a second. */
    private fun framesShownIn(ms: Long): Long {
        val from = MonitorService.shownVideoFrames
        SystemClock.sleep(ms)
        return MonitorService.shownVideoFrames - from
    }

    /**
     * The longest time in which the level meter got no new buffer of sound, over all the time it
     * [watch]ed, also across two calls. The player feeds the sink every few milliseconds while it
     * plays; a renewal, a wait of the player, or a playback thread held up shows as a gap.
     */
    private class SoundWatch {
        private val meter = checkNotNull(MonitorMode.levelMeter)
        private var buffers = meter.totalBuffers
        private var lastGrowthAt = SystemClock.elapsedRealtime()

        var longestMs = 0L
            private set

        /** Watches for [ms]; returns the longest gap so far. */
        fun watch(ms: Long): Long {
            val end = SystemClock.elapsedRealtime() + ms
            while (true) {
                val now = SystemClock.elapsedRealtime()
                val current = meter.totalBuffers
                if (current != buffers) {
                    buffers = current
                    lastGrowthAt = now
                }
                longestMs = maxOf(longestMs, now - lastGrowthAt)
                if (now >= end) return longestMs
                SystemClock.sleep(SOUND_POLL_MS)
            }
        }
    }

    private fun assertSoundFlowed(gapMs: Long) {
        assertTrue("the sound flowed without a gap; the longest was $gapMs ms", gapMs < SOUND_GAP_MS)
    }

    /** For the logcat of the run: what the numbers were, also when the test passes. */
    private fun note(text: String) {
        Log.i(LOG_TAG, text)
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        DiagnosticLog.verbose = true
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
                "watchdog \"${MonitorMode.watchdogText}\", log: ${DiagnosticLog.text().takeLast(LOG_TAIL)}",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val LOG_TAG = "VideoAfterHoursE2eTest"

        /** A short detection time: a renewal whose sound took longer would be an outage. */
        val QUICK = AppSettings(detectionTimeSeconds = 3, maxReconnectDelaySeconds = 5)
        const val DETECTION_MS = 3_000L

        const val RENEWED = "connection renewed:"
        const val RENEWING = "renewing the connection"
        const val STOOD_STILL = "video stood still"

        /** The relay lets the video's times fall back this long after a connection's first media. */
        const val FALL_BACK_MS = 15_000L

        /** Renewed before that: in any case 9 s after the connect, which is before its first media. */
        const val RENEW_MS = 9_000L
        const val LIMIT_MS = 30_000L

        /** Past the fall-back: renewed 25 s after the connect, as if held up until then. */
        const val LATE_LIMIT_MS = 25_000L
        const val LATER_MS = 60_000L

        const val MEASURE_MS = 5_000L

        /** Longer than the first restart of the decoder (6 s), so that one would show. */
        const val STOPPED_WATCH_MS = 10_000L

        /** "Stopped": fewer than a quarter of the frames per time than before. */
        const val STOPPED_SHARE = 4

        /**
         * At least two renewals 9 s apart, from the first frame on, in windows longer than a
         * renewal and the wait of its new decoder for a key frame (every 2 s at the test camera).
         */
        const val WINDOWS = 5
        const val WINDOW_MS = 5_000L

        /** Far above the time between two buffers of sound (about six a second). */
        const val SOUND_GAP_MS = 1_500L
        const val SOUND_POLL_MS = 20L
        const val UI_MS = 10_000L
        const val POLL_MS = 100L
        const val LOG_TAIL = 3_000
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
