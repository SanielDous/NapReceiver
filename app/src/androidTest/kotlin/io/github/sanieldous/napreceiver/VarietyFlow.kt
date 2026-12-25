package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Block 5 of the big run, "camera variety" (issue #264): what [CameraVarietyE2eTest],
 * [CameraRestartE2eTest] and [CameraCredentialsE2eTest] share. The way of a user on the real app,
 * against the test camera of e2e/start-camera.sh, led through a [TrackRelay].
 *
 * Without the instrumentation argument `cameraVariety=all` each class runs a short sample in the
 * pull request's shards; with it, the full set (the big run).
 */
internal class VarietyFlow(private val compose: ComposeTestRule, private val label: String) {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context: Context = instrumentation.targetContext
    private var scenario: ActivityScenario<MainActivity>? = null
    var relay: TrackRelay? = null
        private set

    /** The address of the test camera with its credentials, at [path]. */
    fun cameraUrl(path: String): String = CAMERA_URL.substringBeforeLast('/') + "/" + path

    /** The permissions, nothing of an earlier test, [settings], no hints before the start. */
    fun prepare(settings: AppSettings) {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        Cleanup.clearStores(context)
        SettingsStore(context).save(settings)
        SetupMarker(context).finished = true
        DeviceChecks.fixedForTests = READY
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    /** A relay between the app and the test camera; closed in [finish]. */
    fun openRelay(): TrackRelay {
        val camera = Uri.parse(CAMERA_URL)
        return TrackRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT).also { relay = it }
    }

    fun relay(): TrackRelay = checkNotNull(relay)

    /** The app on the screen, so that it may start its service and shows the picture. */
    fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    fun finish() {
        try {
            Cleanup.stopMonitoring(context)
            scenario?.close()
        } finally {
            try {
                relay?.close()
            } finally {
                Cleanup.clearStores(context)
                DeviceChecks.fixedForTests = null
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** Home screen, "set up camera", the page "sign in" filled by hand, on to the check. */
    fun enterCamera(name: String, address: String, user: String, password: String) {
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCamera(name, address, user, password)
    }

    /** "Save" (or "Save anyway") on the page of the check, until the home screen is back. */
    fun save() {
        compose.tapAfterTyping("camera_save", tryMs = SAVE_TRY_MS) { compose.hasCameraTag("home_start") }
    }

    /** "Start" on the home screen, until connected. */
    fun startMonitoring() {
        DiagnosticLog.clear()
        waitForTag("home_start")
        compose.onNodeWithTag("home_start").performClick()
        // In the release build the real device checks run, and the emulator may answer with a hint.
        waitUntil("monitoring starts or a hint asks first", UI_MS) {
            MonitorMode.state != WatchdogState.OFF || count("start_check_start") > 0
        }
        if (MonitorMode.state == WatchdogState.OFF) compose.onNodeWithTag("start_check_start").performClick()
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /** The test tone arrives decoded and keeps arriving (T2). */
    fun assertToneArrives() {
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        meter.probeHz = TONE_HZ
        waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs > TONE_HEARD_DBFS }
        val buffers = meter.totalBuffers
        SystemClock.sleep(TONE_LISTEN_MS)
        assertTrue("$label: sound keeps coming", meter.totalBuffers > buffers)
    }

    /**
     * F19, N8: connected for [ms] without an outage, with decoded sound all the time and the tone
     * at the end. A camera with a large or fast picture must not cost the sound anything.
     */
    fun assertStaysConnected(ms: Long) {
        val meter = checkNotNull(MonitorMode.levelMeter)
        val from = DiagnosticLog.text().length
        val buffers = meter.totalBuffers
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) {
            assertEquals("$label: connected all the time\n${tail()}", WatchdogState.CONNECTED, MonitorMode.state)
            SystemClock.sleep(POLL_MS)
        }
        val log = DiagnosticLog.text().let { if (it.length >= from) it.substring(from) else it }
        assertFalse("$label: no outage: $log", "-> INTERRUPTED" in log)
        assertTrue("$label: decoded sound all the time", meter.totalBuffers > buffers)
        assertTrue("$label: the tone at the end: ${meter.probeDbfs} dBFS", meter.probeDbfs > TONE_HEARD_DBFS)
        assertFalse("$label: no alarm", MonitorMode.alarm)
    }

    /** The picture is on the screen of the app (F5), in the log of the session. */
    fun waitForPictureOnScreen() {
        waitUntil("the picture is on the screen", PICTURE_MS) { FIRST_FRAME_ON_SCREEN in DiagnosticLog.text() }
    }

    /**
     * The player plays a picture of [size] ("widthxheight"), as a media controller of the app sees it.
     * The controller is open only for this look: opened before the picture is on the screen, it
     * kept the first picture of a session from the screen (CI run 51325121759).
     */
    fun assertPlayerSize(size: String) {
        val card = MediaCard(instrumentation)
        try {
            waitUntil("the player knows the size $size (it says ${card.videoSize})", UI_MS) { card.videoSize == size }
        } finally {
            card.close()
        }
    }

    /**
     * Scenario 5, F17, F20: the camera is switched off. The outage is seen within the detection time,
     * and the alarm sounds after the grace period ([graceMs]), not before.
     */
    fun assertLossRaisesAlarm(graceMs: Long) {
        DiagnosticLog.clear()
        val cutAt = SystemClock.elapsedRealtime()
        relay().cut()
        waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        waitUntil("the alarm", graceMs + DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.ALARM }
        val waited = SystemClock.elapsedRealtime() - cutAt
        assertTrue("$label: the alarm waited for the grace period: $waited ms", waited >= graceMs - ALARM_SLACK_MS)
        waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
        assertFalse("$label: never connected in between\n${DiagnosticLog.text()}", "-> CONNECTED" in DiagnosticLog.text())
    }

    /** The tracks of the session that plays, as the app's log names them. */
    fun tracks(): String = DiagnosticLog.text().lines().lastOrNull { "tracks: " in it }.orEmpty()

    fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    /**
     * F8, issue #323: how often the words of a camera without a picture stand in place of the
     * picture. Throws where the screen cannot be read, so that a count of none is a real one.
     */
    fun noPictureWords(words: Int = R.string.home_picture_none): Int = compose.onAllNodes(
        hasText(context.getString(words)) and hasAnyAncestor(hasTestTag("home_no_picture")),
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    /**
     * Waits until [noPictureWords] is [count]; a screen not yet readable counts as not yet. Through
     * the rule: the screen reads the state of the service on the clock of Compose, which moves only
     * while the rule waits (a plain sleep left the words of a fresh state unseen, CI run 51569789823).
     */
    fun waitForNoPictureWords(count: Int, timeoutMs: Long = UI_MS, words: Int = R.string.home_picture_none) {
        try {
            compose.waitUntil(timeoutMs) { runCatching { noPictureWords(words) == count }.getOrDefault(false) }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("$label: the words of a camera without a picture do not stand $count time(s); state ${MonitorMode.state}, no picture track ${MonitorMode.noPictureTrack}\n${tail()}", e)
        }
    }

    fun waitForTag(tag: String, timeoutMs: Long = UI_MS) {
        compose.waitUntil(timeoutMs) { count(tag) > 0 }
    }

    /** T6: waits against the clock of the device, and says where the app stood when it gave up. */
    fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        val counted = relay?.let {
            "relay: ${it.videoPackets.get()} picture packets, ${it.videoFrames.get()} pictures, ${it.audioPackets.get()} sound packets"
        }.orEmpty()
        writeAppLog("timed out waiting until $what; $counted")
        throw AssertionError(
            "$label: timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "watchdog \"${MonitorMode.watchdogText}\", cause \"${MonitorMode.causeText}\", notice \"${MonitorMode.notice}\"\n" +
                tail(),
        )
    }

    /** Writes [what] to the test output (logcat), for the summary of the run. */
    fun note(what: String) {
        Log.i(TAG, "$label: $what")
    }

    /** The whole app log in the test output (logcat), in pieces that logcat does not cut. */
    fun writeAppLog(why: String) {
        Log.i(TAG, "$label: $why; the app's log follows")
        DiagnosticLog.text().lines().chunked(LOG_CHUNK_LINES).forEach { Log.i(TAG, "$label app log:\n" + it.joinToString("\n")) }
    }

    private fun tail(): String = DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n")

    companion object {
        /** Big run, block 5: the full set; without it, the sample of the pull request. */
        val fullSet: Boolean
            get() = InstrumentationRegistry.getArguments().getString("cameraVariety") == "all"

        val CAMERA_URL: String
            get() = InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL

        private const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        private const val TAG = "CameraVariety"
        private const val RTSP_PORT = 554
        private const val ANDROID_17 = 37
        private const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val TONE_HZ = 1000.0

        /** ffmpeg's sine source has an amplitude of 1/8, -18 dBFS; well above anything else. */
        const val TONE_HEARD_DBFS = -30.0
        const val FIRST_FRAME_ON_SCREEN = "first video frame on the screen"

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(
            detectionTimeSeconds = 3,
            gracePeriodSeconds = 10,
            maxReconnectDelaySeconds = 5,
            diagnosticLog = true,
        )
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 10_000L

        /** A few ticks of the watchdog and the time to publish the state, for a slow runner. */
        const val TICKS_MS = 8_000L

        /** Data already on its way when the relay stops passing it, and the poll of the test. */
        const val ALARM_SLACK_MS = 2_000L
        const val CONNECT_MS = 30_000L
        const val RECONNECT_MS = 60_000L

        /** A camera that sends a key frame only every 4 seconds, and a decoder of a large picture. */
        const val PICTURE_MS = 20_000L
        const val UI_MS = 15_000L

        /** The page takes a tap on its new main action only a double-tap time after it came (F1). */
        const val SAVE_TRY_MS = 3_000L
        const val TONE_LISTEN_MS = 3_000L
        const val POLL_MS = 100L
        private const val LOG_LINES = 40
        private const val LOG_CHUNK_LINES = 20

        val READY = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = false,
            batteryPercent = 90,
            charging = true,
            localNetworkAllowed = true,
            notificationsAllowed = true,
        )
    }
}
