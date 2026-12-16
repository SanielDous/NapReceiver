package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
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
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F16, issue #116: the camera goes silent without closing the connection and then does not answer
 * connects for a while, as in the overnight test on a phone. During the waits after attempts whose
 * connect got no answer the app knocks at the camera's port, and once the camera answers again the
 * waiting attempt runs at once, not at the end of its wait. A camera that takes the connection and
 * ends it is not knocked at: its attempts keep their waits. The diagnostic log tells what the
 * outage looked like, without an address.
 */
@RunWith(AndroidJUnit4::class)
class ReturnSoonerE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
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
        SettingsStore(context).save(SETTINGS)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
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
                scenario?.close()
                Cleanup.clearStores(context)
                notifications.cancelAll()
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The camera stalls, then swallows every connect. The first attempt waits 1 s, the second 2 s,
     * the third 4 s; each connect runs out after 5 s. The camera answers again as soon as the wait
     * before the third attempt began. Before, nobody looked at it until that wait was over (4 s);
     * now a knock finds it within about a second, and the third attempt runs then. With a grace
     * period of 30 s there is no alarm, and the return still needs sound and 3 s (F22b).
     */
    @Test
    fun aCameraThatAnswersAgainDuringAWaitIsConnectedAtOnce() {
        startConnected()
        DiagnosticLog.clear()
        val stallAt = SystemClock.elapsedRealtime()
        relay().hang()
        assertTrue("the kernel drops connects to a full queue", relay().silence())
        // F16: a session that played and went silent right after its connect gets its first attempt
        // 5 s after its last sound, not only when the bound for a first sound (15 s) is over.
        waitUntil("the first attempt is scheduled", LONGEST_ATTEMPT_MS + SLOW_MARGIN_MS) { "reconnect attempt 1 in 1 s" in DiagnosticLog.text() }
        val firstAttemptAfterMs = SystemClock.elapsedRealtime() - stallAt
        Log.i(LOG_TAG, "first attempt scheduled $firstAttemptAfterMs ms after the stall")
        assertTrue("first attempt scheduled $firstAttemptAfterMs ms after the stall", firstAttemptAfterMs < PROMPT_FIRST_ATTEMPT_MS)
        waitUntil("two attempts got no answer", SILENT_MS) {
            val log = DiagnosticLog.text()
            "attempt 2 failed: timeout" in log && "reconnect attempt 3 in 4 s" in log
        }
        val before = relay().acceptedAtMs.size
        val backAt = SystemClock.elapsedRealtime()
        relay().pass()

        waitUntil("the app looks at the camera again", OLD_WAIT_MS + SLOW_MARGIN_MS) { relay().acceptedAtMs.size > before }
        val gapMs = relay().acceptedAtMs[before] - backAt
        waitUntil("connected again", RETURN_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the summary of the outage", UI_MS) { "outage over:" in DiagnosticLog.text() }
        val log = DiagnosticLog.text()
        Log.i(LOG_TAG, "looked at the camera $gapMs ms after it answered again")
        assertTrue("a knock found the camera: $log", "the camera answers again, attempt 3 now" in log)
        // Before, the third attempt came at the end of its wait of 4 s.
        assertTrue("the camera was looked at $gapMs ms after it answered again: $log", gapMs < SOONER_MS)
        assertFalse("the third attempt was enough: $log", "reconnect attempt 4 " in log)
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertFalse(MonitorMode.alarm)
        val summary = log.lines().last { "outage over:" in it }
        assertTrue(summary, "failed attempts 2 (timeout 2)" in summary)
        assertTrue(summary, "alarm no" in summary)
        assertTrue("the outage began with the Wi-Fi: $log", log.lines().any { "outage began" in it && "Wi-Fi" in it })
        assertNoAddresses(log)
    }

    /**
     * A camera that takes every connection and ends it at once is up, but refuses: knocks would
     * all be taken, and turn the waits into a stream of attempts. The waits stay: 1, 2, 4 and 8 s,
     * so at most a handful of connections in 20 s, and no knock.
     */
    @Test
    fun aCameraThatTakesTheConnectionAndEndsItIsNotHammered() {
        startConnected()
        DiagnosticLog.clear()
        val cutAt = SystemClock.elapsedRealtime()
        relay().cut()
        SystemClock.sleep(REFUSING_MS)
        val connects = relay().acceptedAtMs.count { it >= cutAt }
        val log = DiagnosticLog.text()
        Log.i(LOG_TAG, "$connects connections in ${REFUSING_MS / 1000} s")
        assertTrue("$connects connections in ${REFUSING_MS / 1000} s: $log", connects in 2..MAX_REFUSED_CONNECTS)
        assertFalse("no knock: $log", "the camera answers again" in log)
        assertTrue("the attempts are logged by kind: $log", "failed: ended by the camera" in log)
        assertNoAddresses(log)
    }

    /** N4: the lines about outages name no address and no credentials. */
    private fun assertNoAddresses(log: String) {
        val mine = log.lines().filter { line -> OWN_LINES.any { it in line } }
        // For whoever reads the logcat of the run: what the outage lines look like.
        mine.forEach { Log.i(LOG_TAG, it) }
        assertTrue("the lines about the outage are there: $log", mine.isNotEmpty())
        for (line in mine) {
            assertFalse(line, Regex("""\d+\.\d+\.\d+\.\d+""").containsMatchIn(line))
            assertFalse(line, "secret" in line || "tester" in line || "rtsp://" in line)
        }
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val LOG_TAG = "ReturnSoonerE2eTest"

        /** T3: the shortest detection time, a grace period of 30 s and the usual longest wait. */
        val SETTINGS = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 30, maxReconnectDelaySeconds = 10)

        /** Detection, two attempts of 5 s and their waits: some 18 s, with room for a slow runner. */
        const val SILENT_MS = 45_000L

        /** AttemptTime.longestMs for the grace period of 30 s. */
        const val LONGEST_ATTEMPT_MS = 15_000L

        /**
         * 5 s from the last sound, a tick of the watchdog and a slow runner; before, the first attempt
         * after a stall this soon after the connect came some 11 s or more after it.
         */
        const val PROMPT_FIRST_ATTEMPT_MS = 9_000L

        /** The wait before the third attempt. */
        const val OLD_WAIT_MS = 4_000L

        /**
         * A knock comes every second, and one under way when the camera answers again may still run
         * out (1 s): at worst some 2 s. Clearly sooner than the end of the old wait, which is at least
         * 3.5 s away when the test lets the camera answer.
         */
        const val SOONER_MS = 3_000L
        const val RETURN_MS = 20_000L
        const val SLOW_MARGIN_MS = 15_000L

        /** Attempts after 1, 3, 7 and 15 s; a stream of attempts would be many more. */
        const val REFUSING_MS = 20_000L
        const val MAX_REFUSED_CONNECTS = 6
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 60
        val OWN_LINES = listOf(
            "Watchdog: outage began",
            "Watchdog: outage over",
            "Watchdog: attempt ",
            "Watchdog: the session failed:",
            "Watchdog: router ",
            "Watchdog: the camera answers again",
        )
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
