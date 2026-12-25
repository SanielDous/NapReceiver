package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.video.WaitBudget
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #180, F5a and F11a ("Der Ton geht vor"): an error of the video decoder on the screen,
 * against the test camera of `e2e/start-camera.sh`, with the app in front. The tests make
 * MediaCodec itself fail (a call with an input buffer it never gave out) or the set-up of a decoder
 * fail or take long, through the debug hooks of [MonitorService].
 *
 * Whichever decoder fails, the error never reaches the player: no player error, no outage, no new
 * connection, no alarm, no wait of the player of 1 s or more (a shorter one, as the emulator's
 * decoders cause now and then, N8 accepts at these moments), and the sound flows on with every gap
 * shorter than [SOUND_GAP_MS] (N8 of the specification). While the app is in front a new decoder is tried
 * after 3 s, then after 6, 12, 24 and every 30 s, until one gives a picture. The picture of the
 * notification (the decoder in the background) is tested in [NotificationPictureE2eTest].
 */
@RunWith(AndroidJUnit4::class)
class DecoderErrorE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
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
        MonitorService.backgroundDelayForTestsMs = BACKGROUND_DELAY_MS
        // The app must be on screen, otherwise Android does not let it start the service; it
        // stays in front, so that the screen shows the picture.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            scenario?.close()
            Cleanup.clearStores(context)
            MonitorService.failVideoDecoderForTests = false
            keepFailing(false)
            MonitorService.newVideoDecoderFailsForTests = false
            MonitorService.videoDecoderSetupDelayForTestsMs = null
            MonitorService.videoDecoderReleaseDelayForTestsMs = null
            MonitorService.backgroundDelayForTestsMs = null
            DiagnosticLog.verbose = false
            MonitorMode.notice = ""
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The decoder that shows the picture fails once. The sound plays on without a gap, nothing
     * reconnects, a new decoder is tried after 3 s, and the picture moves again; the notice of an
     * old picture never comes, as the picture is back long before 15 s.
     */
    @Test
    fun anErrorOfTheDecoderOnTheScreenNeverReachesThePlayerAndThePictureComesBack() {
        startPlaying()
        val waitsBefore = WaitSpan.begin()

        val watch = Watch()
        MonitorService.failVideoDecoderForTests = true
        watch.until("the picture moves again", BACK_MS) { MOVES_AGAIN in after(OFF) }
        watch.during(SETTLE_MS)
        val log = DiagnosticLog.text()
        val offAt = checkNotNull(watch.offs.firstOrNull()) { "the decoder went off: $log" }
        val triedAt = checkNotNull(watch.tries.firstOrNull()) { "a new decoder was tried: $log" }
        Log.i(TAG, "error once: off at ${watch.offs}, tried at ${watch.tries} ms, longest sound gap ${watch.longestGapMs} ms, states ${watch.states}")
        assertTrue("the cause is logged: $log", Regex("${Regex.escape(OFF)}: \\w+Exception").containsMatchIn(log))
        assertEquals("one error, one try: $log", listOf(1, 1), listOf(watch.offs.size, watch.tries.size))
        assertTrue("tried 3 s after the error: ${triedAt - offAt} ms", triedAt - offAt in FIRST_TRY_MIN_MS..FIRST_TRY_MAX_MS)
        assertFalse("never told as old: $log", watch.oldSeen)
        assertNothingReachedThePlayer(watch, log, waitsBefore)
        assertFalse("nothing fails any more", MonitorMode.videoDecoderFailing)
    }

    /**
     * Every decoder fails, for more than a minute, as when another app keeps the hardware decoder.
     * The sound never stops; a new decoder is tried after 3, 9, 21 and 45 s (rests of 3, 6, 12 and
     * 24 s); the home screen says after 15 s that the picture is stuck, and stays so. Once the
     * decoders work again, the next try (75 s, after a rest of 30 s) brings the picture back and the
     * notice goes. The compact log gets two lines per failed try (the try and its end), none of
     * Media3's, and once the rests are 30 s long only one line to say that such lines now come
     * seldom: the try at 75 s is not logged by itself, only the picture that it brings.
     */
    @Test
    fun aDecoderThatFailsAtEveryTryIsTriedWithLongerRestsAndTheSoundNeverStops() {
        startPlaying()
        val waitsBefore = WaitSpan.begin()

        val watch = Watch()
        keepFailing(true)
        try {
            watch.until("the decoder goes off", UI_MS) { watch.offs.isNotEmpty() }
            watch.until("the home screen says the picture is stuck", OLD_MS) { MonitorMode.pictureOld && MonitorMode.videoDecoderFailing }
            watch.during(watch.offs.first() + FAILING_MS - watch.elapsed())
            assertTrue("the notice stayed: ${DiagnosticLog.text()}", MonitorMode.pictureOld && MonitorMode.videoDecoderFailing)
            // F8, issue #323: a decoder that fails at run time is no picture track without a decoder.
            assertFalse("the picture track still counts as playable", MonitorMode.noPictureTrack)
        } finally {
            keepFailing(false)
        }
        val triesWhileFailing = watch.tries.size
        watch.until("the picture moves again", LAST_TRY_MS) { watch.moves.isNotEmpty() }
        watch.until("the notice goes", UI_MS) { !MonitorMode.pictureOld && !MonitorMode.videoDecoderFailing }
        val log = DiagnosticLog.text()
        val first = watch.offs.first()
        val tries = watch.tries.map { it - first } + watch.moves.map { it - first }
        Log.i(TAG, "error at every try: tries at $tries ms after the first error (the last one: picture back), longest sound gap ${watch.longestGapMs} ms, states ${watch.states}")
        assertEquals("tried 4 times in the minute: $tries, log: $log", EXPECTED_TRIES_MS.size, triesWhileFailing)
        assertEquals("and once more, which brings the picture: $tries, log: $log", EXPECTED_TRIES_MS.size + 1, tries.size)
        (EXPECTED_TRIES_MS + LAST_TRY_AFTER_MS).zip(tries).forEach { (expected, actual) ->
            assertTrue("a try at $actual ms, expected at $expected ms: $tries", actual in expected - EARLY_MS..expected + LATE_MS)
        }
        // The compact log, as a release build keeps it.
        val events = DiagnosticLog.eventsText().substringAfter(OFF_LINE)
        val decoderLines = events.lines().filter { "video decoder off" in it || "video decoder tried again" in it }
        Log.i(TAG, "lines of the decoder in the compact log: ${decoderLines.size}")
        assertEquals("after the first off line: 4 tries and 4 more off lines, nothing else: $events", 8, decoderLines.size)
        assertTrue("the fifth off line says that such lines now come seldom: $events", "from now on such lines only" in events)
        assertFalse("none of Media3's lines about the decoder: $events", "MediaCodecRenderer" in events || "MediaCodecVideoRenderer" in events)
        assertNothingReachedThePlayer(watch, log, waitsBefore)
    }

    /**
     * The first decoder of the session fails at its set-up, as on a phone with no decoder free,
     * and takes its time to refuse, as a busy hardware decoder can. Media3 lets the player play
     * only once the video has its first frame; the renderer counts as ready without a decoder, so
     * the sound starts all the same, in the usual time. The picture comes with the first try after
     * the decoders work again.
     *
     * Issue #215: what "the usual time" means. Every start of a stream with video waits for its
     * first key frame, whatever the decoder does: Media3's sample queue drops the video until one
     * comes, and the player counts as buffered only as far as every track is. The test camera
     * sends one every [KEY_FRAME_INTERVAL_MS], so two starts differ by up to that much by chance.
     * The test therefore checks what the decoder could hold, against a start with a working
     * decoder right before: the playback thread (the first sound, which it decodes before the
     * player plays, comes well before the set-up gives up, [SLOW_REFUSAL_MS] after it began) and the player (the
     * video renderer is ready no later than the audio renderer). A set-up on the playback thread
     * would hold the first sound until it gave up; a renderer that waits for a picture would be
     * ready only with it.
     */
    @Test
    fun aFirstDecoderThatFailsAtItsSetUpStillLetsTheSessionPlay() {
        // The usual start, on this emulator now: one with a decoder that works.
        val usualMs = timeToPlay()
        val usual = sessionStart()
        Cleanup.stopMonitoring(context)
        // The second start begins as the first: no service left, a new activity (whose controller
        // would keep the service alive).
        checkNotNull(scenario).close()
        Cleanup.waitUntilServiceIsGone(context)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        DiagnosticLog.clear()
        MonitorService.videoDecoderSetupDelayForTestsMs = SLOW_REFUSAL_MS
        MonitorService.newVideoDecoderFailsForTests = true
        val playingAfterMs = timeToPlay()
        val failing = sessionStart()
        waitUntil("state is CONNECTED", UI_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        // Again, after the start, which sets the log as the settings say.
        DiagnosticLog.verbose = true
        val waitsBefore = WaitSpan.begin()
        val watch = Watch()
        watch.until("the decoder goes off", SLOW_REFUSAL_MS + UI_MS) { OFF in DiagnosticLog.text() }
        // The decoders work again (tearDown resets them as well, should the test fail before).
        MonitorService.newVideoDecoderFailsForTests = false
        MonitorService.videoDecoderSetupDelayForTestsMs = null
        watch.until("the picture comes", RETRY_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        watch.during(SETTLE_MS)
        val log = DiagnosticLog.text()
        val times = "with a failing decoder: ${failing.line}; with a working decoder: ${usual.line}"
        Log.i(
            TAG,
            "first decoder fails at its set-up: playing after $playingAfterMs ms, with a working decoder $usualMs ms; " +
                "longest sound gap ${watch.longestGapMs} ms; $times",
        )
        assertTrue("the cause is logged: $log", "$OFF: ExoPlaybackException ERROR_CODE_DECODER_INIT_FAILED" in log)
        // A playback thread held by the set-up decodes no sound before the set-up gave up. Measured
        // against the clock time the set-up gave up, not against the start of the attempt: the
        // set-up begins only once the tracks are known, and the first sound may come late on a slow
        // runner for reasons of its own.
        val offAt = checkNotNull(logTime(log.lines().first { OFF in it })) { "the time of the decoder going off" }
        val soundAt = failing.firstSoundAt
        val soundBeforeOffMs = soundAt?.let { msBetween(it, offAt) }
        assertTrue(
            "the set-up did not hold the playback thread: the first sound came at $soundAt, " +
                "at least $SOUND_BEFORE_REFUSAL_MS ms before the set-up gave up at $offAt; $times",
            soundBeforeOffMs != null && soundBeforeOffMs >= SOUND_BEFORE_REFUSAL_MS,
        )
        val audioReady = failing.audioReadyMs
        val videoReady = failing.videoReadyMs
        assertTrue(
            "the video did not hold the player: its renderer was ready no later than the audio's; $times",
            audioReady != null && videoReady != null && videoReady <= audioReady + VIDEO_READY_SLACK_MS,
        )
        assertTrue(
            "the sound began in the usual time, give or take a key frame: $playingAfterMs ms, usual $usualMs ms; $times",
            playingAfterMs <= usualMs + KEY_FRAME_INTERVAL_MS + USUAL_SLACK_MS,
        )
        assertTrue("the picture came with a try: $log", TRIED in log)
        assertNothingReachedThePlayer(watch, log, waitsBefore)
    }

    /**
     * Issue #215: how a session started, from the service's line (issue #179), in ms since the
     * attempt began; null where it says "not yet". [firstSoundAt]: the clock time of the log at the
     * first sound, from the time of the line, which the service writes as the player plays.
     */
    private class SessionStart(
        val line: String,
        val audioReadyMs: Long?,
        val videoReadyMs: Long?,
        val firstSoundAt: LocalTime?,
    )

    /** Waits for the line of the session that plays now and reads it. */
    private fun sessionStart(): SessionStart {
        waitUntil("the log says how the session started", UI_MS) { SESSION_START.containsMatchIn(DiagnosticLog.text()) }
        val line = DiagnosticLog.text().lines().last { SESSION_START.containsMatchIn(it) }
        val match = checkNotNull(SESSION_START.find(line))
        fun ms(group: Int) = match.groupValues[group].toLongOrNull()
        val firstSoundMs = ms(1)
        val playsAfterMs = checkNotNull(ms(2))
        val firstSoundAt = firstSoundMs?.let { logTime(line)?.minusNanos((playsAfterMs - it) * NANOS_PER_MS) }
        return SessionStart(match.value, audioReadyMs = ms(3), videoReadyMs = ms(4), firstSoundAt)
    }

    /** The clock time at the start of a line of DiagnosticLog, if it has one. */
    private fun logTime(line: String): LocalTime? = runCatching { LocalTime.parse(line.take(LOG_TIME_LENGTH)) }.getOrNull()

    /** Milliseconds from [from] to [to], negative if [to] comes first; across midnight as well. */
    private fun msBetween(from: LocalTime, to: LocalTime): Long {
        val day = NANOS_PER_DAY
        val nanos = Math.floorMod(to.toNanoOfDay() - from.toNanoOfDay(), day)
        return (if (nanos > day / 2) nanos - day else nanos) / NANOS_PER_MS
    }

    /**
     * Back from the background, the decoder set up for the screen fails at once. The sound plays
     * on, the next try brings the picture. Then every decoder fails for a while and the app goes
     * away and back again: a decoder that rests is tried at once at the return, not after its rest.
     */
    @Test
    fun anErrorOfTheDecoderAtTheReturnToTheAppNeverReachesThePlayer() {
        startPlaying()
        val waitsBefore = WaitSpan.begin()
        val watch = Watch()
        toTheBackgroundAndBack {
            watch.until("the video decoder stops in the background", BACKGROUND_MS) { "video decoder switched off" in DiagnosticLog.text() }
        }
        // Taken by the decoder set up at the return, at its first render with a decoder. Armed only
        // now: "switched off" is written on the main thread before the playback thread releases the
        // decoder of before, which renders on for a moment and took the hook itself once (big run,
        // trial 8; plausible, not proven). By now the old decoder is released, unless the playback
        // thread was held for more than about 30 ms before it handled the release. The decoder at
        // the return is set up off the playback thread, which takes longer than this step; should
        // it be quicker, it takes the hook at its next render.
        MonitorService.failVideoDecoderForTests = true
        // The hook's flag in the message (S5 of the review of #287): still set means no decoder
        // took the hook; cleared means one took it and the error did not reach the log (a flush
        // that removed the bogus input). The detailed log names the decoder ("test hook: ...").
        watch.until({ "the decoder at the return fails (hook still armed: ${MonitorService.failVideoDecoderForTests})" }, UI_MS) {
            watch.offs.isNotEmpty()
        }
        watch.until("the picture moves again", BACK_MS) { MOVES_AGAIN in after(OFF) }
        assertTrue("the hook was used: ${DiagnosticLog.text()}", !MonitorService.failVideoDecoderForTests)

        // Failing for a while, and the app goes and comes back within the rest of 6 s.
        keepFailing(true)
        try {
            watch.until("the first try fails as well", RETRY_MS) { watch.tries.size >= 2 && watch.offs.size >= 3 }
        } finally {
            keepFailing(false)
        }
        val triesBefore = watch.tries.size
        val restsSinceMs = watch.offs.last()
        toTheBackgroundAndBack { }
        val backAt = watch.elapsed()
        watch.until("a new decoder is tried at the return", UI_MS) { watch.tries.size > triesBefore }
        val triedAfterMs = watch.tries[triesBefore] - backAt
        watch.until("the picture moves again", BACK_MS) { MOVES_AGAIN in DiagnosticLog.text().substringAfterLast(TRIED) }
        watch.during(SETTLE_MS)
        val log = DiagnosticLog.text()
        Log.i(
            TAG,
            "error at the return: tries at ${watch.tries} ms, the one at the second return $triedAfterMs ms after it " +
                "(rest began ${backAt - restsSinceMs} ms before), longest sound gap ${watch.longestGapMs} ms",
        )
        assertTrue("tried at once at the return: $triedAfterMs ms", triedAfterMs < AT_ONCE_MS)
        assertNothingReachedThePlayer(watch, log, waitsBefore)
    }

    /**
     * A new decoder that takes 2 s to set up, as a busy hardware decoder can, is set up off the
     * playback thread, which feeds the sound: the sound flows on meanwhile, and the picture comes
     * once the decoder is there.
     */
    @Test
    fun aSlowSetUpOfTheDecoderNeverHoldsTheSound() {
        startPlaying()
        val waitsBefore = WaitSpan.begin()
        MonitorService.videoDecoderSetupDelayForTestsMs = SLOW_SETUP_MS
        val watch = Watch()
        MonitorService.failVideoDecoderForTests = true
        watch.until("the picture moves again", BACK_MS + SLOW_SETUP_MS) { MOVES_AGAIN in after(OFF) }
        watch.during(SETTLE_MS)
        val log = DiagnosticLog.text()
        Log.i(TAG, "slow set-up: longest sound gap ${watch.longestGapMs} ms; ${log.lines().filter { OFF_THREAD in it }}")
        val tookMs = Regex("$OFF_THREAD in (\\d+) ms").find(log)?.groupValues?.get(1)?.toLong()
        // The hook makes the whole set-up take its time, timed on the worker; the renderer times it
        // from a moment later, a millisecond or so.
        assertTrue("the set-up took its time off the playback thread: $log", tookMs != null && tookMs >= SLOW_SETUP_MS - TIMER_SLACK_MS)
        assertNothingReachedThePlayer(watch, log, waitsBefore)
    }

    /**
     * Every decoder fails, or works again. The hook breaks a new decoder at its first render with
     * an input buffer MediaCodec never gave out, and that error reaches the renderer only with a
     * later call to the codec: on the API 33 emulator a new decoder once drew a frame before it
     * (big run 51431681826, API 33 shard 3). By F5a that frame ends the tries ("Das erste Bild
     * beendet alles; der nächste Fehler beginnt wieder bei 3 Sekunden"), so the app was right and
     * the hook let through what it must not. While the decoders fail, every frame therefore stays
     * in the decoder ([MonitorService.videoWithholdsFramesForTests]): the renderer still takes the
     * hook at each render and sees each failure, as that hook keeps only the output back, but no
     * frame reaches the screen.
     */
    private fun keepFailing(on: Boolean) {
        MonitorService.videoDecoderKeepsFailingForTests = on
        MonitorService.videoWithholdsFramesForTests = on
    }

    /** Starts monitoring and gives the time until the player plays. */
    private fun timeToPlay(): Long {
        val startedAt = SystemClock.elapsedRealtime()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        DiagnosticLog.verbose = true
        waitUntil("the player plays", START_MS, pollMs = SOUND_POLL_MS) { "playback state 3" in DiagnosticLog.text() }
        return SystemClock.elapsedRealtime() - startedAt
    }

    /**
     * The release of a decoder that failed takes 2 s, as a busy hardware decoder's can. It runs off
     * the playback thread, which waits for it 150 ms at most: the sound flows on,
     * the log says so, and the next try brings the picture.
     */
    @Test
    fun aSlowReleaseOfTheDecoderNeverHoldsTheSound() {
        startPlaying()
        val waitsBefore = WaitSpan.begin()
        MonitorService.videoDecoderReleaseDelayForTestsMs = SLOW_RELEASE_MS
        // Issue #217: the waits for decoders share one budget per window; after a window with none,
        // the release gets its whole wait, and its line says so.
        SystemClock.sleep(WaitBudget.WINDOW_MS)
        val watch = Watch()
        MonitorService.failVideoDecoderForTests = true
        watch.until("the picture moves again", BACK_MS + SLOW_RELEASE_MS) { MOVES_AGAIN in after(OFF) }
        watch.during(SETTLE_MS)
        val log = DiagnosticLog.text()
        Log.i(TAG, "slow release: longest sound gap ${watch.longestGapMs} ms")
        assertTrue("the release went on beside the sound: $log", SLOW_RELEASE in log)
        assertNothingReachedThePlayer(watch, log, waitsBefore)
    }

    /** Nothing of the video reached the player or the sound: see the class. */
    private fun assertNothingReachedThePlayer(watch: Watch, log: String, waitsBefore: WaitSpan) {
        assertFalse(
            "no player error, no outage, no new connection, no alarm: ${watch.states}, log: $log",
            "player error" in log || "-> INTERRUPTED" in log || NEW_CONNECTION in log || "-> ALARM" in log,
        )
        assertEquals("only ever connected: ${watch.states}", listOf(WatchdogState.CONNECTED.name), watch.states.keys.toList())
        // N8: a decoder that is set up, released, fails or is tried again may cost the player a
        // wait under 1 s (issue #217); a wait for the video that lasts is still found.
        waitsBefore.assertNoLongWait("no long wait of the player", log)
        // Issue #215: what the log says about the time of the longest gap, so that a gap tells
        // whether a decoder held the playback thread then (set-up, release, a try) or nothing did.
        val gap = "the longest was ${watch.longestGapMs} ms" + (watch.longestGapEndedAt?.let { ", until about $it" } ?: "")
        val around = if (watch.longestGapMs >= GAP_REPORT_MS) watch.logAroundLongestGap() else ""
        if (around.isNotEmpty()) {
            // Line by line: logcat cuts an entry at about 4 kB.
            Log.i(TAG, "sound gap: $gap; the log from 1 s before it:")
            around.lines().forEach { Log.i(TAG, "sound gap: $it") }
        }
        assertTrue("the sound flowed without a gap; $gap; the log from 1 s before it:\n$around", watch.longestGapMs < SOUND_GAP_MS)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * Watches the sound, the state and the log while a test waits: the longest time in which the
     * level meter got no new buffer of sound, the states seen, and when (ms since the watch began)
     * each line of a decoder going off and of a try first appeared.
     */
    private inner class Watch {
        private val startedAt = SystemClock.elapsedRealtime()
        private var buffers = checkNotNull(MonitorMode.levelMeter).totalBuffers
        private var lastGrowthAt = startedAt
        private var logReadAt = 0L
        private val offsBefore = count(DiagnosticLog.text(), OFF)
        private val triesBefore = count(DiagnosticLog.text(), TRIED)
        var longestGapMs = 0L

        /** The clock time of the log (DiagnosticLog's) when the longest gap was last seen, at its end. */
        var longestGapEndedAt: LocalTime? = null
        val states = linkedMapOf<String, Long>()
        val offs = mutableListOf<Long>()
        val tries = mutableListOf<Long>()
        val moves = mutableListOf<Long>()
        private val movesBefore = count(DiagnosticLog.text(), MOVES_AGAIN)
        var oldSeen = false

        fun elapsed(): Long = SystemClock.elapsedRealtime() - startedAt

        private fun poll(readLog: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            val current = MonitorMode.levelMeter?.totalBuffers ?: buffers
            if (current != buffers) {
                buffers = current
                lastGrowthAt = now
            }
            if (now - lastGrowthAt > longestGapMs) {
                longestGapMs = now - lastGrowthAt
                longestGapEndedAt = LocalTime.now()
            }
            val key = "${MonitorMode.state}${if (MonitorMode.alarm) " alarm" else ""}"
            if (key !in states) states[key] = now - startedAt
            oldSeen = oldSeen || MonitorMode.pictureOld
            if (readLog || now - logReadAt >= LOG_POLL_MS) {
                logReadAt = now
                val log = DiagnosticLog.text()
                repeat(count(log, OFF) - offsBefore - offs.size) { offs += now - startedAt }
                repeat(count(log, TRIED) - triesBefore - tries.size) { tries += now - startedAt }
                repeat(count(log, MOVES_AGAIN) - movesBefore - moves.size) { moves += now - startedAt }
            }
        }

        fun until(what: String, timeoutMs: Long, condition: () -> Boolean) = until({ what }, timeoutMs, condition)

        /** As above; [what] is read at the timeout, so that it can name a state of that moment. */
        fun until(what: () -> String, timeoutMs: Long, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (true) {
                poll()
                if (condition()) {
                    // The lines that came with what was awaited, such as the try before the picture.
                    poll(readLog = true)
                    return
                }
                if (SystemClock.elapsedRealtime() > deadline) {
                    throw AssertionError(
                        "Timed out after $timeoutMs ms waiting until ${what()}. State ${MonitorMode.state}, " +
                            "log: ${DiagnosticLog.text().takeLast(LOG_TAIL)}",
                    )
                }
                SystemClock.sleep(SOUND_POLL_MS)
            }
        }

        /** The lines of the log from [GAP_LOG_BEFORE_MS] before the longest gap began until just after it ended. */
        fun logAroundLongestGap(): String {
            val end = longestGapEndedAt ?: return ""
            // Measured from the end, so that a window across midnight holds as well.
            val range = -(longestGapMs + GAP_LOG_BEFORE_MS)..GAP_LOG_AFTER_MS
            return DiagnosticLog.text().lines().filter { line ->
                val at = logTime(line)
                at != null && msBetween(end, at) in range
            }.joinToString("\n")
        }

        fun during(ms: Long) {
            val end = SystemClock.elapsedRealtime() + ms
            while (SystemClock.elapsedRealtime() < end) {
                poll()
                SystemClock.sleep(SOUND_POLL_MS)
            }
            poll(readLog = true)
        }
    }

    /** How often [what] stands in [text]. */
    private fun count(text: String, what: String): Int {
        var n = 0
        var at = text.indexOf(what)
        while (at >= 0) {
            n++
            at = text.indexOf(what, at + what.length)
        }
        return n
    }

    /** The log after the first [line], empty while there is none. */
    private fun after(line: String): String = DiagnosticLog.text().substringAfter(line, "")

    /** The app goes to the background, [meanwhile] runs, and the app comes back to the front. */
    private fun toTheBackgroundAndBack(meanwhile: () -> Unit) {
        checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
        waitUntil("the app is in the background", UI_MS) { !MonitorMode.foreground }
        meanwhile()
        checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
        waitUntil("the app is in front", UI_MS) { MonitorMode.foreground }
    }

    /** Starts monitoring with the detailed log and waits until the screen shows the video while the player plays. */
    private fun startPlaying() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("state is CONNECTED", START_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        // After the start, which sets the log as the settings say.
        DiagnosticLog.verbose = true
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
    }


    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, pollMs: Long = POLL_MS, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(pollMs)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "watchdog \"${MonitorMode.watchdogText}\", log: ${DiagnosticLog.text().takeLast(LOG_TAIL)}",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val TAG = "DecoderErrorE2eTest"

        /**
         * A short detection time, so that a wait of the player would show as an outage. Without the
         * small window (F8a, on by default since issue #267): leaving here is leaving as before.
         */
        val QUICK = AppSettings(detectionTimeSeconds = 3, maxReconnectDelaySeconds = 5, pictureInPicture = false)

        /** GatedVideoRenderer's lines: a decoder on the screen fails, a new one is tried, the picture moves. */
        const val OFF = "video decoder off: error of the video decoder on the screen"
        const val TRIED = "video decoder tried again on the screen (try"
        const val MOVES_AGAIN = "video moves again on the screen"
        const val OFF_THREAD = "video decoder set up off the playback thread"
        const val SLOW_RELEASE = "the release of a video decoder took longer than 150 ms"

        /** The start of the compact log's line of a decoder going off. */
        const val OFF_LINE = "Monitor: video decoder off"

        /** The watchdog's line when a working connection gives way to a new one. */
        const val NEW_CONNECTION = "CONNECTED -> CONNECTING"

        /**
         * The longest time without a new buffer of sound, which must stay below it. N8 of the
         * specification (decision of 22 Dec 2026, issue #217): an interruption of the sound shorter
         * than 1 s at the start, at a change of stream and whenever a video decoder is set up,
         * released, fails or is tried again, also in the middle of a session, is accepted and needs
         * no fix; that is every case of this class. Until then this was 450 ms, derived from the
         * design (waits for decoders at most 150 ms together, the camera's sound packets about
         * 170 ms apart, this test's poll of 20 ms, a slow runner); the emulator broke it again and
         * again with gaps of 454 to 616 ms around a decoder's set-up, release or try. The waits stay
         * built as they are; gaps from [GAP_REPORT_MS] on still go to logcat with the log around
         * them. Before issue #180 an error of the decoder cost 1.7 s of sound.
         */
        const val SOUND_GAP_MS = 1_000L

        /** The first try 3 s after the error, measured by polling the log every 100 ms, on a slow runner. */
        const val FIRST_TRY_MIN_MS = 2_700L
        const val FIRST_TRY_MAX_MS = 4_500L

        /** The tries while every decoder fails, after the first error: 3, 3 + 6, 9 + 12, 21 + 24 s. */
        val EXPECTED_TRIES_MS = listOf(3_000L, 9_000L, 21_000L, 45_000L)

        /** And after the next rest of 30 s, once the decoders work again. */
        const val LAST_TRY_AFTER_MS = 75_000L

        /** How far a try may be from its time: the log is read every 100 ms, a set-up and a render take a while. */
        const val EARLY_MS = 300L
        const val LATE_MS = 1_500L

        /** Every decoder fails for this long after the first error: more than a minute, less than the fifth try. */
        const val FAILING_MS = 62_000L

        /** Until the fifth try at 75 s and its first frame, on a slow runner. */
        const val LAST_TRY_MS = 30_000L

        /** The old picture is told after 15 s; with a slow runner. */
        const val OLD_MS = 25_000L

        /** The try after 3 s, a key frame (one every 2 s) and a slow runner. */
        const val BACK_MS = 15_000L

        /** A try after up to 12 s, a key frame and a slow runner. */
        const val RETRY_MS = 25_000L

        /** At the return a decoder that rests is tried within this, not after the rest of its 6 s. */
        const val AT_ONCE_MS = 2_000L

        /**
         * Issue #215: every start of the test camera's stream waits for its first key frame (see
         * [aFirstDecoderThatFailsAtItsSetUpStillLetsTheSessionPlay]); `-g 30` at 15 frames a
         * second in e2e/mediamtx.yml. Two starts differ by up to this much by chance.
         */
        const val KEY_FRAME_INTERVAL_MS = 2_000L

        /** And by the sound buffer and a slow runner. */
        const val USUAL_SLACK_MS = 500L

        /** The video renderer counts as ready at once without a decoder; the audio's within a buffer or two. */
        const val VIDEO_READY_SLACK_MS = 300L

        /**
         * The failing set-up of the first decoder takes this long before it refuses. The first sound
         * of a start comes 200 to 810 ms after the attempt began on the runners of December 2026
         * (nightly run of issue #215 and the repeats of its PR), whatever the video does; a playback
         * thread held by the set-up would bring it only after this.
         */
        const val SLOW_REFUSAL_MS = 2_500L

        /**
         * The first sound comes at least this long before the failing set-up gives up. A playback
         * thread held by the set-up decodes no sound until it gave up, which makes this negative;
         * any margin above zero proves the same, and this one leaves room for the log's timing. Not
         * more: in the nightly of issue #215 the first sound came only after 2412 ms, about 600 ms
         * before the set-up gave up, on a healthy but slow runner.
         */
        const val SOUND_BEFORE_REFUSAL_MS = 250L

        /** The service's line on how the first session started (issue #179): first sound, plays, audio and video ready. */
        val SESSION_START = Regex(
            "Monitor: start plays: first sound after (\\d+|not yet)(?: ms)?, plays after (\\d+) ms; " +
                "ready: audio after (\\d+|not yet)(?: ms)?, video after (\\d+|not yet)(?: ms)?",
        )

        /** Issue #215: the log around a sound gap this long goes to logcat, for the nightly run. */
        const val GAP_REPORT_MS = 300L
        const val GAP_LOG_BEFORE_MS = 1_000L
        const val GAP_LOG_AFTER_MS = 300L
        const val NANOS_PER_MS = 1_000_000L
        const val NANOS_PER_DAY = 86_400_000_000_000L

        /** "HH:mm:ss.SSS" at the start of each line of DiagnosticLog. */
        const val LOG_TIME_LENGTH = 12
        const val START_MS = 30_000L

        /** The set-up of a decoder made slow by the tests; far beyond the sound Media3 keeps in its output. */
        const val SLOW_SETUP_MS = 2_000L
        const val SLOW_RELEASE_MS = 2_000L

        /** How far two clocks of the same set-up may differ. */
        const val TIMER_SLACK_MS = 20L

        /** The decoder goes off in the background after this; the test's own short time. */
        const val BACKGROUND_DELAY_MS = 1_000L
        const val BACKGROUND_MS = 10_000L

        const val SETTLE_MS = 2_000L
        const val UI_MS = 10_000L
        const val POLL_MS = 100L
        const val SOUND_POLL_MS = 20L
        const val LOG_POLL_MS = 100L
        const val LOG_TAIL = 3_000
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
