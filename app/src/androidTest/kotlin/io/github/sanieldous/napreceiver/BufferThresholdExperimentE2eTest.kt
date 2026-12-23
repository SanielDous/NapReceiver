package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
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
import java.util.Random
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * EXPERIMENT for issue #290, not to merge. It measures and asserts nothing about the app; each
 * test writes one line "RESULT|..." to logcat.
 *
 * (b) The start threshold (`bufferForPlaybackMs`, 250 ms today) against 0, with the threshold
 * after a rebuffer at 0 (option 1): a camera with H.264 and G.711 as usual, one that offers a
 * picture but sends none (#179), and one with H.265 in an open GOP, whose key frames are CRA
 * pictures (#280). Measured: when the first sound came, when the player played, when the app
 * said "connected" and how much sound there was then, and how often the sound ran dry and the
 * player waited in the first seconds after it began to play (a stutter at the start, N8).
 *
 * (c) A poor link: holds of 1 to 3 s in a loop with 5 % of the RTP packets lost, with the
 * threshold after a rebuffer at 500 ms (before) and at 0 (option 1). Measured: how often the
 * player waited, the longest gap in the decoded sound, how long the sound took to come back
 * after each hold ended, and the outages.
 */
@RunWith(AndroidJUnit4::class)
class BufferThresholdExperimentE2eTest {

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
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        MonitorService.backgroundDelayForTestsMs = null
        try {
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
        MonitorService.bufferDurationsForTestsMs = null
    }

    // (b) The start threshold.

    @Test fun startH264WithThreshold250() = start("h264", "cam", START_250, video = true)

    @Test fun startH264WithThreshold0() = start("h264", "cam", START_0, video = true)

    @Test fun startWithoutVideoWithThreshold250() = start("no-video", "cam", START_250, video = false)

    @Test fun startWithoutVideoWithThreshold0() = start("no-video", "cam", START_0, video = false)

    @Test fun startH265CraWithThreshold250() = start("h265-cra", "format-h265", START_250, video = true)

    @Test fun startH265CraWithThreshold0() = start("h265-cra", "format-h265", START_0, video = true)

    // (c) A poor link.

    @Test fun poorLinkAfterRebuffer500() = poorLink(AFTER_REBUFFER_500)

    @Test fun poorLinkAfterRebuffer0() = poorLink(START_250)

    private fun start(camera: String, path: String, thresholds: IntArray, video: Boolean) {
        MonitorService.bufferDurationsForTestsMs = thresholds
        relay().video = video
        val url = relay().route(cameraUrl).replace("/cam", "/$path")
        val startedAt = SystemClock.elapsedRealtime()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, url, ""))
        var firstSoundMs = -1L
        var playingMs = -1L
        var connectedMs = -1L
        var soundAtConnected = -1
        var playedBeforeConnected = false
        // From the first play on: how often the sound ran dry and the player waited.
        while (SystemClock.elapsedRealtime() - startedAt < START_WATCH_MS) {
            val since = SystemClock.elapsedRealtime() - startedAt
            val sound = MonitorMode.levelMeter?.totalBuffers ?: 0
            if (firstSoundMs < 0 && sound > 0) firstSoundMs = since
            val log = DiagnosticLog.text()
            if (playingMs < 0 && "playback state 3" in log) playingMs = since
            if (connectedMs < 0 && MonitorMode.state == WatchdogState.CONNECTED) {
                connectedMs = since
                soundAtConnected = sound
                playedBeforeConnected = playingMs >= 0
            }
            if (MonitorMode.noticeStartFailed) break
            if (playingMs >= 0 && since - playingMs >= AFTER_PLAY_MS) break
            SystemClock.sleep(START_POLL_MS)
        }
        val log = DiagnosticLog.text().lines()
        val firstPlay = log.indexOfFirst { "playback state 3" in it }
        val afterPlay = if (firstPlay < 0) emptyList() else log.drop(firstPlay)
        val dry = afterPlay.count { "sound output ran dry" in it }
        val waits = afterPlay.count { "playback state 2" in it }
        val notReady = afterPlay.count { "audio renderer not ready" in it }
        result(
            "start", "camera=$camera", "thresholds=${thresholds.joinToString("/")}",
            "firstSoundMs=$firstSoundMs", "playingMs=$playingMs", "connectedMs=$connectedMs",
            "soundBuffersAtConnected=$soundAtConnected", "playedBeforeConnected=$playedBeforeConnected",
            "dryAfterPlay=$dry", "waitsAfterPlay=$waits", "audioNotReadyAfterPlay=$notReady",
            "startFailed=${MonitorMode.noticeStartFailed}", "notice=${MonitorMode.notice}",
            "lostVideoFrames=${relay().withheldFrames.get()}",
        )
    }

    private fun poorLink(thresholds: IntArray) {
        MonitorService.bufferDurationsForTestsMs = thresholds
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        controller = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, MonitorService::class.java))).buildAsync()
        }
        // The night: in the background with the screen off.
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        Phone.screenOff()
        waitUntil("the video decoder is off in the background", BACKGROUND_MS) { "video decoder switched off" in DiagnosticLog.text() }
        waitUntil("connected in the background", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        SystemClock.sleep(SETTLE_MS)
        val meter = checkNotNull(MonitorMode.levelMeter)
        val logBefore = DiagnosticLog.text().lines().size
        relay().lossPercent = LOSS_PERCENT
        val random = Random(SEED)
        val waits = AtomicInteger()
        instrumentation.runOnMainSync {
            checkNotNull(controller).addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_BUFFERING) waits.incrementAndGet()
                }
            })
        }
        val begunAt = SystemClock.elapsedRealtime()
        var lastSound = meter.totalBuffers
        var lastSoundAt = begunAt
        var longestGapMs = 0L
        val holdsMs = mutableListOf<Long>()
        val backAfterMs = mutableListOf<Long>()
        var notConnectedMs = 0L
        while (SystemClock.elapsedRealtime() - begunAt < LOOP_MS) {
            val holdMs = HOLD_MIN_MS + random.nextInt(HOLD_SPREAD_MS + 1)
            val passMs = PASS_MIN_MS + random.nextInt(PASS_SPREAD_MS + 1)
            holdsMs += holdMs.toLong()
            relay().holdingMedia = true
            val holdAt = SystemClock.elapsedRealtime()
            var endedAt = -1L
            var backAt = -1L
            while (SystemClock.elapsedRealtime() - holdAt < holdMs + passMs) {
                val now = SystemClock.elapsedRealtime()
                if (endedAt < 0 && now - holdAt >= holdMs) {
                    relay().holdingMedia = false
                    endedAt = now
                }
                val sound = meter.totalBuffers
                if (sound != lastSound) {
                    longestGapMs = maxOf(longestGapMs, now - lastSoundAt)
                    lastSound = sound
                    lastSoundAt = now
                    if (endedAt >= 0 && backAt < 0) backAt = now
                }
                if (MonitorMode.state != WatchdogState.CONNECTED) notConnectedMs += LOOP_POLL_MS
                SystemClock.sleep(LOOP_POLL_MS)
            }
            relay().holdingMedia = false
            backAfterMs += if (backAt < 0) -1L else backAt - endedAt
        }
        relay().lossPercent = 0
        longestGapMs = maxOf(longestGapMs, SystemClock.elapsedRealtime() - lastSoundAt)
        val log = DiagnosticLog.text().lines().drop(logBefore)
        val sorted = backAfterMs.filter { it >= 0 }.sorted()
        result(
            "poorlink", "thresholds=${thresholds.joinToString("/")}", "lossPercent=$LOSS_PERCENT",
            "holds=${holdsMs.size}", "holdsMs=${holdsMs.joinToString(",")}",
            "playerWaits=${waits.get()}", "longestSoundGapMs=$longestGapMs",
            "soundBackAfterHoldMs=${backAfterMs.joinToString(",")}",
            "soundBackMedianMs=${sorted.getOrElse(sorted.size / 2) { -1L }}", "soundBackMaxMs=${sorted.lastOrNull() ?: -1L}",
            "soundNeverBack=${backAfterMs.count { it < 0 }}",
            "outages=${log.count { "-> INTERRUPTED" in it }}", "alarms=${log.count { "-> ALARM" in it }}",
            "notConnectedMs=$notConnectedMs", "dry=${log.count { "sound output ran dry" in it }}",
            "lostPackets=${relay().lostPackets.get()}",
        )
    }

    private fun result(vararg fields: String) = Log.i(TAG, "RESULT|" + fields.joinToString("|"))

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(START_POLL_MS)
        }
        if (!condition()) {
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
        const val TAG = "BufferThresholdExperiment"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** The defaults of detection time and grace period; the detailed log. */
        val SETTINGS = AppSettings(detectionTimeSeconds = 5, gracePeriodSeconds = 30, maxReconnectDelaySeconds = 5, diagnosticLog = true)

        /** minBuffer, maxBuffer, start threshold, threshold after a rebuffer. */
        val START_250 = intArrayOf(1_000, 3_000, 250, 0)
        val START_0 = intArrayOf(1_000, 3_000, 0, 0)
        val AFTER_REBUFFER_500 = intArrayOf(1_000, 3_000, 250, 500)

        const val START_WATCH_MS = 28_000L
        const val AFTER_PLAY_MS = 15_000L
        const val START_POLL_MS = 20L

        const val LOSS_PERCENT = 5
        const val SEED = 290L
        const val LOOP_MS = 120_000L
        const val LOOP_POLL_MS = 20L
        const val HOLD_MIN_MS = 1_000
        const val HOLD_SPREAD_MS = 2_000
        const val PASS_MIN_MS = 3_000
        const val PASS_SPREAD_MS = 3_000

        const val SETTLE_MS = 5_000L
        const val BACKGROUND_DELAY_MS = 2_000L
        const val BACKGROUND_MS = 20_000L
        const val CONNECT_MS = 30_000L
        const val RECONNECT_MS = 60_000L
        const val CONTROLLER_S = 10L
        const val LOG_LINES = 80
    }
}
