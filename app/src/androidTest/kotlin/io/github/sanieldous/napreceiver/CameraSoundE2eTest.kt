package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.NotificationManager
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
 * The sound track of the camera, against the test camera of `e2e/start-camera.sh` through a
 * [TcpRelay]: scenario 8 (F19), the microphone of a camera dies in a running session while its
 * picture goes on; and F19 with F29a, a quiet room is no outage, only silence.
 */
@RunWith(AndroidJUnit4::class)
class CameraSoundE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL

    /** Picture and a sound track of digital silence, the path "quiet" of e2e/mediamtx.yml. */
    private val quietUrl: String =
        InstrumentationRegistry.getArguments().getString("quietCameraUrl") ?: (cameraUrl.substringBeforeLast('/') + "/quiet")
    private val notifications = context.getSystemService(NotificationManager::class.java)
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
        SettingsStore(context).save(SHORT)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, filtering = true)
        notifications.cancelAll()
        // The app must be on screen, otherwise Android does not let it start the service.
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
                Phone.finishAll(AlarmActivity::class.java)
                scenario?.close()
                Cleanup.clearStores(context)
                notifications.cancelAll()
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * Scenario 8, F19: connected with picture and sound, the relay drops the sound alone and passes
     * the picture. The outage is seen within the detection time with the cause "the camera sends no
     * sound", the alarm comes after the grace period and sounds, and only the sound ends it.
     */
    @Test
    fun aCameraWhoseSoundDiesWhileThePictureGoesOnRaisesTheAlarm() {
        start(cameraUrl)
        val meter = checkNotNull(MonitorMode.levelMeter)
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs > TONE_HEARD_DBFS }
        DiagnosticLog.clear()

        val cutAt = SystemClock.elapsedRealtime()
        relay().audio = false
        waitUntil("the outage is seen", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        val noSound = context.getString(R.string.cause_no_audio)
        waitUntil("the cause is that the camera sends no sound", UI_MS) { MonitorMode.causeText == noSound }
        assertFalse("no alarm before the grace period", MonitorMode.alarm)
        val withheld = relay().withheldFrames.get()
        waitUntil("the alarm", GRACE_MS + DETECTION_MS + TICKS_MS - (SystemClock.elapsedRealtime() - cutAt)) {
            MonitorMode.state == WatchdogState.ALARM
        }
        assertTrue("the alarm waited for the grace period", SystemClock.elapsedRealtime() - cutAt >= GRACE_MS - CLOCK_TOLERANCE_MS)
        waitUntil("the alarm says why", UI_MS) { noSound in MonitorMode.watchdogText }
        waitUntil("the alarm sounds on the alarm stream", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
        // The positive control: the camera went on sending its sound, and the relay dropped it.
        assertTrue("the relay dropped the sound", relay().withheldFrames.get() > withheld)
        val log = DiagnosticLog.text()
        assertFalse("never connected without sound: $log", "-> CONNECTED" in log)

        relay().audio = true
        waitUntil("back with the sound", RECONNECT_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && meter.probeDbfs > TONE_HEARD_DBFS
        }
        waitUntil("the alarm sound ends", UI_MS) { !Phone.anyAlarmPlayer() && !MonitorMode.alarmSounding }
    }

    /**
     * F19, F29a: a camera in a quiet room sends its sound track all the time, with nothing to hear
     * on it. That is no outage: connected for longer than detection time and grace period
     * together, no interruption, no alarm, and after the first whole minute the app counts the
     * quiet ("quiet for 1 min"), which shows that it measured silence, not a missing track.
     */
    @Test
    fun aQuietRoomIsNoOutage() {
        start(quietUrl)
        val meter = checkNotNull(MonitorMode.levelMeter)
        meter.probeHz = TEST_TONE_HZ
        val connectedAt = SystemClock.elapsedRealtime()
        waitUntil("the app counts a minute of quiet", QUIET_MINUTE_MS) {
            val log = DiagnosticLog.text()
            assertEquals("connected all the time: $log", WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse("no outage in a quiet room: $log", "-> INTERRUPTED" in log)
            MonitorMode.quietMinutes >= 1
        }
        assertTrue(
            "connected longer than detection time and grace period",
            SystemClock.elapsedRealtime() - connectedAt >= DETECTION_MS + GRACE_MS,
        )
        assertTrue("the room is quiet: ${meter.probeDbfs} dBFS", meter.probeDbfs < QUIET_DBFS)
        assertTrue("sound arrives all the same", meter.totalBuffers > 0)
        assertFalse(MonitorMode.alarm)
        assertFalse(Phone.anyAlarmPlayer())
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun start(url: String) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(url), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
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
                "watchdog \"${MonitorMode.watchdogText}\", cause \"${MonitorMode.causeText}\", quiet ${MonitorMode.quietMinutes} min\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val TEST_TONE_HZ = 1000.0
        const val TONE_HEARD_DBFS = -30.0

        /** Far below the tone (-18 dBFS): digital silence in A-law decodes to about -72 dBFS. */
        const val QUIET_DBFS = -50.0

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 10_000L

        /** A few ticks of the watchdog and the time to publish the state, for a slow runner. */
        const val TICKS_MS = 8_000L

        /** The first whole minute of quiet, and a tick and a slow runner. */
        const val QUIET_MINUTE_MS = 80_000L
        const val CONNECT_MS = 30_000L
        const val RECONNECT_MS = 60_000L
        const val UI_MS = 15_000L
        const val CLOCK_TOLERANCE_MS = 100L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
    }
}
