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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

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
 * The pull request runs the two background sessions that matter most, with the late timestamp
 * among them; the instrumentation argument `shortHoldSessions=all` adds the other two (big run).
 */
@RunWith(AndroidJUnit4::class)
class ShortHoldE2eTest {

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

    /** On the screen, with the picture: short holds are no outage. Big run only. */
    @Test
    fun shortHoldsOnTheScreenAreNoOutage() {
        assumeAllSessions()
        startConnected()
        assertNoOutage(holds("on the screen"))
    }

    /** In the background with the screen off, as in the soak: the session went there from the front. */
    @Test
    fun shortHoldsInTheBackgroundAreNoOutage() {
        startConnected()
        toTheBackground()
        assertNoOutage(holds("in the background"))
    }

    /** A session that began in the background, after a short outage with the camera away. Big run only. */
    @Test
    fun shortHoldsInASessionBegunInTheBackgroundAreNoOutage() {
        assumeAllSessions()
        startConnected()
        toTheBackground()
        relay().cut()
        waitUntil("the outage is seen", DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        relay().pass()
        waitUntil("back in a session of the background", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertNoOutage(holds("in a session begun in the background"))
    }

    /**
     * The session of the soak: the camera answered but its RTP was dropped for a while (the soak's
     * "no sound" round), so the first sound packet of the session that brought the sound back
     * carried a timestamp some seconds after the `rtptime` its PLAY answer announced (`RTP-Info`),
     * in the background with the screen off. Media3's video reader counts from its own first
     * packet, so the picture's times lag the sound's by those seconds (issue #290).
     */
    @Test
    fun shortHoldsInASessionWhoseMediaBeganLateAreNoOutage() {
        startConnected()
        toTheBackground()
        relay().media = false
        waitUntil("the outage is seen", DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        val opened = relay().openedConnections.get()
        waitUntil("a new session opens while the camera sends nothing", RECONNECT_MS) { relay().openedConnections.get() > opened }
        SystemClock.sleep(LATE_MEDIA_MS)
        relay().media = true
        waitUntil("back with the sound", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertNoOutage(holds("in a session whose first sound came with a late timestamp"))
    }

    private fun assumeAllSessions() {
        assumeTrue(
            "this session runs in the big run only (instrumentation argument $SESSIONS_ARGUMENT=all)",
            InstrumentationRegistry.getArguments().getString(SESSIONS_ARGUMENT) == ALL_SESSIONS,
        )
    }

    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        controller = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, MonitorService::class.java))).buildAsync()
        }
    }

    /** Scenario 14: the app in the background with the screen off; the video decoder goes off. */
    private fun toTheBackground() {
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        Phone.screenOff()
        waitUntil("the video decoder is off in the background", BACKGROUND_MS) { "video decoder switched off" in DiagnosticLog.text() }
        waitUntil("connected in the background", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /** One hold and what the app made of it. */
    private class Hold(
        val number: Int,
        val lastsMs: Long,
        val outage: Boolean,
        /** From the hold's end until the player played and the level meter counted new sound; -1: not within the watch. */
        val soundBackMs: Long,
        /** The waits of the player from the hold's start to the end of the watch, in ms. */
        val waitsMs: List<Long>,
        val trace: String,
    ) {
        val failed: Boolean
            get() = outage || soundBackMs !in 0..SOUND_BACK_MS || waitsMs.size > MAX_WAITS_PER_HOLD

        override fun toString() =
            "hold $number ($lastsMs ms, outage $outage, sound back after ${soundBackMs} ms, ${waitsMs.size} waits $waitsMs ms)"
    }

    /** What the player says through the media session, as the card sees it. */
    private class Sample(val text: String, val playing: Boolean)

    /**
     * [HOLDS] holds, each followed by a watch of more than the detection time, in a session that
     * plays. The holds go on after one failed, so that the result says how often.
     */
    private fun holds(where: String): List<Hold> {
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        // Settled: the session plays and has played for a while, as the session of the soak had.
        SystemClock.sleep(SETTLE_MS)
        return (1..HOLDS).map { number ->
            waitUntil("connected before hold $number", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
            val lastsMs = HOLD_MS[(number - 1) % HOLD_MS.size]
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
                if (MonitorMode.state != WatchdogState.CONNECTED) outage = true
                SystemClock.sleep(POLL_MS)
            }
            relay().holdingMedia = false
            if (interruptionLines() > interruptionsBefore) outage = true
            val hold = Hold(number, lastsMs, outage, soundBackMs, waits.waitsMs(), trace.toString())
            Log.i(TAG, "$where: $hold\n$trace")
            hold
        }
    }

    private fun sample(sinceMs: Long): Sample {
        val held = checkNotNull(controller)
        val value = AtomicReference<Sample>()
        instrumentation.runOnMainSync {
            value.set(
                Sample(
                    "$sinceMs ms: state ${held.playbackState}, playing ${held.isPlaying}, position ${held.currentPosition}, " +
                        "buffered ${held.bufferedPosition} (${held.totalBufferedDuration} ms ahead), watchdog ${MonitorMode.state}, " +
                        "sound buffers ${MonitorMode.levelMeter?.totalBuffers}",
                    held.isPlaying,
                ),
            )
        }
        return value.get()
    }

    private fun assertNoOutage(holds: List<Hold>) {
        val failed = holds.filter { it.failed }
        assertTrue(
            "${failed.size} of ${holds.size} holds of 0.5 to 0.9 s ended in an outage, without sound within $SOUND_BACK_MS ms, " +
                "or with more than $MAX_WAITS_PER_HOLD waits: " + failed.joinToString() +
                (failed.firstOrNull()?.let { "\nplayer during hold ${it.number}:\n${it.trace}" } ?: "") +
                "\n" + DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
            failed.isEmpty(),
        )
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun interruptionLines(): Int = DiagnosticLog.text().lines().count { "-> INTERRUPTED" in it }

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(POLL_MS)
        }
        return condition()
    }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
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

    private companion object {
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

        const val SESSIONS_ARGUMENT = "shortHoldSessions"
        const val ALL_SESSIONS = "all"
        const val POLL_MS = 100L
        const val CONTROLLER_S = 10L
        const val LOG_LINES = 80
    }
}
