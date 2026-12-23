package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * N6 and section 8.1 on a phone that Android puts to sleep: screen off, on battery, and Doze
 * forced at once (`dumpsys deviceidle force-idle`), as a phone at night would reach it after a
 * while. Against the test camera of `e2e/start-camera.sh` through a [TcpRelay]. What stays a device
 * test: real deep sleep over hours and the Wi-Fi chip (13.5).
 */
@RunWith(AndroidJUnit4::class)
class IdlePhoneE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        Phone.screenOnAndUnlocked()
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SettingsStore(context).save(SHORT)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        notifications.cancelAll()
        // No change to the background stream during the test: the sound is watched without a gap.
        MonitorService.backgroundDelayForTestsMs = NO_BACKGROUND_CHANGE_MS
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            Phone.shell("dumpsys deviceidle unforce")
            Phone.shell("dumpsys battery reset")
            Phone.screenOnAndUnlocked()
        } finally {
            try {
                Cleanup.stopMonitoring(context)
            } finally {
                try {
                    relay?.close()
                } finally {
                    MonitorService.backgroundDelayForTestsMs = null
                    Phone.finishAll(AlarmActivity::class.java)
                    scenario?.close()
                    Cleanup.clearStores(context)
                    notifications.cancelAll()
                    MonitorMode.notice = ""
                }
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * In Doze the sound of the camera keeps arriving without an outage, the service holds its wake
     * lock, and when the camera goes away the outage is seen and the alarm comes after the grace
     * period and sounds on the alarm stream.
     */
    @Test
    fun inDozeTheSoundGoesOnAndTheAlarmComesOnTime() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        val meter = checkNotNull(MonitorMode.levelMeter)
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs > TONE_HEARD_DBFS }

        Phone.screenOff()
        Phone.shell("dumpsys battery unplug")
        val forced = Phone.shell("dumpsys deviceidle force-idle")
        waitUntil("the phone is in Doze ($forced)", UI_MS) { power.isDeviceIdleMode }
        DiagnosticLog.clear()

        // Watched, not slept: sound must arrive within every second.
        val watchEnd = SystemClock.elapsedRealtime() + WATCH_MS
        var buffers = meter.totalBuffers
        var checkedAt = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() < watchEnd) {
            assertTrue("still in Doze", power.isDeviceIdleMode)
            assertTrue("in Doze, the wake lock is held: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())
            assertFalse("no outage in Doze: ${DiagnosticLog.text()}", "-> INTERRUPTED" in DiagnosticLog.text())
            val now = SystemClock.elapsedRealtime()
            if (now - checkedAt >= SOUND_WINDOW_MS) {
                assertTrue("sound arrives in Doze, within ${now - checkedAt} ms: ${DiagnosticLog.text()}", meter.totalBuffers > buffers)
                buffers = meter.totalBuffers
                checkedAt = now
            }
            SystemClock.sleep(POLL_MS)
        }
        assertTrue("the test tone arrives in Doze", meter.probeDbfs > TONE_HEARD_DBFS)

        val cutAt = SystemClock.elapsedRealtime()
        relay().cut()
        waitUntil("the outage is seen in Doze", DETECTION_MS + TICKS_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        assertTrue("during the outage, the wake lock is held: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())
        waitUntil("the alarm comes in Doze", GRACE_MS + DETECTION_MS + TICKS_MS - (SystemClock.elapsedRealtime() - cutAt)) {
            MonitorMode.state == WatchdogState.ALARM
        }
        waitUntil("the alarm sounds on the alarm stream", UI_MS) { Phone.alarmAudibleProblem().isEmpty() }
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm sound ends", UI_MS) { !Phone.alarmPlays() }
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, idle ${power.isDeviceIdleMode}, " +
                "players:\n${Phone.allPlayers()}\n" + DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val TEST_TONE_HZ = 1000.0
        const val TONE_HEARD_DBFS = -30.0

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 10_000L

        /** A few ticks of the watchdog and the time to publish the state, for a slow runner. */
        const val TICKS_MS = 8_000L

        /** Well past the detection time: an outage in Doze would show. */
        const val WATCH_MS = 15_000L

        /** Sound arrives many times a second; a second without any is a gap N8 does not allow. */
        const val SOUND_WINDOW_MS = 1_000L
        const val NO_BACKGROUND_CHANGE_MS = 10 * 60_000L
        const val CONNECT_MS = 30_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
    }
}
