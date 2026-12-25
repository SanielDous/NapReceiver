package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * N6 and section 8.1 on a phone that Android puts to sleep: screen off, on battery, and Doze
 * forced at once (`dumpsys deviceidle force-idle`), as a phone at night would reach it after a
 * while. Against the test camera of `e2e/start-camera.sh` through a [TcpRelay]. What stays a device
 * test: real deep sleep over hours and the Wi-Fi chip (13.5).
 *
 * Location is off during the test, restored afterwards. With it on, Doze passes through its
 * LOCATING step, which asks for a location and so for a Wi-Fi scan, and on the API 33 image a scan
 * loses a segment of the camera's TCP stream on the virtual Wi-Fi: the segments after it wait for
 * the camera's retransmission, and no sound reaches the app for 1.2 to 2 s. Big-run Doze trial 10
 * (run 51314505381, 8 runs each on API 33 and 36): on API 33 all 12 gaps came with a completed
 * Wi-Fi scan and a rising TCPOFOQueue, none of the 12 runs without a scan had a gap; the relay's
 * reads from the camera waited, its writes to the app did not; the app on the Doze allow-list
 * changed nothing; API 36 had no gap. An artefact of the emulator image; whether a scan on a real
 * Wi-Fi interrupts the sound is a device test (13.5). Should a sound check fail anyway, its message
 * says whether a Wi-Fi scan completed and TCPOFOQueue rose in that second or the one before: a
 * gap without either is the app's or something new.
 *
 * The app is not on the Doze allow-list here, the harder case; the set-up's battery step leads a
 * user there.
 */
@RunWith(AndroidJUnit4::class)
class IdlePhoneE2eTest {

    /** Outermost: a failed tear-down never hides the test's own failure in the report. */
    @get:Rule(order = Int.MIN_VALUE)
    val firstFailure = FirstFailureFirst()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var locationWasOn: Boolean? = null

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
        // No Wi-Fi scan for a location when Doze begins (see the class comment).
        locationWasOn = Phone.shell("cmd location is-location-enabled").trim().toBooleanStrictOrNull()
        Phone.shell("cmd location set-location-enabled false")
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
        // Before anything ends: the lines of the outage or the gap, should the test have failed.
        dumpLog("at the end")
        try {
            Phone.shell("dumpsys deviceidle unforce")
            Phone.shell("dumpsys battery reset")
            locationWasOn?.let { Phone.shell("cmd location set-location-enabled $it") }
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
        // The log is cleared so that only Doze counts; what came before goes to logcat first.
        dumpLog("before Doze")
        DiagnosticLog.clear()

        // Watched, not slept: sound must arrive within every second.
        val watchEnd = SystemClock.elapsedRealtime() + WATCH_MS
        var buffers = meter.totalBuffers
        var checkedAt = SystemClock.elapsedRealtime()
        // The second before counts too: a scan's gap begins before the scan completes.
        var previous = NetworkSpan.begin()
        var span = previous
        while (SystemClock.elapsedRealtime() < watchEnd) {
            assertTrue("still in Doze", power.isDeviceIdleMode)
            assertTrue("in Doze, the wake lock is held: ${Phone.heldWakeLocks()}", Phone.monitorWakeLockHeld())
            assertFalse("no outage in Doze: ${DiagnosticLog.text()}", "-> INTERRUPTED" in DiagnosticLog.text())
            val now = SystemClock.elapsedRealtime()
            if (now - checkedAt >= SOUND_WINDOW_MS) {
                if (meter.totalBuffers <= buffers) {
                    throw AssertionError("sound arrives in Doze, within ${now - checkedAt} ms; ${previous.end()}: ${DiagnosticLog.text()}")
                }
                buffers = meter.totalBuffers
                checkedAt = now
                previous = span
                span = NetworkSpan.begin()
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
        waitUntil("the alarm sound ends", UI_MS) { !Phone.anyAlarmPlayer() }
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    /**
     * What the network did since a sound check began, for the message of a later one that fails: whether
     * a Wi-Fi scan completed (Android's log) and whether TCP put segments aside out of order
     * (TCPOFOQueue in /proc/net/netstat), the mark of a segment lost on the way from the camera.
     */
    private class NetworkSpan(private val startedAtMs: Long, private val outOfOrder: Long?) {
        fun end(): String {
            val scans = Phone.shell("logcat -d -v epoch -s WifiNative:D").lines()
                .filter { "Scan result ready" in it }
                .mapNotNull { it.trim().substringBefore(' ').toDoubleOrNull()?.times(1_000)?.toLong() }
                .count { it >= startedAtMs }
            val rose = outOfOrder?.let { before -> outOfOrderSegments()?.let { it - before } }
            return "in this second and the one before: Wi-Fi scans completed $scans, TCPOFOQueue rose by ${rose ?: "unknown"}"
        }

        companion object {
            fun begin() = NetworkSpan(System.currentTimeMillis(), outOfOrderSegments())

            fun outOfOrderSegments(): Long? {
                val rows = Phone.shell("cat /proc/net/netstat").lines().filter { it.startsWith("TcpExt:") }
                if (rows.size < 2) return null
                val index = rows[0].split(' ').indexOf("TCPOFOQueue")
                return rows[1].split(' ').getOrNull(index)?.toLongOrNull()
            }
        }
    }

    /** The whole diagnostic log, verbose, line by line to logcat, where a later clear cannot reach it. */
    private fun dumpLog(what: String) {
        val lines = DiagnosticLog.text().lines()
        Log.i(TAG, "diagnostic log $what, ${lines.size} lines:")
        lines.forEach { Log.i(TAG, "log: $it") }
    }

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
        const val TAG = "IdlePhoneE2eTest"
    }
}
