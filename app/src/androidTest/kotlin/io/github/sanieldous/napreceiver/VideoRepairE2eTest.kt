package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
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
 * the numbers are renumbered ahead of the wrap and nothing is lost. A decoder that gives no frame
 * on the screen gets a new one after 6 s, the player never waits for it, and the picture moves
 * again once frames come.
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
                MonitorService.rtpWrapGuardOffForTests = false
                MonitorService.videoWithholdsFramesForTests = false
                DiagnosticLog.verbose = false
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** The positive control: the relay brings the wrap, and Media3 alone loses a packet there. */
    @Test
    fun withoutTheGuardMedia3LosesThePacketAfterTheWrap() {
        MonitorService.rtpWrapGuardOffForTests = true
        relay().wrapSoon = true
        startConnected()
        waitUntil("Media3 misses the packet numbered 0", WRAP_MS) { LOST_PACKET in DiagnosticLog.text() }
        assertFalse("nothing was renumbered: ${DiagnosticLog.text()}", RENUMBERED in DiagnosticLog.text())
    }

    /**
     * With the guard, as the app runs, each channel is renumbered once ahead of the wrap: no
     * packet is missed, the sound plays on without a wait, and the picture does not stand still.
     */
    @Test
    fun theGuardRenumbersAheadOfTheWrapAndNothingIsLost() {
        relay().wrapSoon = true
        startConnected()
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        waitUntil("picture and sound are renumbered", WRAP_MS) {
            Regex("RTP channel (\\d+) $RENUMBERED").findAll(DiagnosticLog.text()).map { it.groupValues[1] }.toSet().size >= 2
        }
        val meter = checkNotNull(MonitorMode.levelMeter)
        val buffersBefore = meter.totalBuffers
        val waitsBefore = waits()
        // Past the point where the camera's numbers wrap, for the sound too (about six packets a second).
        SystemClock.sleep(PAST_WRAP_MS)
        val log = DiagnosticLog.text()
        assertFalse("no packet missed: $log", LOST_PACKET in log || "Dropping packet" in log)
        assertFalse("the picture never stood still: $log", STOOD_STILL in log)
        assertEquals("the player did not wait: $log", waitsBefore, waits())
        assertTrue("the sound went on", meter.totalBuffers != buffersBefore)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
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
        val meter = checkNotNull(MonitorMode.levelMeter)
        val waitsBefore = waits()
        val buffersBefore = meter.totalBuffers

        MonitorService.videoWithholdsFramesForTests = true
        try {
            waitUntil("the decoder is restarted", RESTART_MS) { "$STOOD_STILL on the screen" in DiagnosticLog.text() }
            assertTrue(DiagnosticLog.text(), "video decoder restarted, from the next key frame (restart 1)" in DiagnosticLog.text())
            // The new decoder is stuck as well; the sound must not notice.
            SystemClock.sleep(STUCK_WATCH_MS)
            assertEquals("the player did not wait for the video: ${DiagnosticLog.text()}", waitsBefore, waits())
            assertTrue("the sound went on", meter.totalBuffers != buffersBefore)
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

    private fun relay(): TcpRelay = checkNotNull(relay)

    /** Starts monitoring with the detailed log, which has the waits of the player. */
    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        // After the start, which sets the log as the settings say.
        DiagnosticLog.verbose = true
    }

    /** Waits of the player once it played: each is an audible gap. */
    private fun waits(): Int = Regex("playback state 2").findAll(DiagnosticLog.text()).count()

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

        /** What Media3 logs when the packet after 65535 is gone. */
        const val LOST_PACKET = "Expected: 0; received: 1"
        const val RENUMBERED = "renumbered from"
        const val STOOD_STILL = "video stood still"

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
