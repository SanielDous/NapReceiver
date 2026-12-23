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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * N8, F19: the camera's stream stops for well under a second and then comes on with what it held
 * back, a stall of the network or of the camera that the watchdog must not take for an outage.
 * The 2-hour soak of the big run (run 51234775766, block 2) saw one such hold of 0.7 s become
 * "no sound" (NO_AUDIO) in the background with the screen off, after 39 minutes; this class asks the
 * same question many times in a row instead, so that the normal pull request run answers it.
 *
 * The [TcpRelay] holds the interleaved picture and sound for 0.5 to 0.9 s ([TcpRelay.holdingMedia])
 * and then passes on what came meanwhile. After each hold, for longer than the detection time,
 * the state must stay CONNECTED and the sound must come again. Four sessions are asked: one on the
 * screen, one that went to the background with the screen off (as in the soak), one that began in
 * the background after a short outage, and one that began in the background some seconds after its
 * PLAY because the camera sent nothing for a while (as the session of the soak did).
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

    /** On the screen, with the picture: short holds are no outage. */
    @Test
    fun shortHoldsOnTheScreenAreNoOutage() {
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

    /** A session that began in the background, after a short outage with the camera away. */
    @Test
    fun shortHoldsInASessionBegunInTheBackgroundAreNoOutage() {
        startConnected()
        toTheBackground()
        relay().cut()
        waitUntil("the outage is seen", DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        relay().pass()
        waitUntil("back in a session of the background", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertNoOutage(holds("in a session begun in the background"))
    }

    /**
     * The session of the soak: the camera answered but sent nothing for a while (its "no sound"
     * round), so the session that brought the sound back got its first packets some seconds after
     * the PLAY that announced them (`RTP-Info`), in the background with the screen off.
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
        assertNoOutage(holds("in a session whose media began late"))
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
    private class Hold(val number: Int, val lastsMs: Long, val outage: Boolean, val soundBack: Boolean, val trace: String)

    /**
     * [HOLDS] holds, each followed by a watch of more than the detection time, in a session that
     * plays. The holds go on after one became an outage, so that the result says how often.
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
            val begunAt = SystemClock.elapsedRealtime()
            Log.i(TAG, "$where: hold $number of $lastsMs ms")
            relay().holdingMedia = true
            var outage = false
            while (SystemClock.elapsedRealtime() - begunAt < lastsMs + WATCH_MS) {
                val since = SystemClock.elapsedRealtime() - begunAt
                if (relay().holdingMedia && since >= lastsMs) relay().holdingMedia = false
                trace.append(sample(since)).append('\n')
                if (MonitorMode.state != WatchdogState.CONNECTED) outage = true
                SystemClock.sleep(POLL_MS)
            }
            relay().holdingMedia = false
            if (interruptionLines() > interruptionsBefore) outage = true
            val buffers = meter.totalBuffers
            val soundBack = waitFor(SOUND_BACK_MS) { meter.totalBuffers > buffers + SOUND_BUFFERS }
            Log.i(TAG, "$where: hold $number of $lastsMs ms: outage $outage, sound back $soundBack\n$trace")
            Hold(number, lastsMs, outage, soundBack, trace.toString())
        }
    }

    /** What the player says through the media session, as the card sees it. */
    private fun sample(sinceMs: Long): String {
        val held = checkNotNull(controller)
        val value = AtomicReference<String>()
        instrumentation.runOnMainSync {
            value.set(
                "$sinceMs ms: state ${held.playbackState}, playing ${held.isPlaying}, position ${held.currentPosition}, " +
                    "buffered ${held.bufferedPosition} (${held.totalBufferedDuration} ms ahead), watchdog ${MonitorMode.state}, " +
                    "sound buffers ${MonitorMode.levelMeter?.totalBuffers}",
            )
        }
        return value.get()
    }

    private fun assertNoOutage(holds: List<Hold>) {
        val failed = holds.filter { it.outage || !it.soundBack }
        assertTrue(
            "${failed.size} of ${holds.size} holds of 0.5 to 0.9 s ended in an outage or without sound: " +
                failed.joinToString { "hold ${it.number} (${it.lastsMs} ms, outage ${it.outage}, sound back ${it.soundBack})" } +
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
        const val SOUND_BACK_MS = 10_000L
        const val SOUND_BUFFERS = 10
        const val POLL_MS = 100L
        const val CONTROLLER_S = 10L
        const val LOG_LINES = 80
    }
}
