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
 * First without the renewal, to show what the relay provokes: every frame of the video comes late.
 * The sound plays on, as the video never holds it once a session played, and Media3 still shows a
 * late frame now and then. Then the renewal as the app runs it,
 * with its hours shortened to seconds: renewed before the limit, the picture never stops, the sound
 * is never gone for longer than a change of mode, and nothing counts as an outage. And never while
 * an alarm sounds: the renewal waits until it is acknowledged. That nobody hears or sees of a
 * renewal that succeeds is [RenewalUnnoticedE2eTest]'s.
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
     * The positive control: without the renewal the video's times fall back, and every frame comes
     * seconds (on a phone hours) late. Media3's video renderer keeps reading as not ready, but once a
     * session played the video never holds the sound (run 49876480524; before, the player waited
     * for the video and the sound stopped for about 7 s, until the reconnect). As the player plays
     * on, Media3 shows a late frame whenever more than 100 ms passed since the last one, so the
     * camera's current pictures still reach the screen: run 49898122119 gave no old picture within
     * 40 s. The test measures how often, window after window; the picture moves in each, it is not
     * told as old, and nothing reconnects. The renewal is still needed for the picture (F5b); what
     * a wait of the player does after the fall-back is [withoutTheRenewalAWaitAfterTheFallBackEnds]'s.
     */
    @Test
    fun withoutTheRenewalLateFramesStillReachTheScreenAndTheSoundPlaysOn() {
        MonitorService.sessionRenewalOffForTests = true
        relay().videoTimesFallBackAfterMs = FALL_BACK_MS
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val sound = SoundWatch()
        val deadline = SystemClock.elapsedRealtime() + FALL_BACK_MS + UI_MS
        while (relay().videoTimesFellBack.get() == 0) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("the times never fell back: ${DiagnosticLog.text()}")
            sound.watch(POLL_MS)
        }
        assertSoundFlowed(sound.longestMs)
        val logAtFallBack = DiagnosticLog.text()
        val shown = mutableListOf<Long>()
        repeat(LATE_WINDOWS) {
            val from = MonitorService.shownVideoFrames
            sound.watch(WINDOW_MS)
            shown += MonitorService.shownVideoFrames - from
        }
        val log = DiagnosticLog.text()
        val after = log.substring(logAtFallBack.length)
        note("without the renewal, after the fall-back: frames shown per $WINDOW_MS ms $shown; longest sound gap ${sound.longestMs} ms")
        assertTrue(
            "Media3 read the video as not ready, its frames all late. If not after a change of Media3, " +
                "RtpReaderUtils.toSampleTimeUs may handle the fall-back now: check, and what F5b says about it. Log: $log",
            VIDEO_NOT_READY in after,
        )
        assertTrue("late frames still reached the screen in every window: $shown, log: $log", shown.all { it > 0 })
        assertFalse("so the picture was not told as old: $log", PICTURE_OLD in after || MonitorMode.pictureOld)
        assertSoundFlowed(sound.longestMs)
        assertEquals("the player never waited for the video: $log", playerWaits(logAtFallBack), playerWaits(log))
        assertFalse("no outage: $log", "-> INTERRUPTED" in log || "player error" in log)
        assertFalse("nothing reconnected: $log", RENEWED in log || RENEWING in log)
    }

    /**
     * F5b and issue #290: after the fall-back, without the renewal, the stream stalls once for
     * [STALL_MS], so that the player waits. Media3 gives the buffered time of the stream as the
     * minimum over its tracks, and the video's stands still after the fall-back, behind the
     * position. With 500 ms of buffered media needed after a wait (before #290) that wait could
     * never end: the sound stopped until the watchdog reconnected. Now the player goes on as soon
     * as the sound is there, and the wait is a short one (N8). On the screen, so the second line
     * of defence of F11a, which looks at waits only while the background picture is on, is not
     * part of it.
     */
    @Test
    fun withoutTheRenewalAWaitAfterTheFallBackEnds() {
        MonitorService.sessionRenewalOffForTests = true
        relay().videoTimesFallBackAfterMs = FALL_BACK_MS
        startConnected()
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        waitUntil("the times fell back", FALL_BACK_MS + UI_MS) { relay().videoTimesFellBack.get() > 0 }
        // The position moves on past the video's buffered time, which stands still.
        SystemClock.sleep(AFTER_FALL_BACK_MS)
        val span = WaitSpan.begin()
        relay().holdingMedia = true
        SystemClock.sleep(STALL_MS)
        relay().holdingMedia = false
        // Longer than the detection time and a tick of the watchdog: a wait that does not end is an outage by then.
        SystemClock.sleep(DETECTION_MS + AFTER_STALL_MARGIN_MS)
        val log = DiagnosticLog.text()
        val waits = span.waitsMs(log)
        note("without the renewal, a stall of $STALL_MS ms after the fall-back: waits of the player $waits ms")
        assertTrue("the stall made the player wait, else this test shows nothing: $log", waits.isNotEmpty())
        assertTrue(
            "every wait ended within $WAIT_ENDS_MS ms after the stall; an open one is ${Long.MAX_VALUE}: $waits ms, log: $log",
            waits.all { it < STALL_MS + WAIT_ENDS_MS },
        )
        assertFalse("no outage: $log", "-> INTERRUPTED" in log || "player error" in log)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
    }

    /**
     * The renewal before the limit, as the app runs it with hours shortened to seconds: renewed
     * twice, each connection before its video's times fall back, so the picture never stops. Each
     * renewal is a change like one of mode: the sound is back within the detection time, nothing
     * counts as an outage, and the state is "connected" again.
     *
     * That the sound was back in time is read from the app's own lines ("first sound after" in the
     * service's clock) and from the watchdog, which saw no outage. With a detection time of 3 s the
     * watchdog would not catch a stall of the sound shorter than that after the first buffer, so the
     * gap the test measures itself counts as well, with a bound well above a renewal (1.5 to 1.7 s
     * in the runs of 16.12.2026) and below the detection time.
     */
    @Test
    fun aRenewalBeforeTheLimitKeepsThePictureMoving() {
        // Issue #179: the renewal completes once the new session plays; its time is checked below.
        SettingsStore(context).save(QUICK.copy(detectionTimeSeconds = SessionTimes.DETECTION_S))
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
        waitUntil("connected again after the last renewal", UI_MS) { connectedAfterRenewal() }
        val log = DiagnosticLog.text()
        val renewals = Regex("connection renewed: first sound after (\\d+) ms, connected after (\\d+) ms").findAll(log).toList()
        note("renewed before the limit: frames shown per $WINDOW_MS ms $shown; longest sound gap $gapMs ms; ${renewals.map { it.value }}")
        assertTrue("renewed at least twice: $log", renewals.size >= 2)
        assertTrue("at its latest time: $log", "renewing the connection after 0 h 0 min, at its latest time, quiet or not" in log)
        assertEquals("no connection got as far as the fall-back of its video: $log", 0, relay().videoTimesFellBack.get())
        assertTrue("the picture moved in every window: $shown, log: $log", shown.all { it > 0 })
        assertFalse("no outage, no alarm: $log", "-> INTERRUPTED" in log || "-> ALARM" in log || "player error" in log)
        assertFalse("never stood still: $log", STOOD_STILL in log)
        assertFalse("never told as old across the renewals: $log", PICTURE_OLD in log)
        val firstSound = renewals.map { it.groupValues[1].toLong() }
        assertTrue("the sound was back within 3 s: $firstSound ms", firstSound.all { it < DETECTION_MS })
        val plays = SessionTimes.playsAfter(log, "renewal")
        assertTrue("early warning: a renewal took longer than ${SessionTimes.PLAYS_WITHIN_MS} ms to play, close to the detection time, after which it is an outage: $plays ms", plays.isNotEmpty() && plays.all { it < SessionTimes.PLAYS_WITHIN_MS })
        assertTrue("no stall of the sound after it was back: longest gap $gapMs ms", gapMs < RENEWAL_GAP_MS)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * Never during an alarm: after an outage the alarm sounds on while the connection is back
     * (with "silence the alarm on reconnect" off). The renewal is due, but waits until the alarm is
     * acknowledged, and comes then.
     */
    @Test
    fun theRenewalWaitsUntilTheAlarmIsAcknowledged() {
        // Issue #179: the default detection time; the renewal completes once its session plays.
        SettingsStore(context).save(
            QUICK.copy(detectionTimeSeconds = SessionTimes.DETECTION_S, gracePeriodSeconds = 10, silenceAlarmOnReconnect = false),
        )
        MonitorService.sessionRenewalForTests = SessionRenewal.Timing(quietFromMs = DUE_IN_ALARM_MS, dueFromMs = DUE_IN_ALARM_MS, limitMs = LIMIT_IN_ALARM_MS)
        startConnected()
        relay().cut()
        waitUntil("the alarm sounds", ALARM_MS) { MonitorMode.alarmSounding }
        relay().pass()
        waitUntil("connected again, the alarm sounds on", ALARM_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && MonitorMode.alarmSounding
        }
        // Long past the time the renewal is due.
        SystemClock.sleep(DUE_IN_ALARM_MS + UI_MS)
        val during = DiagnosticLog.text()
        assertTrue("the alarm still sounds", MonitorMode.alarmSounding)
        assertFalse("no renewal while the alarm sounds: $during", RENEWING in during)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", UI_MS) { !MonitorMode.alarmSounding }
        waitUntil("renewed after the alarm", UI_MS) { RENEWED in DiagnosticLog.text() }
        val log = DiagnosticLog.text()
        assertTrue("at its latest time: $log", "at its latest time, quiet or not" in log)
        assertTrue("with sound: $log", "connection renewed: first sound after" in log)
        // The return from the test's outage may flap; from the renewal on there is none.
        assertTrue("an outage of the test: $log", "-> INTERRUPTED" in log.substringBefore(RENEWING))
        assertFalse("no outage from the renewal on: $log", "-> INTERRUPTED" in log.substringAfter(RENEWING))
        waitUntil("connected after the renewal", UI_MS) { connectedAfterRenewal() }
        val plays = SessionTimes.playsAfter(DiagnosticLog.text(), "renewal")
        assertTrue("early warning: the renewal took longer than ${SessionTimes.PLAYS_WITHIN_MS} ms to play, close to the detection time: $plays ms", plays.isNotEmpty() && plays.all { it < SessionTimes.PLAYS_WITHIN_MS })
    }

    /**
     * The watchdog's own transition to CONNECTED after the last renewal began. The state the app
     * shows stays CONNECTED through a renewal, so it says nothing here.
     */
    private fun connectedAfterRenewal(): Boolean {
        val log = DiagnosticLog.text()
        return log.lastIndexOf("-> CONNECTED") > log.lastIndexOf(RENEWING)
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

        /** After the fall-back: the position runs ahead of the video's buffered time this long, then the stream stalls. */
        const val AFTER_FALL_BACK_MS = 3_000L
        const val STALL_MS = 1_500L

        /** The wait ends this soon after the stall (N8: an interruption under 1 s is acceptable). */
        const val WAIT_ENDS_MS = 1_000L
        const val AFTER_STALL_MARGIN_MS = 3_000L

        /** Renewed before that: in any case 9 s after the connect, which is before its first media. */
        const val RENEW_MS = 9_000L
        const val LIMIT_MS = 30_000L

        /** GatedVideoRenderer's line, at most every 5 s, when Media3 would have held the player for the video. */
        const val VIDEO_NOT_READY = "video not ready ("

        /** F5a: the line of an old picture. */
        const val PICTURE_OLD = "no new picture on the screen for"

        /** Windows after the fall-back: longer than GatedVideoRenderer.PICTURE_OLD_AFTER_MS (15 s) together. */
        const val LATE_WINDOWS = 5

        /** Due soon after the reconnect, while the alarm of the outage still sounds. */
        const val DUE_IN_ALARM_MS = 4_000L
        const val LIMIT_IN_ALARM_MS = 120_000L

        /** Detection time, grace period of 10 s and a slow runner. */
        const val ALARM_MS = 30_000L

        /**
         * At least two renewals 9 s apart, from the first frame on, in windows longer than a
         * renewal and the wait of its new decoder for a key frame (every 2 s at the test camera).
         */
        const val WINDOWS = 5
        const val WINDOW_MS = 5_000L

        /** Far above the time between two buffers of sound (about six a second). */
        const val SOUND_GAP_MS = 1_500L

        /** The longest gap of the sound a renewal may bring, see aRenewalBeforeTheLimitKeepsThePictureMoving. */
        const val RENEWAL_GAP_MS = 2_500L
        const val SOUND_POLL_MS = 20L
        const val UI_MS = 10_000L
        const val POLL_MS = 100L
        const val LOG_TAIL = 3_000
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
