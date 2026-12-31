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
import io.github.sanieldous.napreceiver.playback.WedgedProcess
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #316, review of PR #367 (S6): an outage whose alarm was acknowledged, with a network that
 * answers nothing, is no wedged playback, and the app never ends its process for it. The one thing
 * that could look like a wedge is a connect that holds the playback thread for long, with the stop
 * of the next attempt waiting behind it. The app's own time limit of a connect (5 s) is shorter
 * than the 10 s of a wedge; only a name that is looked up without an answer takes longer. A test
 * hook makes the connects that long, so that the stops do wait over 10 s: only because the app
 * leaves out the time of a connect does nothing end. With the report of the connects missing
 * (counter-proof of the big run) this test is red.
 */
@RunWith(AndroidJUnit4::class)
class SilentNetworkE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var relay: TrackRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private val ends = AtomicInteger()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SettingsStore(context).save(AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5))
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TrackRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        MonitorService.processEndForTests = { ends.incrementAndGet() }
        MonitorService.connectTimeoutMsForTests = CONNECT_LIMIT_MS
        notifications.cancelAll()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        MonitorService.connectTimeoutMsForTests = 0
        try {
            // First the network: a connect that still waits ends, and with it the playback thread's work.
            relay?.pass()
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                notifications.cancelAll()
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
        instrumentation.runOnMainSync { WedgedProcess.forget() }
        MonitorService.processEndForTests = null
    }

    @Test
    fun aSilentNetworkAfterTheAlarmNeverEndsTheProcess() {
        val network = checkNotNull(relay)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, network.route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        network.cut()
        waitUntil("the alarm sounds", ALARM_MS) { MonitorMode.alarmSounding }
        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("the alarm is acknowledged", UI_MS) { !MonitorMode.alarmSounding }
        assertEquals("the outage goes on", WatchdogState.ALARM, MonitorMode.state)

        // From here on the state in which a wedge would end the process: alarm, acknowledged.
        network.fallSilent()
        val silentAt = SystemClock.elapsedRealtime()
        // The positive control: a stop did wait longer than a wedge takes, behind a connect.
        waitUntil("a stop waits behind a connect", BEHIND_CONNECT_MS) {
            noWedge()
            "behind a connect to the camera, no wedge" in DiagnosticLog.text()
        }
        while (SystemClock.elapsedRealtime() - silentAt < SILENT_MS) {
            noWedge()
            assertEquals("the outage goes on", WatchdogState.ALARM, MonitorMode.state)
            SystemClock.sleep(POLL_MS)
        }

        // The camera is there again: the same process brings it back.
        network.pass()
        waitUntil("the camera is back", BACK_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        noWedge()
    }

    private fun noWedge() {
        val log = DiagnosticLog.text()
        assertEquals("a silent network ended the process:\n${log.lines().takeLast(LOG_LINES).joinToString("\n")}", 0, ends.get())
        assertFalse("a silent network was taken for a wedge", "playback wedged" in log)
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
                "watchdog \"${MonitorMode.watchdogText}\", ends ${ends.get()}\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** An attempt gives up after 5 s and the next one comes 5 s later at most: its stop then waits 15 s and more. */
        const val CONNECT_LIMIT_MS = 25_000

        /** The attempts up to the one behind a connect, and the 10 s its stop waits. */
        const val BEHIND_CONNECT_MS = 60_000L

        /** How long the network stays silent at least. */
        const val SILENT_MS = 40_000L
        const val CONNECT_MS = 30_000L

        /** Detection time, grace period and room for a slow runner. */
        const val ALARM_MS = 30_000L

        /** A connect under way ends first, by its limit or by the network's answer; then the attempts behind it. */
        const val BACK_MS = 90_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
    }
}
