package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.stream.RtpWrapGuard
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
 * Issues #140 and #116, F5a: a picture that stands still while the sound plays, against the test
 * camera of `e2e/start-camera.sh` behind a [TcpRelay].
 *
 * The relay makes the RTP sequence numbers wrap within seconds. Without the app's guard, Media3
 * loses the packet after 65535 (shown first, so that the relay is known to provoke it); with it,
 * the numbers are renumbered ahead of the wrap, within the stream or from a connection's first
 * packet, and nothing is lost. A decoder that gives no frame
 * on the screen gets a new one after 6 s, the player never waits for it, and the picture moves
 * again once frames come.
 *
 * A picture that stops for any reason, here because the camera's video dies while its sound
 * lives, is not shown as live: after 15 s the home screen says that no new picture comes, and the
 * notice goes by itself with the next frame. Nothing reconnects for the picture, however long
 * it stands, so the sound is never touched for it. A camera at a low frame rate is not told as
 * old.
 */
@RunWith(AndroidJUnit4::class)
class VideoRepairE2eTest {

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
            try {
                relay?.close()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                MonitorMode.rtpWrapGuard = true
                MonitorService.videoWithholdsFramesForTests = false
                MonitorService.newVideoDecoderFailsForTests = false
                MonitorService.videoDecoderSetupDelayForTestsMs = null
                DiagnosticLog.verbose = false
                io.github.sanieldous.napreceiver.playback.FrameProbe.enabled = false
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The positive control: the relay brings the wrap, and Media3 alone loses a packet there. With
     * the switch of the debug screen off, as in a release build, the guard is off.
     */
    @Test
    fun withoutTheGuardMedia3LosesThePacketAfterTheWrap() {
        MonitorMode.rtpWrapGuard = false
        relay().wrapSoon = true
        startConnected()
        assertTrue(DiagnosticLog.text(), "RTP wrap guard=false" in DiagnosticLog.text())
        waitUntil(
            "Media3 misses the packet numbered 0. If this no longer happens after a change of Media3, " +
                "its fix of the wrap (androidx/media#3621: the shift in RtpPacketReorderingQueue, and " +
                "`% 65535` in RtpH265Reader) may be released: check that, and that RtspMessageChannel " +
                "still reads the connection as InterleavedRtpGuard does, then remove the guard " +
                "(gradle/libs.versions.toml, next to media3)",
            WRAP_MS,
        ) { LOST_PACKET in DiagnosticLog.text() }
        assertFalse("nothing was renumbered: ${DiagnosticLog.text()}", RENUMBERED in DiagnosticLog.text())
    }

    /**
     * With the guard, as the app runs, each channel is renumbered once ahead of the wrap, within
     * the stream: no packet is missed, the sound plays on without a wait, and the picture does not
     * stand still. The relay begins the numbers 40 packets below the guard's start.
     *
     * At the jump the reader of the sound (G.711) warns and keeps the packet, as on a real phone;
     * the reader of the picture says nothing, as the jump comes where a frame begins. A connection
     * may begin within a frame of the picture; Media3 drops the rest of that frame, with "Expected:
     * 0" and the first number (night of 16.12.2026, see [readerLines]).
     */
    @Test
    fun theGuardRenumbersAheadOfTheWrapAndNothingIsLost() {
        val toWrap = SEQUENCES - RtpWrapGuard.GUARD_START + TcpRelay.WRAP_AFTER_PACKETS
        relay().packetsToWrap = toWrap
        relay().wrapSoon = true
        startConnected()
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        waitUntil("picture and sound are renumbered", WRAP_MS) { renumberedChannels(AHEAD_OF_THE_WRAP) >= 2 }
        assertTrue(DiagnosticLog.text(), "RTP wrap guard=true" in DiagnosticLog.text())
        assertFalse(DiagnosticLog.text(), AT_FIRST_PACKET in DiagnosticLog.text())
        val sound = "RtpPcmReader: Received RTP packet with unexpected sequence number. " +
            "Expected: ${RtpWrapGuard.GUARD_START}; received: ${RtpWrapGuard.RESTART_AT}."
        assertNothingLost(joined = TcpRelay.firstNumber(toWrap), soundAtTheJump = sound)
    }

    /**
     * A connection that begins near the wrap is renumbered from its first packet on, where Media3
     * has no number yet: the first frame cannot span the wrap, and nothing is lost after it.
     */
    @Test
    fun aConnectionThatBeginsNearTheWrapIsRenumberedFromItsFirstPacket() {
        relay().wrapSoon = true
        startConnected()
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        waitUntil("picture and sound are renumbered", WRAP_MS) { renumberedChannels(AT_FIRST_PACKET) >= 2 }
        assertFalse(DiagnosticLog.text(), AHEAD_OF_THE_WRAP in DiagnosticLog.text())
        assertNothingLost(joined = RtpWrapGuard.RESTART_AT, soundAtTheJump = null)
    }

    /** How many channels have a line of the guard that ends in [how]. */
    private fun renumberedChannels(how: String): Int =
        Regex("RTP channel (\\d+) $RENUMBERED \\d+ to \\d+ $how").findAll(DiagnosticLog.text()).map { it.groupValues[1] }.toSet().size

    /**
     * Watches for [PAST_WRAP_MS] after the renumbering: no packet is missed, the picture never
     * stands still, the player never waits and the sound flows. Of Media3's readers only these may
     * speak of a sequence number: the reader of the picture once at the first number [joined], if
     * the connection began within a frame, and the reader of the sound exactly once with
     * [soundAtTheJump], if given: once for the one renumbering of its channel.
     *
     * Where the camera's numbers wrap from 65535 to 0 within that time: in the test that begins near
     * the wrap, 40 packets in, for the sound too (about six packets a second). The test that begins
     * below the guard's start does not reach the camera's wrap (4096 packets after the jump); that
     * the guard carries every packet across it is shown by the core tests (RtpWrapGuardTest,
     * "across many wraps" and "at a renumbering the video reader finds every frame whole"), and that
     * the relay brings it by [withoutTheGuardMedia3LosesThePacketAfterTheWrap].
     */
    private fun assertNothingLost(joined: Int, soundAtTheJump: String?) {
        val waitsBefore = WaitSpan.begin()
        val gapMs = longestSoundGapMs(PAST_WRAP_MS)
        val log = DiagnosticLog.text()
        val lines = readerLines(log)
        Log.i(TAG, "Media3's readers on the sequence numbers: ${lines.ifEmpty { listOf("nothing") }.joinToString(" | ")}")
        val join = "RtpH264Reader: Received RTP packet with unexpected sequence number. Expected: 0; received: $joined. Dropping packet."
        val unexplained = lines.filter { line -> join !in line && (soundAtTheJump == null || soundAtTheJump !in line) }
        assertTrue("no packet missed: $unexplained in $log", unexplained.isEmpty() && LOST_PACKET !in log)
        assertTrue("the join is dropped once at most: $log", lines.count { join in it } <= 1)
        if (soundAtTheJump != null) {
            val jumps = Regex("RTP channel (\\d+) $RENUMBERED").findAll(log).map { it.groupValues[1] }.toList()
            assertEquals("each channel was renumbered once: $log", jumps.distinct(), jumps)
            assertEquals("the reader of the sound noted its one jump once: $log", 1, lines.count { soundAtTheJump in it })
        }
        assertFalse("the picture never stood still: $log", STOOD_STILL in log)
        waitsBefore.assertNoLongWait("no long wait of the player")
        assertSoundFlowed(gapMs)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * What Media3's readers said about sequence numbers. "Expected: 0" with a reader of the picture
     * and the first number of its channel is a connection that began within a frame: Media3 has no
     * number before it, and takes -1 + 1 as the one it expects (RtpH264Reader of 1.11.1).
     */
    private fun readerLines(log: String): List<String> =
        log.lines().filter { "unexpected sequence number" in it || "Dropping packet" in it }

    /**
     * The relay drops the frames between key frames from the switch on, but what it passed before
     * is still on its way: in the socket, Media3's buffer and the decoder. Those frames are shown
     * after the switch at the full rate, about 1.3 s of them in CI run 51393866664 (23 frames in
     * the first window of 8 s against 4 in the others). This waits until a second passes with no
     * more frames than key frames only would bring, at most [DRAIN_MAX_MS]; an app that goes on
     * showing the full rate fails the windows that follow, as before.
     */
    private fun drainFullRateFrames() {
        val start = SystemClock.elapsedRealtime()
        val samples = ArrayDeque<Pair<Long, Long>>()
        val seen = mutableListOf<Long>()
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val frames = MonitorService.shownVideoFrames
            samples.addLast(now to frames)
            seen += frames
            while (samples.size > 1 && now - samples[1].first >= DRAIN_SPAN_MS) samples.removeFirst()
            val (spanFrom, framesFrom) = samples.first()
            if (now - spanFrom >= DRAIN_SPAN_MS && frames - framesFrom <= DRAINED_MAX) break
            if (now - start >= DRAIN_MAX_MS) break
            SystemClock.sleep(DRAIN_POLL_MS)
        }
        val firsts = seen.map { it - seen.first() }
        Log.i(TAG, "drained after ${SystemClock.elapsedRealtime() - start} ms; frames shown since the switch every $DRAIN_POLL_MS ms: $firsts")
    }

    /**
     * A decoder that keeps its frames on the screen, as one stuck after a lost key frame: after
     * 6 s it is restarted, the player never waits for it and the sound plays on; once frames come
     * again, the log says the picture moves again.
     */
    @Test
    fun aPictureThatStandsStillOnTheScreenGetsANewDecoderAndTheSoundPlaysOn() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val waitsBefore = WaitSpan.begin()

        MonitorService.videoWithholdsFramesForTests = true
        try {
            waitUntil("the decoder is restarted", RESTART_MS) { "$STOOD_STILL on the screen" in DiagnosticLog.text() }
            assertTrue(DiagnosticLog.text(), "video decoder restarted, from the next key frame (restart 1)" in DiagnosticLog.text())
            // The new decoder is stuck as well; the sound must not notice.
            val gapMs = longestSoundGapMs(STUCK_WATCH_MS)
            waitsBefore.assertNoLongWait("no long wait of the player for the video")
            assertSoundFlowed(gapMs)
        } finally {
            MonitorService.videoWithholdsFramesForTests = false
        }
        waitUntil("the picture moves again", UI_MS) { "video moves again on the screen" in DiagnosticLog.text() }
        SystemClock.sleep(SETTLE_MS)
        val log = DiagnosticLog.text()
        waitsBefore.assertNoLongWait("no long wait of the player at the return either")
        assertFalse(
            "no player error, no outage: $log",
            "player error" in log || "-> INTERRUPTED" in log || "-> CONNECTING" in log.substringAfter(STOOD_STILL),
        )
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * Big run of draft PR #275: on the Android 17 image the only H.264 decoder is a slow software
     * one, and the renderer has no decoder for a few renders after a restart. That must neither
     * start the count of restarts anew nor hide the return of the picture. Here every new decoder
     * takes [SLOW_SETUP_MS] to set up, longer than the playback thread waits for one: the second
     * restart is "restart 2" after the 10 s of the schedule, not a first one again after 6 s, and
     * the frames of the new decoder are told as the picture that moves again.
     */
    @Test
    fun aDecoderThatIsSlowToSetUpAfterARestartKeepsTheCount() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val waitsBefore = WaitSpan.begin()

        MonitorService.videoDecoderSetupDelayForTestsMs = SLOW_SETUP_MS
        MonitorService.videoWithholdsFramesForTests = true
        try {
            waitUntil("the decoder is restarted", RESTART_MS) { "$STOOD_STILL on the screen" in DiagnosticLog.text() }
            waitUntil("the decoder is restarted again", RESTART_MS) {
                DiagnosticLog.text().split("$STOOD_STILL on the screen").size > 2
            }
            val log = DiagnosticLog.text()
            assertTrue("the second restart counts on: $log", "from the next key frame (restart 2)" in log)
            assertEquals("restart 1 came once: $log", 1, log.split("(restart 1)").size - 1)
        } finally {
            MonitorService.videoWithholdsFramesForTests = false
        }
        waitUntil("the picture moves again", UI_MS) { "video moves again on the screen" in DiagnosticLog.text() }
        val log = DiagnosticLog.text()
        assertTrue(log, "after video decoder restart or try 2" in log)
        waitsBefore.assertNoLongWait("no long wait of the player")
        assertFalse("no player error, no outage: $log", "player error" in log || "-> INTERRUPTED" in log)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
    }

    /**
     * A new decoder that cannot be set up after a restart, as a real one may refuse: its error
     * never reaches the player (issue #180). The decoder rests, the player never waits, the sound
     * flows without a gap, nothing reconnects, and a new decoder is tried 3 s later, which fails as
     * well while the set-up is refused. Away from the app and back in front, before the rest of
     * 6 s is over, a decoder is tried at once, and the picture moves again.
     */
    @Test
    fun aNewDecoderThatFailsAfterARestartNeverReachesThePlayer() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val waitsBefore = WaitSpan.begin()

        MonitorService.newVideoDecoderFailsForTests = true
        MonitorService.videoWithholdsFramesForTests = true
        try {
            waitUntil("the decoder is restarted", RESTART_MS) { "$STOOD_STILL on the screen" in DiagnosticLog.text() }
            waitUntil("the new decoder fails and the video goes off", UI_MS) { DECODER_OFF in DiagnosticLog.text() }
            val gapMs = longestSoundGapMs(STUCK_WATCH_MS)
            val log = DiagnosticLog.text()
            assertTrue(log, "$DECODER_OFF: ExoPlaybackException ERROR_CODE_DECODER_INIT_FAILED" in log)
            assertTrue("a new decoder was tried 3 s later: $log", RETRIED in log)
            waitsBefore.assertNoLongWait("no long wait of the player")
            assertSoundFlowed(gapMs)
            assertFalse(
                "no player error, no outage: $log",
                "player error" in log || "-> INTERRUPTED" in log || "-> CONNECTING" in log.substringAfter(STOOD_STILL),
            )
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse(MonitorMode.alarm)
            assertTrue("the renderer knows the decoder fails", MonitorMode.videoDecoderFailing)
            // The tries are no restarts.
            assertFalse(log, "(restart 2)" in log)
        } finally {
            MonitorService.newVideoDecoderFailsForTests = false
            MonitorService.videoWithholdsFramesForTests = false
        }

        // Away and back in front, quicker than the change to the background stream.
        val triesBefore = DiagnosticLog.text().split(RETRIED).size
        val waitsBeforeReturn = WaitSpan.begin()
        checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
        waitUntil("the app is in the background", UI_MS) { !MonitorMode.foreground }
        checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
        waitUntil("a decoder is tried", UI_MS) { DiagnosticLog.text().split(RETRIED).size > triesBefore }
        waitUntil("the picture moves again", UI_MS) {
            "video moves again on the screen" in DiagnosticLog.text().substringAfterLast(RETRIED)
        }
        val log = DiagnosticLog.text()
        assertFalse("nothing fails any more", MonitorMode.videoDecoderFailing)
        waitsBeforeReturn.assertNoLongWait("no long wait of the player at the return")
        assertFalse("no player error, no outage: $log", "player error" in log || "-> INTERRUPTED" in log)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
    }

    /**
     * F5a: the camera's video dies while its sound lives. The sound plays on without a wait, and
     * after 15 s the home screen says that no new picture comes; the log says that no video came
     * in. When the video comes back, the notice goes by itself, without a new connection.
     */
    @Test
    fun aPictureWithoutVideoIsToldAsOldAndTheNoticeGoesWhenTheVideoComesBack() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val waitsBefore = WaitSpan.begin()

        relay().video = false
        val goneAt = SystemClock.elapsedRealtime()
        val gapMs = soundGapUntil("the picture is told as old", OLD_MS) { MonitorMode.pictureOld }
        val oldAfterMs = SystemClock.elapsedRealtime() - goneAt
        var log = DiagnosticLog.text()
        Log.i(TAG, "without video: told as old after $oldAfterMs ms, longest sound gap $gapMs ms")
        assertTrue("the log says why: $log", "$PICTURE_OLD 15 s while the sound plays (no video came in" in log)
        assertTrue("not before 15 s without a frame: $oldAfterMs ms", oldAfterMs >= OLD_AFTER_MS)
        assertSoundFlowed(gapMs)
        waitsBefore.assertNoLongWait("no long wait of the player for the video")
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        relay().video = true
        waitUntil("the notice goes with the video", UI_MS) { !MonitorMode.pictureOld }
        log = DiagnosticLog.text()
        assertTrue("the log says so: $log", MOVES_AGAIN in log)
        assertFalse("no new connection for it: $log", NEW_CONNECTION in log)
        assertFalse("no outage, no player error: $log", "-> INTERRUPTED" in log || "player error" in log)
        waitsBefore.assertNoLongWait("no long wait of the player")
        assertFalse(MonitorMode.alarm)
    }

    /**
     * F5a: video arrives, but the decoder keeps every frame for 90 s, also after its restarts at 6,
     * 16, 36 and 76 s. The notice comes after 15 s and stays; nothing reconnects for the picture, so
     * the sound is never touched: no wait of 1 s or more (N8), no outage, no gap. Once the decoder gives frames again,
     * the picture and the notice heal by themselves.
     */
    @Test
    fun aDecoderThatKeepsItsFramesForLongKeepsTheNoticeAndNeverTouchesTheSound() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val waitsBefore = WaitSpan.begin()

        MonitorService.videoWithholdsFramesForTests = true
        val gapMs: Long
        try {
            val stuckAt = SystemClock.elapsedRealtime()
            val untilOldGapMs = soundGapUntil("the picture is told as old", OLD_MS) { MonitorMode.pictureOld }
            var stillOld = true
            var restGapMs = 0L
            val end = stuckAt + LONG_STUCK_MS
            while (SystemClock.elapsedRealtime() < end) {
                restGapMs = maxOf(restGapMs, longestSoundGapMs(CHECK_EVERY_MS))
                stillOld = stillOld && MonitorMode.pictureOld
            }
            gapMs = maxOf(untilOldGapMs, restGapMs)
            assertTrue("the notice stayed while no frame came: ${DiagnosticLog.text()}", stillOld)
        } finally {
            MonitorService.videoWithholdsFramesForTests = false
        }
        waitUntil("the notice goes by itself", RESTART_MS) { !MonitorMode.pictureOld }
        val log = DiagnosticLog.text()
        // N8: a wait under 1 s is acceptable (run 51256130928 saw one of 8 ms, from the audio
        // renderer); one of 1 s or more while the decoder is repaired is not ([WaitSpan]).
        val waitsMs = waitsBefore.waitsMs(log)
        Log.i(TAG, "decoder keeps its frames for $LONG_STUCK_MS ms: longest sound gap $gapMs ms, waits of the player $waitsMs ms")
        assertTrue("the log says video came in: $log", "$PICTURE_OLD 15 s while the sound plays (" in log && "video buffers came in" in log)
        assertTrue("the decoder was restarted: $log", "video decoder restarted" in log)
        assertTrue("the log says the picture moves again: $log", MOVES_AGAIN in log)
        assertSoundFlowed(gapMs)
        waitsBefore.assertNoLongWait("no long wait of the player while the decoder was repaired", log)
        assertFalse("no outage, no reconnect: $log", "-> CONNECTING" in log.substringAfter("CONNECTING -> CONNECTED"))
        assertNoNewConnection(log)
    }

    /**
     * F5a: the camera's video stops for longer than a minute, its sound lives on. The notice comes
     * and stays; when the video comes back, the running decoder takes the next key frame, and the
     * picture and the notice heal by themselves, without a new connection and without a gap in the
     * sound.
     */
    @Test
    fun aLongGapOfTheVideoHealsByItselfWithoutANewConnection() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val waitsBefore = WaitSpan.begin()

        relay().video = false
        val goneAt = SystemClock.elapsedRealtime()
        var gapMs = soundGapUntil("the picture is told as old", OLD_MS) { MonitorMode.pictureOld }
        gapMs = maxOf(gapMs, longestSoundGapMs(goneAt + LONG_GAP_MS - SystemClock.elapsedRealtime()))
        assertTrue("still told as old: ${DiagnosticLog.text()}", MonitorMode.pictureOld)
        relay().video = true
        val backAt = SystemClock.elapsedRealtime()
        gapMs = maxOf(gapMs, soundGapUntil("the notice goes by itself", UI_MS) { !MonitorMode.pictureOld })
        val healedAfterMs = SystemClock.elapsedRealtime() - backAt
        gapMs = maxOf(gapMs, longestSoundGapMs(SETTLE_MS))
        val log = DiagnosticLog.text()
        Log.i(TAG, "video gone for $LONG_GAP_MS ms: picture back $healedAfterMs ms after the video, longest sound gap $gapMs ms")
        assertTrue("the log says the picture moves again: $log", MOVES_AGAIN in log)
        assertSoundFlowed(gapMs)
        waitsBefore.assertNoLongWait("no long wait of the player")
        assertNoNewConnection(log)
    }

    /** Nothing reconnected, renewed, waited or failed: the sound was never touched for the picture. */
    private fun assertNoNewConnection(log: String) {
        assertFalse(
            "no new connection, no outage, no alarm: $log",
            NEW_CONNECTION in log || "connection renewed" in log || "-> INTERRUPTED" in log ||
                "-> ALARM" in log || "player error" in log,
        )
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * A camera that offers a video track but sends no video from the start, only its sound. Media3
     * counts the buffered time of a session by its slowest track, so the player never starts to
     * play and no sound is heard, although decoded sound reaches the level meter. Issue #179: the
     * app never says "connected" for it. It stays "connecting", and the start fails like that of a
     * camera that answers without sound: after the grace period counted from the start, with no
     * alarm, and the notice says that the sound arrives but playback does not start. Before #179 it said "connected" after
     * about a second and gave the alarm after the detection time and the grace period counted
     * from there; the end may not come later than that.
     */
    @Test
    fun aCameraThatSendsNoVideoFromTheStartIsNeverShownAsConnected() {
        relay().video = false
        MonitorMode.notice = ""
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        val startedAt = SystemClock.elapsedRealtime()
        val seen = linkedMapOf<String, Long>()
        var sound = 0
        waitUntil("the failed start", NO_VIDEO_END_MS) {
            DiagnosticLog.verbose = true
            val key = "${MonitorMode.state}${if (MonitorMode.alarm) " alarm" else ""}"
            if (key !in seen) seen[key] = SystemClock.elapsedRealtime() - startedAt
            sound = maxOf(sound, MonitorMode.levelMeter?.totalBuffers ?: 0)
            MonitorMode.noticeStartFailed
        }
        val endedAt = SystemClock.elapsedRealtime() - startedAt
        val log = DiagnosticLog.text()
        Log.i(TAG, "no video from the start: states at ms $seen; start failed after $endedAt ms; sound buffers $sound")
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
        // The grace period from the start, and a tick. The alarm before #179 came the detection
        // time and the grace period after the first sound, which took about a second.
        val connectingAt = checkNotNull(seen[WatchdogState.CONNECTING.name]) { "connecting: $seen" }
        assertTrue("not later than the alarm was: $seen, ended at $endedAt", endedAt - connectingAt <= GRACE_MS + DETECTION_MS)
    }

    /**
     * A camera at a low frame rate: only the key frames reach the app, one every 2 s. The picture
     * moves in every window, is never told as old, and the player never waits.
     */
    @Test
    fun aCameraWithOneFrameEveryTwoSecondsIsNotToldAsOld() {
        io.github.sanieldous.napreceiver.playback.FrameProbe.events.clear()
        io.github.sanieldous.napreceiver.playback.FrameProbe.enabled = true
        val marks = mutableListOf("${SystemClock.elapsedRealtime()} test start")
        startConnected()
        marks += "${SystemClock.elapsedRealtime()} test connected"
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        marks += "${SystemClock.elapsedRealtime()} test first frame seen"
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        marks += "${SystemClock.elapsedRealtime()} test playing seen"
        val waitsBefore = WaitSpan.begin()

        marks += "${SystemClock.elapsedRealtime()} test switch shown=${MonitorService.shownVideoFrames}"
        relay().videoKeyFramesOnly = true
        SystemClock.sleep(3_500L)
        marks += "${SystemClock.elapsedRealtime()} test drained shown=${MonitorService.shownVideoFrames}"
        val shown = mutableListOf<Long>()
        repeat(FEW_FRAMES_WINDOWS) { window ->
            val from = MonitorService.shownVideoFrames
            marks += "${SystemClock.elapsedRealtime()} test window $window begins shown=$from"
            SystemClock.sleep(FEW_FRAMES_WINDOW_MS)
            shown += MonitorService.shownVideoFrames - from
        }
        marks += "${SystemClock.elapsedRealtime()} test windows end shown=${MonitorService.shownVideoFrames} $shown"
        io.github.sanieldous.napreceiver.playback.FrameProbe.enabled = false
        val probe = (marks + relay().videoProbe + io.github.sanieldous.napreceiver.playback.FrameProbe.events)
            .sortedBy { it.substringBefore(' ').toLongOrNull() ?: 0L }
        probe.forEachIndexed { index, line ->
            Log.i("FrameProbe", line)
            if (index % 100 == 99) SystemClock.sleep(50)
        }
        DiagnosticLog.text().lines().forEachIndexed { index, line ->
            Log.i("FrameProbeLog", line)
            if (index % 100 == 99) SystemClock.sleep(50)
        }
        val log = DiagnosticLog.text()
        Log.i(TAG, "key frames only: frames shown per $FEW_FRAMES_WINDOW_MS ms $shown")
        // 15 frames a second would be 120 in a window; key frames only are about 4.
        assertTrue("the relay thinned the video to its key frames: $shown", shown.all { it <= THINNED_MAX })
        assertTrue("the picture moved in every window: $shown, log: $log", shown.all { it > 0 })
        assertFalse("never told as old: $log", PICTURE_OLD in log || MonitorMode.pictureOld)
        waitsBefore.assertNoLongWait("no long wait of the player")
        assertFalse("no outage, no new connection: $log", "-> INTERRUPTED" in log || NEW_CONNECTION in log)
    }

    /**
     * Waits until [condition] holds, as [waitUntil], and returns the longest time meanwhile in
     * which the level meter got no new buffer of sound.
     */
    private fun soundGapUntil(what: String, timeoutMs: Long, condition: () -> Boolean): Long {
        val meter = checkNotNull(MonitorMode.levelMeter)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var buffers = meter.totalBuffers
        var lastGrowthAt = SystemClock.elapsedRealtime()
        var longest = 0L
        while (!condition()) {
            val now = SystemClock.elapsedRealtime()
            if (now > deadline) {
                throw AssertionError(
                    "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                        "log: ${DiagnosticLog.text().takeLast(LOG_TAIL)}",
                )
            }
            val current = meter.totalBuffers
            if (current != buffers) {
                buffers = current
                lastGrowthAt = now
            }
            longest = maxOf(longest, now - lastGrowthAt)
            SystemClock.sleep(SOUND_POLL_MS)
        }
        return longest
    }

    /**
     * The longest time within [ms] in which the level meter got no new buffer of sound. The
     * player feeds the sink every few milliseconds while it plays; a wait of the player, or a
     * playback thread held up, shows as a gap.
     */
    private fun longestSoundGapMs(ms: Long): Long {
        val meter = checkNotNull(MonitorMode.levelMeter)
        val end = SystemClock.elapsedRealtime() + ms
        var buffers = meter.totalBuffers
        var lastGrowthAt = SystemClock.elapsedRealtime()
        var longest = 0L
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val current = meter.totalBuffers
            if (current != buffers) {
                buffers = current
                lastGrowthAt = now
            }
            longest = maxOf(longest, now - lastGrowthAt)
            if (now >= end) return longest
            SystemClock.sleep(SOUND_POLL_MS)
        }
    }

    private fun assertSoundFlowed(gapMs: Long) {
        assertTrue("the sound flowed without a gap; the longest was $gapMs ms", gapMs < SOUND_GAP_MS)
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    /** Starts monitoring with the detailed log, which has the waits of the player. */
    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        // After the start, which sets the log as the settings say.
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

        /**
         * A short detection time, so that a wait of the player would be seen. Without the small
         * window (F8a, on by default since issue #267): leaving here is leaving as before.
         */
        val QUICK = AppSettings(detectionTimeSeconds = 3, maxReconnectDelaySeconds = 5, pictureInPicture = false)

        const val TAG = "VideoRepairE2eTest"
        const val SEQUENCES = 65_536

        /** What Media3 logs when the packet after 65535 is gone. */
        const val LOST_PACKET = "Expected: 0; received: 1."
        const val RENUMBERED = "renumbered from"
        const val AHEAD_OF_THE_WRAP = "ahead of the wrap"
        const val AT_FIRST_PACKET = "at its first packet"
        const val STOOD_STILL = "video stood still"
        const val DECODER_OFF = "video decoder off: error of the video decoder on the screen"
        const val RETRIED = "video decoder tried again on the screen"
        const val PICTURE_OLD = "no new picture on the screen for"
        const val MOVES_AGAIN = "the picture on the screen moves again"

        /** The watchdog's line when a working connection gives way to a new one. */
        const val NEW_CONNECTION = "CONNECTED -> CONNECTING"

        /** The grace period of 30 s and a slow runner: the failed start comes by then. */
        const val NO_VIDEO_END_MS = 90_000L

        /** The detection time of [QUICK]. */
        const val DETECTION_MS = 3_000L

        /** The grace period of the default settings, which [QUICK] keeps. */
        const val GRACE_MS = 30_000L

        /** GatedVideoRenderer.PICTURE_OLD_AFTER_MS, less the time the last frame may have come before the cut. */
        const val OLD_AFTER_MS = 14_000L

        /** 15 s, the video still buffered, and a slow runner. */
        const val OLD_MS = 30_000L

        /** Longer than the decoder restarts at 6, 16, 36 and 76 s, and than the minute of the reconnect there was. */
        const val LONG_STUCK_MS = 90_000L

        /** The video gone for longer than a minute. */
        const val LONG_GAP_MS = 70_000L

        /** How often the long tests look whether the notice is still there. */
        const val CHECK_EVERY_MS = 1_000L

        /** Twice the time after which a picture is told as old. */
        const val FEW_FRAMES_WINDOWS = 4
        const val FEW_FRAMES_WINDOW_MS = 8_000L

        /** Frames in a window with key frames only: about 4 at one every 2 s, with room. */
        const val THINNED_MAX = 12L

        /** The drain after the switch to key frames: a span of 1 s with at most 2 frames, within 4 s. */
        const val DRAIN_SPAN_MS = 1_000L
        const val DRAINED_MAX = 2L
        const val DRAIN_MAX_MS = 4_000L
        const val DRAIN_POLL_MS = 100L

        /**
         * Far above the time between two buffers of sound (the test camera sends about six a
         * second). A shorter hold-up that is a wait of the player is caught by the count of waits;
         * this catches one that is not, such as a playback thread held up by a decoder.
         */
        const val SOUND_GAP_MS = 1_500L
        const val SOUND_POLL_MS = 20L

        /** 40 packets of sound at about six a second, and a slow runner. */
        const val WRAP_MS = 40_000L

        /** Longer than the sound needs for 40 packets. */
        const val PAST_WRAP_MS = 12_000L

        /** The first restart after 6 s without a frame, and a slow runner. */
        const val RESTART_MS = 25_000L

        /** Longer than the playback thread waits for a decoder's set-up (100 ms), shorter than a key frame's gap. */
        const val SLOW_SETUP_MS = 500L

        /** Less than the 10 s to the second restart, more than the 3 s to the first try after an error. */
        const val STUCK_WATCH_MS = 4_000L
        const val SETTLE_MS = 2_000L
        const val UI_MS = 10_000L
        const val POLL_MS = 100L
        const val LOG_TAIL = 3_000
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
