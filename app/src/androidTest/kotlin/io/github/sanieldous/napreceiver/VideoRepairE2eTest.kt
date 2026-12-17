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
 * notice goes by itself with the next frame. A picture that stays old for a minute while video
 * arrives gets one new connection; without any video, none. A camera at a low frame rate is not
 * told as old.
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
                DiagnosticLog.verbose = false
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
        val waitsBefore = waits()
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
        assertEquals("the player did not wait: $log", waitsBefore, waits())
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
     * A decoder that keeps its frames on the screen, as one stuck after a lost key frame: after
     * 6 s it is restarted, the player never waits for it and the sound plays on; once frames come
     * again, the log says the picture moves again.
     */
    @Test
    fun aPictureThatStandsStillOnTheScreenGetsANewDecoderAndTheSoundPlaysOn() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val waitsBefore = waits()

        MonitorService.videoWithholdsFramesForTests = true
        try {
            waitUntil("the decoder is restarted", RESTART_MS) { "$STOOD_STILL on the screen" in DiagnosticLog.text() }
            assertTrue(DiagnosticLog.text(), "video decoder restarted, from the next key frame (restart 1)" in DiagnosticLog.text())
            // The new decoder is stuck as well; the sound must not notice.
            val gapMs = longestSoundGapMs(STUCK_WATCH_MS)
            assertEquals("the player did not wait for the video: ${DiagnosticLog.text()}", waitsBefore, waits())
            assertSoundFlowed(gapMs)
        } finally {
            MonitorService.videoWithholdsFramesForTests = false
        }
        waitUntil("the picture moves again", UI_MS) { "video moves again on the screen" in DiagnosticLog.text() }
        SystemClock.sleep(SETTLE_MS)
        val log = DiagnosticLog.text()
        assertEquals("the player did not wait at the return either: $log", waitsBefore, waits())
        assertFalse(
            "no player error, no outage: $log",
            "player error" in log || "-> INTERRUPTED" in log || "-> CONNECTING" in log.substringAfter(STOOD_STILL),
        )
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * A new decoder that cannot be set up after a restart, as a real one may refuse: its error
     * never reaches the player. The decoder stays off until the next connection, the player never
     * waits, the sound flows without a gap, nothing reconnects, and the home screen says that the
     * picture is stuck. Back in front, one more decoder is tried, and the picture moves again.
     */
    @Test
    fun aNewDecoderThatFailsAfterARestartNeverReachesThePlayer() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val waitsBefore = waits()

        MonitorService.newVideoDecoderFailsForTests = true
        MonitorService.videoWithholdsFramesForTests = true
        try {
            waitUntil("the decoder is restarted", RESTART_MS) { "$STOOD_STILL on the screen" in DiagnosticLog.text() }
            waitUntil("the new decoder fails and the video goes off", UI_MS) { DECODER_OFF in DiagnosticLog.text() }
            val gapMs = longestSoundGapMs(STUCK_WATCH_MS)
            val log = DiagnosticLog.text()
            assertTrue(log, "error of the video decoder after restart 1" in log.substringAfter(DECODER_OFF, ""))
            assertEquals("the player did not wait: $log", waitsBefore, waits())
            assertSoundFlowed(gapMs)
            assertFalse(
                "no player error, no outage: $log",
                "player error" in log || "-> INTERRUPTED" in log || "-> CONNECTING" in log.substringAfter(STOOD_STILL),
            )
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse(MonitorMode.alarm)
            assertTrue("the home screen says the picture is stuck", MonitorMode.videoOffForSession)
        } finally {
            MonitorService.newVideoDecoderFailsForTests = false
            MonitorService.videoWithholdsFramesForTests = false
        }
        // Off for the session: no further restart, although no frame comes.
        SystemClock.sleep(SETTLE_MS)
        assertFalse(DiagnosticLog.text(), "(restart 2)" in DiagnosticLog.text())

        // Away and back in front, quicker than the change to the background stream.
        val waitsBeforeReturn = waits()
        checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
        waitUntil("the app is in the background", UI_MS) { !MonitorMode.foreground }
        checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
        waitUntil("one more decoder is tried", UI_MS) { RETRIED in DiagnosticLog.text() }
        waitUntil("the picture moves again", UI_MS) {
            "video moves again on the screen" in DiagnosticLog.text().substringAfter(RETRIED)
        }
        val log = DiagnosticLog.text()
        assertFalse("the hint goes", MonitorMode.videoOffForSession)
        assertEquals("the player did not wait at the return: $log", waitsBeforeReturn, waits())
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
        val waitsBefore = waits()

        relay().video = false
        val goneAt = SystemClock.elapsedRealtime()
        val gapMs = soundGapUntil("the picture is told as old", OLD_MS) { MonitorMode.pictureOld }
        val oldAfterMs = SystemClock.elapsedRealtime() - goneAt
        var log = DiagnosticLog.text()
        Log.i(TAG, "without video: told as old after $oldAfterMs ms, longest sound gap $gapMs ms")
        assertTrue("the log says why: $log", "$PICTURE_OLD 15 s while the sound plays (no video came in" in log)
        assertTrue("not before 15 s without a frame: $oldAfterMs ms", oldAfterMs >= OLD_AFTER_MS)
        assertSoundFlowed(gapMs)
        assertEquals("the player never waited for the video: $log", waitsBefore, waits())
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        relay().video = true
        waitUntil("the notice goes with the video", UI_MS) { !MonitorMode.pictureOld }
        log = DiagnosticLog.text()
        assertTrue("the log says so: $log", MOVES_AGAIN in log)
        assertFalse("no new connection for it: $log", RECONNECTING in log)
        assertFalse("no outage, no player error: $log", "-> INTERRUPTED" in log || "player error" in log)
        assertEquals("the player did not wait: $log", waitsBefore, waits())
        assertFalse(MonitorMode.alarm)
    }

    /**
     * F5a: the video of the session stays dead while its sound lives. The picture is told as old,
     * but nothing reconnects for it: a new connection would get no video either and could not start
     * to play, so it would turn working sound into an outage. The log says so once, and the sound
     * plays on without a gap, a wait or an outage.
     */
    @Test
    fun aPictureWithoutAnyVideoIsNotReconnectedAndTheSoundPlaysOn() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val waitsBefore = waits()

        relay().cutVideoOfOpenConnections()
        var gapMs = soundGapUntil("the picture is told as old", OLD_MS) { MonitorMode.pictureOld }
        gapMs = maxOf(gapMs, soundGapUntil("no reconnect, for want of video", RECONNECT_MS) { NO_VIDEO in DiagnosticLog.text() })
        gapMs = maxOf(gapMs, longestSoundGapMs(AFTER_NO_VIDEO_MS))
        val log = DiagnosticLog.text()
        Log.i(TAG, "no video at all: longest sound gap $gapMs ms")
        assertFalse("nothing reconnected: $log", RECONNECTING in log)
        assertEquals("said once: $log", 1, Regex(Regex.escape(NO_VIDEO)).findAll(log).count())
        assertTrue("the picture is still told as old", MonitorMode.pictureOld)
        assertSoundFlowed(gapMs)
        assertEquals("the player never waited: $log", waitsBefore, waits())
        assertFalse("no outage, no alarm: $log", "-> INTERRUPTED" in log || "-> ALARM" in log || "player error" in log)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * F5a: video arrives, but no frame reaches the screen (a decoder that keeps its frames, also
     * after its restarts at 6, 16 and 36 s). A minute after the last frame the connection is renewed
     * for the picture, as F5b renews one: no outage, the sound back within a second or two. The new
     * session's first frame reaches the screen, and the notice goes.
     */
    @Test
    fun aPictureThatStandsWhileVideoArrivesGetsANewConnectionThatBringsItBack() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }

        MonitorService.videoWithholdsFramesForTests = true
        val stuckAt = SystemClock.elapsedRealtime()
        val beforeGapMs: Long
        try {
            beforeGapMs = soundGapUntil("the picture is told as old", OLD_MS) { MonitorMode.pictureOld }
            soundGapUntil("the connection is renewed for the picture", RECONNECT_MS) { RECONNECTING in DiagnosticLog.text() }
        } finally {
            MonitorService.videoWithholdsFramesForTests = false
        }
        val reconnectAfterMs = SystemClock.elapsedRealtime() - stuckAt
        val gapMs = soundGapUntil("the renewal for the picture ends", UI_MS) { RECONNECTED in DiagnosticLog.text() }
        waitUntil("the new session shows the video", UI_MS) { "first video frame on the screen" in after(RECONNECTING) }
        waitUntil("the notice goes", UI_MS) { !MonitorMode.pictureOld }
        val log = DiagnosticLog.text()
        Log.i(TAG, "video without frames: renewed after $reconnectAfterMs ms, longest sound gap $gapMs ms")
        assertSoundFlowed(beforeGapMs)
        assertTrue("the decoder was restarted first: $log", "video decoder restarted" in log.substringBefore(RECONNECTING))
        assertTrue("a minute after the last frame: $reconnectAfterMs ms, log: $log", reconnectAfterMs >= RECONNECT_AFTER_MS)
        assertTrue("with sound, connected: $log", "$RECONNECTED first sound after" in log && "connected after" in after(RECONNECTED))
        assertEquals("one reconnect: $log", 1, Regex(Regex.escape(RECONNECTING)).findAll(log).count())
        assertTrue("the sound was back within a renewal's gap: $gapMs ms", gapMs < RENEWAL_GAP_MS)
        assertFalse("no outage, no alarm: $log", "-> INTERRUPTED" in log || "-> ALARM" in log || "player error" in log)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
    }

    /**
     * F5a: a renewal for the picture whose new connection brings no sound (the relay passes no
     * media on new connections). It ends as any renewal that fails: shown as "connected" until the
     * detection time is over, then an outage as for any loss of the sound, not sooner; the watchdog
     * reconnects as after any loss, and with the camera back no alarm sounds within the grace period.
     */
    @Test
    fun aRenewalForThePictureWithoutSoundEndsAsAnyLossWould() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        // The connection that plays keeps its media; every new one gets none.
        relay().mediaDelayMs = TcpRelay.NEVER

        MonitorService.videoWithholdsFramesForTests = true
        try {
            waitUntil("the connection is renewed for the picture", OLD_MS + RECONNECT_MS) { RECONNECTING in DiagnosticLog.text() }
        } finally {
            MonitorService.videoWithholdsFramesForTests = false
        }
        val renewedAt = SystemClock.elapsedRealtime()
        val shownStates = mutableSetOf(MonitorMode.state)
        val deadline = renewedAt + OUTAGE_MS
        while (MonitorMode.state != WatchdogState.INTERRUPTED) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("no outage: ${DiagnosticLog.text()}")
            shownStates += MonitorMode.state
            SystemClock.sleep(POLL_MS)
        }
        val outageAfterMs = SystemClock.elapsedRealtime() - renewedAt
        relay().mediaDelayMs = 0
        waitUntil("the camera is back", BACK_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val log = DiagnosticLog.text()
        Log.i(TAG, "renewal for the picture without sound: outage after $outageAfterMs ms, shown before: $shownStates")
        log.lines().filter { line -> "Watchdog:" in line || "for the picture" in line }
            .forEach { line -> Log.i(TAG, "  $line") }
        assertTrue("ended as an outage: $log", "$RECONNECTED no sound, ended as an outage" in log)
        assertEquals("shown as connected until then: $shownStates", setOf(WatchdogState.CONNECTED), shownStates)
        assertTrue("not sooner than the detection time: $outageAfterMs ms", outageAfterMs >= DETECTION_MS)
        assertFalse("no alarm within the grace period: $log", "-> ALARM" in log || MonitorMode.alarm)
    }

    /**
     * A camera that offers a video track but sends no video from the start, only its sound: what
     * the app does, unchanged by the sound-first rule. Media3 counts the buffered time of a session
     * by its slowest track, so the player never starts to play and no sound is heard: the data
     * flows, so the state is "connected" at first, then the detection time ends it as an outage,
     * every reconnect fails the same way, and the alarm comes after the grace period, as for any
     * loss of the sound. Measured here so that the spec says what is true (13d).
     */
    @Test
    fun aCameraThatSendsNoVideoFromTheStartNeverStartsToPlay() {
        relay().video = false
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        val startedAt = SystemClock.elapsedRealtime()
        val seen = linkedMapOf<String, Long>()
        while (SystemClock.elapsedRealtime() - startedAt < NO_VIDEO_WATCH_MS) {
            DiagnosticLog.verbose = true
            val key = "${MonitorMode.state}${if (MonitorMode.alarm) " alarm" else ""}"
            if (key !in seen) seen[key] = SystemClock.elapsedRealtime() - startedAt
            SystemClock.sleep(POLL_MS)
        }
        val log = DiagnosticLog.text()
        val sound = MonitorMode.levelMeter?.totalBuffers
        Log.i(TAG, "no video from the start: states at ms $seen; sound buffers $sound; played ${"playback state 3" in log}")
        assertFalse("the player never played: $seen, log: $log", "playback state 3" in log)
        val outageAt = checkNotNull(seen[WatchdogState.INTERRUPTED.name]) { "an outage: $seen, log: $log" }
        val alarmAt = checkNotNull(seen["${WatchdogState.ALARM.name} alarm"]) { "an alarm: $seen, log: $log" }
        assertTrue("the alarm after the grace period: $seen", alarmAt - outageAt >= GRACE_MS - 2 * POLL_MS)
    }

    /**
     * A camera at a low frame rate: only the key frames reach the app, one every 2 s. The picture
     * moves in every window, is never told as old, and the player never waits.
     */
    @Test
    fun aCameraWithOneFrameEveryTwoSecondsIsNotToldAsOld() {
        startConnected()
        waitUntil("the screen shows the video", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        val waitsBefore = waits()

        relay().videoKeyFramesOnly = true
        val shown = mutableListOf<Long>()
        repeat(FEW_FRAMES_WINDOWS) {
            val from = MonitorService.shownVideoFrames
            SystemClock.sleep(FEW_FRAMES_WINDOW_MS)
            shown += MonitorService.shownVideoFrames - from
        }
        val log = DiagnosticLog.text()
        Log.i(TAG, "key frames only: frames shown per $FEW_FRAMES_WINDOW_MS ms $shown")
        // 15 frames a second would be 120 in a window; key frames only are about 4.
        assertTrue("the relay thinned the video to its key frames: $shown", shown.all { it <= THINNED_MAX })
        assertTrue("the picture moved in every window: $shown, log: $log", shown.all { it > 0 })
        assertFalse("never told as old: $log", PICTURE_OLD in log || MonitorMode.pictureOld)
        assertEquals("the player did not wait: $log", waitsBefore, waits())
        assertFalse("no outage, no new connection: $log", "-> INTERRUPTED" in log || RECONNECTING in log)
    }

    /** The log after the last line with [marker], or nothing if there is none. */
    private fun after(marker: String): String = DiagnosticLog.text().substringAfterLast(marker, missingDelimiterValue = "")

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

    /** Waits of the player once it played: each is an audible gap. See [playerWaits]. */
    private fun waits(): Int = playerWaits(DiagnosticLog.text())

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

        /** A short detection time, so that a wait of the player would be seen. */
        val QUICK = AppSettings(detectionTimeSeconds = 3, maxReconnectDelaySeconds = 5)

        const val TAG = "VideoRepairE2eTest"
        const val SEQUENCES = 65_536

        /** What Media3 logs when the packet after 65535 is gone. */
        const val LOST_PACKET = "Expected: 0; received: 1."
        const val RENUMBERED = "renumbered from"
        const val AHEAD_OF_THE_WRAP = "ahead of the wrap"
        const val AT_FIRST_PACKET = "at its first packet"
        const val STOOD_STILL = "video stood still"
        const val DECODER_OFF = "video decoder off until the next connection"
        const val RETRIED = "the app is in front again: video decoder tried once more"
        const val PICTURE_OLD = "no new picture on the screen for"
        const val MOVES_AGAIN = "the picture on the screen moves again"
        const val RECONNECTING = "reconnecting for the picture"
        const val RECONNECTED = "reconnected for the picture:"
        const val NO_VIDEO = "and no video arrives at all: no reconnect for the picture"

        /** After the line that no reconnect comes: long enough that one would show. */
        const val AFTER_NO_VIDEO_MS = 10_000L

        /** The detection time of [QUICK]. */
        const val DETECTION_MS = 3_000L

        /** The detection time after a renewal and a slow runner. */
        const val OUTAGE_MS = 20_000L

        /** The watchdog's reconnect after an outage (at most 5 s apart with [QUICK]), and a slow runner. */
        const val BACK_MS = 30_000L

        /** The detection time, the grace period of 30 s and a margin: what the app does in that time. */
        const val NO_VIDEO_WATCH_MS = 45_000L

        /** The grace period of the default settings, which [QUICK] keeps. */
        const val GRACE_MS = 30_000L

        /** PictureRepair.OLD_AFTER, less the time the last frame may have come before the cut. */
        const val OLD_AFTER_MS = 14_000L

        /** 15 s, the video still buffered, and a slow runner. */
        const val OLD_MS = 30_000L

        /** PictureRepair.RECONNECT_AFTER. */
        const val RECONNECT_AFTER_MS = 60_000L

        /** A minute after the picture was told as old, and a slow runner. */
        const val RECONNECT_MS = 75_000L

        /** The longest gap of the sound a renewal may bring, as in VideoAfterHoursE2eTest. */
        const val RENEWAL_GAP_MS = 2_500L

        /** Twice the time after which a picture is told as old. */
        const val FEW_FRAMES_WINDOWS = 4
        const val FEW_FRAMES_WINDOW_MS = 8_000L

        /** Frames in a window with key frames only: about 4 at one every 2 s, with room. */
        const val THINNED_MAX = 12L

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

        /** Less than the 10 s to the second restart. */
        const val STUCK_WATCH_MS = 4_000L
        const val SETTLE_MS = 2_000L
        const val UI_MS = 10_000L
        const val POLL_MS = 100L
        const val LOG_TAIL = 3_000
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
