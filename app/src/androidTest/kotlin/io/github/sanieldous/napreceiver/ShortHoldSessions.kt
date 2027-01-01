package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.PlayerProbe
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule

/**
 * F19 (the detection time): the camera's stream stops for well under a second and then comes on
 * with what it held back, a stall of the network or of the camera that the watchdog must not take
 * for an outage.
 * The 2-hour soak of the big run (run 51234775766, block 2) saw one such hold of 0.7 s become
 * "no sound" (NO_AUDIO) in the background with the screen off, after 39 minutes; this class asks the
 * same question many times in a row instead, so that the normal pull request run answers it.
 *
 * The [TcpRelay] holds the interleaved picture and sound for 0.5 to 0.9 s ([TcpRelay.holdingMedia])
 * and then passes on what came meanwhile. After each hold, for longer than the detection time,
 * the state must stay CONNECTED; within [SOUND_BACK_MS] of the hold's end the player must play
 * and the level meter must count new sound; and the player may not flip between waiting and
 * playing more than [MAX_WAITS_PER_HOLD] times (a few very short waits right after a stall are
 * expected, issue #290). Four sessions are asked: one on the screen, one that went to the
 * background with the screen off (as in the soak), one that began in the background after a short
 * outage, and one in the background whose first sound packet carries a timestamp some seconds
 * after the `rtptime` its PLAY answer announced, because the relay dropped the camera's RTP of
 * those seconds (as in the soak's "no sound" round). That one tells main from the fix of #290.
 *
 * The sessions are in two classes on this base: [ShortHoldE2eTest] has the two background
 * sessions that matter most, with the late timestamp among them, and runs in every pull request;
 * [ShortHoldAllSessionsE2eTest] has the other two and runs in the big run only (e2e/shard-args.sh).
 */
abstract class ShortHoldSessions {

    /** Outermost: a failed tear-down never hides the test's own failure in the report. */
    @get:Rule(order = Int.MIN_VALUE)
    val firstFailure = FirstFailureFirst()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var controller: MediaController? = null

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SettingsStore(context).save(SETTINGS)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, filtering = true)
        MonitorService.backgroundDelayForTestsMs = BACKGROUND_DELAY_MS
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        MonitorService.backgroundDelayForTestsMs = null
        try {
            // The whole log goes to logcat, which the run keeps for each test.
            DiagnosticLog.text().lines().forEach { Log.i(TAG, "log: $it") }
            controller?.let { held -> instrumentation.runOnMainSync { held.release() } }
            instrumentation.runOnMainSync { MonitorMode.set(true) }
            Phone.screenOnAndUnlocked()
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    protected fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        controller = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, MonitorService::class.java))).buildAsync()
        }
    }

    /** Scenario 14: the app in the background with the screen off; the video decoder goes off. */
    protected fun toTheBackground() {
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        Phone.screenOff()
        waitUntil("the video decoder is off in the background", BACKGROUND_MS) { "video decoder switched off" in DiagnosticLog.text() }
        waitUntil("connected in the background", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /** One hold and what the app made of it. */
    protected class Hold(
        val number: Int,
        val lastsMs: Long,
        val outage: Boolean,
        /** From the hold's end until the player played and the level meter counted new sound; -1: not within the watch. */
        val soundBackMs: Long,
        /** The waits of the player from the hold's start to the end of the watch, in ms. */
        val waitsMs: List<Long>,
        val trace: String,
        /**
         * The probe, from the player's own position ([PlayerProbe]), logged only: from the hold's
         * end until the first step of samples after it in which that position moved at least half
         * as fast as the clock (-1: not within the watch), and the longest time it moved slower
         * than that while the controller said the player played.
         */
        val realSoundBackMs: Long = -1,
        val realStillMs: Long = 0,
    ) {
        val failed: Boolean
            get() = outage || soundBackMs !in 0..SOUND_BACK_MS || waitsMs.size > MAX_WAITS_PER_HOLD

        override fun toString() =
            "hold $number ($lastsMs ms, outage $outage, sound back after ${soundBackMs} ms, ${waitsMs.size} waits $waitsMs ms; " +
                "probe: player's position moves again after $realSoundBackMs ms, stood still at most $realStillMs ms while playing)"
    }

    /** What the player says through the media session, as the card sees it. */
    private class Sample(val text: String, val playing: Boolean, val realPositionMs: Long?)

    /**
     * [HOLDS] holds, each followed by a watch of more than the detection time, in a session that
     * plays. The holds go on after one failed, so that the result says how often. [settled]: the
     * caller let the session play for [SETTLE_MS] already.
     */
    protected fun holds(where: String, settled: Boolean = false): List<Hold> {
        if (!settled) settle()
        return (1..HOLDS).map { number -> hold(number, HOLD_MS[(number - 1) % HOLD_MS.size], where) }
    }

    /** The session plays and has played for a while, as the session of the soak had. */
    protected fun settle() = SystemClock.sleep(SETTLE_MS)

    /**
     * What the player holds of the sound that arrived and is not played yet, in ms ([LiveLag], from
     * the player's own position; in a release build from the controller's estimate, which reads
     * no more than that).
     */
    protected fun heldMs(): Long = LiveLag(relay()).use { lag ->
        lag.measureMs().also {
            val source = if (lag.fromPlayer) "player" else "level tap or controller (see the LiveLag line)"
            Log.i(TAG, "held before a hold: $source $it ms, controller ${lag.measureControllerMs()} ms")
        }
    }

    /** One hold of [lastsMs] in a session that plays, followed by a watch of more than the detection time. */
    protected fun hold(number: Int, lastsMs: Long, where: String): Hold {
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        waitUntil("connected before hold $number", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val interruptionsBefore = interruptionLines()
        val trace = StringBuilder()
        val waits = WaitSpan.begin()
        val begunAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "$where: hold $number of $lastsMs ms")
        relay().holdingMedia = true
        var outage = false
        var endedAt = -1L
        var buffersAtEnd = 0
        var soundBackMs = -1L
        // The probe: the player's own position between two samples.
        var lastReal: Pair<Long, Long>? = null
        var realSoundBackMs = -1L
        var stillSinceMs = -1L
        var realStillMs = 0L
        while (SystemClock.elapsedRealtime() - begunAt < lastsMs + WATCH_MS) {
            val now = SystemClock.elapsedRealtime()
            val since = now - begunAt
            if (endedAt < 0 && since >= lastsMs) {
                relay().holdingMedia = false
                endedAt = now
                buffersAtEnd = meter.totalBuffers
            }
            val sample = sample(since)
            trace.append(sample.text).append('\n')
            if (endedAt >= 0 && soundBackMs < 0 && sample.playing && meter.totalBuffers > buffersAtEnd) {
                soundBackMs = SystemClock.elapsedRealtime() - endedAt
            }
            val real = sample.realPositionMs
            val previous = lastReal
            if (real != null && previous != null) {
                val moved = real - previous.second
                val passed = now - previous.first
                val moving = moved * 2 >= passed
                if (endedAt >= 0 && realSoundBackMs < 0 && moving && previous.first >= endedAt) realSoundBackMs = now - endedAt
                if (!moving && sample.playing) {
                    if (stillSinceMs < 0) stillSinceMs = previous.first
                    realStillMs = maxOf(realStillMs, now - stillSinceMs)
                } else {
                    stillSinceMs = -1
                }
            }
            if (real != null) lastReal = now to real
            if (MonitorMode.state != WatchdogState.CONNECTED) outage = true
            SystemClock.sleep(POLL_MS)
        }
        relay().holdingMedia = false
        if (interruptionLines() > interruptionsBefore) outage = true
        val hold = Hold(number, lastsMs, outage, soundBackMs, waits.waitsMs(), trace.toString(), realSoundBackMs, realStillMs)
        Log.i(TAG, "$where: $hold\n$trace")
        return hold
    }

    /** What the player holds right now, as the controller and the level meter see it (EarDelayProbeTest of the big run). */
    protected fun playerNow(): String =
        sample(0).text.removePrefix("0 ms: ") + ", sound buffers of the session ${MonitorMode.levelMeter?.sessionBuffers}, " +
            "first sound buffer at ${MonitorMode.levelMeter?.firstBufferAtMs} ms"

    private fun sample(sinceMs: Long): Sample {
        val held = checkNotNull(controller)
        val value = AtomicReference<Sample>()
        instrumentation.runOnMainSync {
            value.set(
                Sample(
                    "$sinceMs ms: state ${held.playbackState}, playing ${held.isPlaying}, position ${held.currentPosition}, " +
                        "buffered ${held.bufferedPosition} (${held.totalBufferedDuration} ms ahead), watchdog ${MonitorMode.state}, " +
                        "sound buffers ${MonitorMode.levelMeter?.totalBuffers}, probe: player's position ${PlayerProbe.positionMs()}",
                    held.isPlaying,
                    PlayerProbe.positionMs(),
                ),
            )
        }
        return value.get()
    }

    protected fun assertNoOutage(holds: List<Hold>) {
        val failed = holds.filter { it.failed }
        assertTrue(
            "${failed.size} of ${holds.size} short holds ended in an outage, without sound within $SOUND_BACK_MS ms, " +
                "or with more than $MAX_WAITS_PER_HOLD waits: " + failed.joinToString() +
                (failed.firstOrNull()?.let { "\nplayer during hold ${it.number}:\n${it.trace}" } ?: "") +
                "\n" + DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
            failed.isEmpty(),
        )
    }

    protected fun relay(): TcpRelay = checkNotNull(relay)

    private fun interruptionLines(): Int = DiagnosticLog.text().lines().count { "-> INTERRUPTED" in it }

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(POLL_MS)
        }
        return condition()
    }

    protected fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        if (!waitFor(timeoutMs, condition)) {
            throw AssertionError(
                "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}\n" +
                    DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
            )
        }
    }

    private fun <T> onMain(ask: () -> Future<T>): T {
        val future = AtomicReference<Future<T>>()
        instrumentation.runOnMainSync { future.set(ask()) }
        return future.get().get(CONTROLLER_S, TimeUnit.SECONDS)
    }

    protected companion object {
        const val TAG = "ShortHoldE2eTest"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** T3: the shortest detection time, the grace period of the defaults, as in the soak; the detailed log. */
        val SETTINGS = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 30, maxReconnectDelaySeconds = 5, diagnosticLog = true)
        const val DETECTION_MS = 3_000L

        /** The holds, in turn: all far below the detection time. */
        val HOLD_MS = longArrayOf(500, 700, 900, 600, 800)
        const val HOLDS = 6

        /** After a hold: the detection time, a tick of the watchdog and the margin of a slow runner. */
        const val WATCH_MS = DETECTION_MS + 2_000L

        /** The camera sends nothing for this long into the new session, about as long as in the soak (6.3 s). */
        const val LATE_MEDIA_MS = 6_000L
        const val SETTLE_MS = 5_000L
        const val BACKGROUND_DELAY_MS = 2_000L
        const val BACKGROUND_MS = 20_000L
        const val CONNECT_MS = 30_000L
        const val RECONNECT_MS = 60_000L
        const val SLOW_MARGIN_MS = 15_000L
        /** After a hold's end the sound plays again within this; #291 measured at most 161 ms. */
        const val SOUND_BACK_MS = 1_000L

        /**
         * Right after a stall the player may flip between waiting and playing a few times, each a
         * wait of about 10 ms, until the sound output holds as much as the network's jitter
         * (issue #290); a flurry without end would show here.
         */
        const val MAX_WAITS_PER_HOLD = 20
        const val POLL_MS = 100L
        const val CONTROLLER_S = 10L
        const val LOG_LINES = 80
    }
}
