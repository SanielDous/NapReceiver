package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #150, F5b: Media3 1.11.1 lets the times of the video fall back to the start of a
 * connection 13 h 15 min 22 s into it, against the test camera of `e2e/start-camera.sh` behind a
 * [TcpRelay] that brings that moment within seconds ([TcpRelay.videoTimesFallBackAfterMs]).
 *
 * First without the renewal, to show what the relay provokes: on the screen the player waits for
 * the video, the sound stops and the watchdog sees an outage. Then the renewal as the app runs it,
 * with its hours shortened to seconds: renewed before the limit, the picture never stops, the sound
 * is never gone for longer than a change of mode, and nothing counts as an outage. And never while
 * an alarm sounds: the renewal waits until it is acknowledged. And nobody hears or sees of a
 * renewal that succeeds: TalkBack says nothing, and a muted monitor stays "connected, muted".
 */
@RunWith(AndroidJUnit4::class)
class VideoAfterHoursE2eTest {

    @get:Rule
    val compose = createEmptyComposeRule()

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
     * The positive control: without the renewal the video's times fall back, Media3 drops the late
     * frames, the video renderer is no longer ready and the player waits for it, on the screen as
     * the app shows it. So the sound stops, the watchdog sees an outage after the detection time,
     * and only the app's reconnect brings sound and picture back. Not only the picture is at stake.
     */
    @Test
    fun withoutTheRenewalThePlayerWaitsForTheVideoAndTheSoundStops() {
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
        val gapMs = sound.watch(STOPPED_WATCH_MS)
        val log = DiagnosticLog.text()
        note("without the renewal: longest sound gap $gapMs ms after the fall-back")
        val stopped = "the sound stopped, the player waited for the video: longest gap $gapMs ms. If the sound " +
            "plays on after a change of Media3, RtpReaderUtils.toSampleTimeUs or the video renderer may " +
            "handle the fall-back now: check, and what F5b says about it. Log: $log"
        assertTrue(stopped, gapMs >= SOUND_GAP_MS)
        assertTrue(stopped, playerWaits(log) > playerWaits(logAtFallBack))
        assertTrue("so the watchdog saw an outage: $log", "-> INTERRUPTED" !in logAtFallBack && "-> INTERRUPTED" in log)
        assertFalse("nothing was renewed: $log", RENEWED in log || RENEWING in log)
    }

    /**
     * The renewal before the limit, as the app runs it with hours shortened to seconds: renewed
     * twice, each connection before its video's times fall back, so the picture never stops. Each
     * renewal is a change like one of mode: the sound is back within the detection time, nothing
     * counts as an outage, and the state is "connected" again.
     *
     * That the sound was back in time is read from the app's own lines ("first sound after" in the
     * service's clock) and from the watchdog, which saw no outage; the gap the test measures itself
     * is only noted, as a slow runner can hold up the test's own thread.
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
        val firstSound = renewals.map { it.groupValues[1].toLong() }
        assertTrue("the sound was back within the detection time: $firstSound ms", firstSound.all { it < DETECTION_MS })
        assertFalse(MonitorMode.alarm)
    }

    /**
     * O11, F5b: a renewal that succeeds is no change of the state. The headline of the home screen
     * is a polite live region; through every renewal it keeps its words, so TalkBack says nothing
     * at night, and a muted monitor stays "connected, muted" (amber), never "receiving sound".
     */
    @Test
    fun aRenewalIsNotSpokenAndKeepsTheMutedState() {
        MonitorService.sessionRenewalForTests = SessionRenewal.Timing(quietFromMs = QUIET_RENEW_MS, dueFromMs = QUIET_RENEW_MS, limitMs = LIMIT_MS)
        startConnected()
        context.startService(MonitorService.muteIntent(context))
        val muted = context.getString(R.string.watchdog_connected_muted)
        waitUntil("muted", UI_MS) { MonitorMode.stateWords.headline == muted }
        val heard = mutableSetOf<String>()
        val states = mutableSetOf<WatchdogState>()
        val end = SystemClock.elapsedRealtime() + SILENT_RENEWALS_MS
        while (SystemClock.elapsedRealtime() < end) {
            states += MonitorMode.state
            heard += MonitorMode.stateWords.spoken
            val node = compose.onNodeWithTag("home_state").fetchSemanticsNode().config
            assertEquals("a live region", LiveRegionMode.Polite, node.getOrNull(SemanticsProperties.LiveRegion))
            heard += node.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            SystemClock.sleep(POLL_MS)
        }
        val log = DiagnosticLog.text()
        val renewals = Regex("connection renewed: first sound after \\d+ ms, connected").findAll(log).count()
        note("muted through $renewals renewals: words $heard, states $states")
        assertTrue("renewed at least twice: $log", renewals >= 2)
        assertFalse("no outage: $log", "-> INTERRUPTED" in log)
        assertEquals("the headline kept its words through every renewal: $log", setOf(muted), heard)
        assertEquals("the state stayed connected for the user: $log", setOf(WatchdogState.CONNECTED), states)
    }

    /**
     * Never during an alarm: after an outage the alarm sounds on while the connection is back
     * (with "silence the alarm on reconnect" off). The renewal is due, but waits until the alarm is
     * acknowledged, and comes then.
     */
    @Test
    fun theRenewalWaitsUntilTheAlarmIsAcknowledged() {
        SettingsStore(context).save(QUICK.copy(gracePeriodSeconds = 10, silenceAlarmOnReconnect = false))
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
        waitUntil("connected", UI_MS) { MonitorMode.state == WatchdogState.CONNECTED }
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

        /** Renewed every 5 s, while the test watches the headline for three of them and more. */
        const val QUIET_RENEW_MS = 5_000L
        const val SILENT_RENEWALS_MS = 17_000L

        /** Longer than the detection time and a reconnect, so that the outage shows. */
        const val STOPPED_WATCH_MS = 10_000L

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
        const val SOUND_POLL_MS = 20L
        const val UI_MS = 10_000L
        const val POLL_MS = 100L
        const val LOG_TAIL = 3_000
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
