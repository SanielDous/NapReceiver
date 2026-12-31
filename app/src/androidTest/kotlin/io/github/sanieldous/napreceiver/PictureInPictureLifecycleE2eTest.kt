package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.view.LeaveHint
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F8a, issue #242, without a real window: in the small window of picture-in-picture the activity is
 * paused but started, as Android documents it. That state is what these tests make, the same way on
 * every emulator: ActivityScenario puts a transparent activity above the app (started, not
 * resumed). Then the app counts as in front past the delay of the change to the background (F10):
 * no change of stream, the sound and the picture go on, no hint (F9a), no picture in the
 * notification (F11a). Back in front nothing connects anew and no new decoder starts. Stopped, as
 * when the window is closed, the usual way follows: nothing within the delay, then the background
 * stream, the sound goes on, the hint comes, no alarm. Against the test camera of
 * `e2e/start-camera.sh` behind a [TcpRelay], which counts the connections.
 */
@RunWith(AndroidJUnit4::class)
class PictureInPictureLifecycleE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL

    /** The same tone as AAC, without a picture: the path "aac" of e2e/mediamtx.yml, as a background stream of its own. */
    private val aacUrl: String = cameraUrl.substringBeforeLast('/') + "/aac"
    private val hints = CopyOnWriteArrayList<LeaveHint>()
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
        // The setting is off (on by default since issue #267): with it on, Android could open the
        // real window when the transparent activity comes in front, and this test is about the
        // state, the same everywhere.
        SettingsStore(context).save(QUICK)
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        MonitorService.backgroundDelayForTestsMs = BACKGROUND_DELAY_MS
        MonitorService.pictureIntervalForTestsMs = PICTURE_INTERVAL_MS
        MonitorService.screenLockedForTests = false
        instrumentation.runOnMainSync {
            LeaveNotice.lastShownMs = null
            LeaveNotice.forTests = { hints.add(it) }
        }
        MonitorMode.notice = ""
        DiagnosticLog.clear()
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                // Stopped behind another activity, the activity takes ActivityScenario its whole
                // wait of 45 s to close; in front again, it closes at once.
                runCatching { scenario?.moveToState(Lifecycle.State.RESUMED) }
                scenario?.close()
                instrumentation.runOnMainSync {
                    LeaveNotice.forTests = null
                    LeaveNotice.lastShownMs = null
                }
                MonitorService.backgroundDelayForTestsMs = null
                MonitorService.pictureIntervalForTestsMs = null
                MonitorService.screenLockedForTests = null
                Cleanup.clearStores(context)
                MonitorMode.notice = ""
                DiagnosticLog.verbose = false
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** With a background stream of its own (F2): stopped, the app changes to it after the delay. */
    @Test
    fun aPausedAppStaysInFrontAndAStoppedOneChangesToTheBackgroundStream() {
        pausedThenStopped(
            background = relay().route(aacUrl),
            audioOnly = false,
            change = "mode change, reconnecting to background stream",
        )
    }

    /**
     * The same with "audio only in the background" (F10b) and one address: stopped, the app asks
     * the camera for the sound alone after the delay.
     */
    @Test
    fun aPausedAppStaysInFrontAndAStoppedOneAsksForTheSoundAlone() {
        pausedThenStopped(
            background = "",
            audioOnly = true,
            change = "mode change, reconnecting to main stream (audio only)",
        )
    }

    private fun pausedThenStopped(background: String, audioOnly: Boolean, change: String) {
        ContextCompat.startForegroundService(
            context,
            MonitorService.startIntent(context, relay().route(cameraUrl), background, audioOnlyInBackground = audioOnly),
        )
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the picture is on the screen", UI_MS) { FIRST_FRAME_ON_SCREEN in DiagnosticLog.text() }
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs in TONE_LEVEL_DBFS }

        MediaCard(instrumentation).use { card ->
            val connections = relay().openedConnections.get()
            val decoders = firstFrames()
            val buffers = meter.totalBuffers
            val frames = MonitorService.shownVideoFrames
            val sound = SoundWatch(meter, relay())

            // Paused, as in the small window, for longer than the delay of the change to the background.
            scenario().moveToState(Lifecycle.State.STARTED)
            holdsFor("the app stays in front while paused", BACKGROUND_DELAY_MS + PAST_DELAY_MS) {
                sound.check("paused")
                MonitorMode.foreground && MonitorMode.state == WatchdogState.CONNECTED && !MonitorMode.alarm
            }
            val paused = DiagnosticLog.text()
            assertFalse("no change of stream while paused: $paused", "mode change" in paused)
            assertFalse("the decoder stays on while paused: $paused", DECODER_OFF in paused)
            assertEquals("no new connection while paused", connections, relay().openedConnections.get())
            assertEquals("no new decoder while paused", decoders, firstFrames())
            assertTrue("the sound goes on while paused", meter.totalBuffers > buffers)
            waitUntil("the tone still arrives while paused", UI_MS) { meter.probeDbfs in TONE_LEVEL_DBFS }
            assertTrue("the picture goes on while paused", MonitorService.shownVideoFrames > frames + MIN_FRAMES)
            assertEquals("no hint while paused", emptyList<LeaveHint>(), hints.toList())
            assertNull("no picture in the notification while paused", card.artwork)

            // In front again: nothing connects anew, no new decoder.
            scenario().moveToState(Lifecycle.State.RESUMED)
            holdsFor("the sound goes on back in front", SETTLE_MS) {
                sound.check("back in front")
                true
            }
            sound.assertNeverRanDry("paused and back in front")
            assertEquals("no new connection back in front", connections, relay().openedConnections.get())
            assertEquals("no new decoder back in front: ${DiagnosticLog.text()}", decoders, firstFrames())
            assertFalse("no change of stream back in front", "mode change" in DiagnosticLog.text())
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

            // Stopped, as when the small window is closed: the hint, and after the delay the background.
            DiagnosticLog.clear()
            val stoppedAt = SystemClock.elapsedRealtime()
            scenario().moveToState(Lifecycle.State.CREATED)
            waitUntil("the hint", UI_MS) { hints.isNotEmpty() }
            assertEquals(listOf(LeaveHint.SOUND_PLAYS), hints.toList())
            val quietUntil = stoppedAt + BACKGROUND_DELAY_MS - DELAY_SLACK_MS
            while (SystemClock.elapsedRealtime() < quietUntil) {
                assertFalse("nothing changes within the delay: ${DiagnosticLog.text()}", "mode change" in DiagnosticLog.text())
                SystemClock.sleep(POLL_MS)
            }
            waitUntil("the change to the background: $change", MODE_CHANGE_MS) {
                change in DiagnosticLog.text() && MonitorMode.state == WatchdogState.CONNECTED &&
                    "mode change to the background stream: " in DiagnosticLog.text()
            }
            val buffersInBackground = meter.totalBuffers
            meter.probeHz = TEST_TONE_HZ
            waitUntil("the tone arrives in the background", UI_MS) {
                meter.totalBuffers > buffersInBackground + FRESH_BUFFERS && meter.probeDbfs in TONE_LEVEL_DBFS
            }
            assertFalse("no alarm: ${DiagnosticLog.text()}", MonitorMode.alarm || "-> ALARM" in DiagnosticLog.text())
            assertFalse(MonitorMode.foreground)
        }
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun scenario(): ActivityScenario<MainActivity> = checkNotNull(scenario)

    /** How many decoders brought their first frame to the screen or the picture surface. */
    private fun firstFrames(): Int = DiagnosticLog.text().lines().count { "first video frame on" in it }

    /** Checks [condition] every [POLL_MS] for [durationMs]; fails at the first time it does not hold. */
    private fun holdsFor(what: String, durationMs: Long, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + durationMs
        while (SystemClock.elapsedRealtime() < end) {
            if (!condition()) {
                throw AssertionError(
                    "$what did not hold: state ${MonitorMode.state}, foreground ${MonitorMode.foreground}, " +
                        "alarm ${MonitorMode.alarm}\n${DiagnosticLog.text()}",
                )
            }
            SystemClock.sleep(POLL_MS)
        }
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, hints $hints\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554

        /**
         * A short detection time, the picture in the notification on, to see that none comes while
         * paused, and the detailed log, which says when the sound output runs dry.
         */
        val QUICK = AppSettings(
            detectionTimeSeconds = 3,
            maxReconnectDelaySeconds = 5,
            notificationPicture = true,
            diagnosticLog = true,
            pictureInPicture = false,
        )

        /** Long enough to tell "within the delay" from "after it" by polling. */
        const val BACKGROUND_DELAY_MS = 4_000L
        const val DELAY_SLACK_MS = 1_000L
        const val PAST_DELAY_MS = 3_000L
        const val PICTURE_INTERVAL_MS = 2_000L
        const val FIRST_FRAME_ON_SCREEN = "first video frame on the screen"
        const val DECODER_OFF = "video decoder switched off"

        /** Frames on the screen in a few seconds of a camera that sends many per second. */
        const val MIN_FRAMES = 10L
        const val FRESH_BUFFERS = 20
        const val TEST_TONE_HZ = 1000.0

        /** ffmpeg's sine source has an amplitude of 1/8, which is -18 dBFS. */
        val TONE_LEVEL_DBFS = -24.0..-12.0
        const val CONNECT_MS = 30_000L
        const val MODE_CHANGE_MS = 30_000L
        const val UI_MS = 15_000L
        const val SETTLE_MS = 1_500L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
