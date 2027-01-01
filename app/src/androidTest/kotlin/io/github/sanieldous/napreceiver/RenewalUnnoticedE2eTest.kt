package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.stream.SessionRenewal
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * O11, F5b (issue #150): a renewal that succeeds is no change of the state, against the test camera
 * of `e2e/start-camera.sh` with the renewal's hours shortened to seconds. The headline of the home
 * screen is a polite live region; through every renewal it keeps its words, so TalkBack says
 * nothing at night, and a muted monitor stays "connected, muted" (amber), never "receiving sound".
 *
 * Apart from [VideoAfterHoursE2eTest]: the compose rule this test needs to read the semantics
 * holds up the composition between its own calls, and the picture would not reach the screen there.
 */
@RunWith(AndroidJUnit4::class)
class RenewalUnnoticedE2eTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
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
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            scenario?.close()
            Cleanup.clearStores(context)
            MonitorService.sessionRenewalForTests = null
            MonitorMode.notice = ""
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    @Test
    fun aRenewalIsNotSpokenAndKeepsTheMutedState() {
        MonitorService.sessionRenewalForTests = SessionRenewal.Timing(quietFromMs = RENEW_MS, dueFromMs = RENEW_MS, limitMs = LIMIT_MS)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        compose.waitUntil(CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        context.startService(MonitorService.muteIntent(context))
        val muted = context.getString(R.string.watchdog_connected_muted)
        // The screen reads the state a few times a second: it says "muted" before the test watches.
        compose.waitUntil(UI_MS) { spoken() == listOf(muted) }
        val words = mutableSetOf<String>()
        val heard = mutableSetOf<String>()
        val states = mutableSetOf<WatchdogState>()
        val end = SystemClock.elapsedRealtime() + WATCH_MS
        while (SystemClock.elapsedRealtime() < end) {
            states += MonitorMode.state
            words += MonitorMode.stateWords.spoken
            heard += spoken()
            SystemClock.sleep(POLL_MS)
        }
        val log = DiagnosticLog.text()
        val renewals = Regex("connection renewed: first sound after \\d+ ms, connected").findAll(log).count()
        Log.i(LOG_TAG, "muted through $renewals renewals: on the screen $heard, from the service $words, states $states")
        assertTrue("renewed at least twice: $log", renewals >= 2)
        val plays = SessionTimes.playsAfter(log, "renewal")
        assertTrue("early warning: a renewal took longer than ${SessionTimes.PLAYS_WITHIN_MS} ms to play, close to the detection time, after which it is an outage: $plays ms, log: $log", plays.isNotEmpty() && plays.all { it < SessionTimes.PLAYS_WITHIN_MS })
        SessionTimes.assertPlayedSoonAfterSound(log, "renewal")
        assertFalse("no outage: $log", "-> INTERRUPTED" in log)
        assertEquals("the service kept the words through every renewal: $log", setOf(muted), words)
        assertEquals("the headline kept its words through every renewal: $log", setOf(muted), heard)
        assertEquals("the state stayed connected for the user: $log", setOf(WatchdogState.CONNECTED), states)
    }

    /** What TalkBack reads of the headline, which stays a polite live region. */
    private fun spoken(): List<String> {
        val node = compose.onNodeWithTag("home_state").fetchSemanticsNode().config
        assertEquals("a live region", LiveRegionMode.Polite, node.getOrNull(SemanticsProperties.LiveRegion))
        return node.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val LOG_TAG = "RenewalUnnoticedE2eTest"

        /**
         * The default detection time: a renewal that took longer would be an outage. Issue #179:
         * a renewal completes once the new session plays, since issue #280 at the latest 250 ms
         * after its sound is ready (SessionTimes); that it stays within its bound is checked by itself.
         */
        val QUICK = AppSettings(detectionTimeSeconds = SessionTimes.DETECTION_S, maxReconnectDelaySeconds = 5)

        /** Renewed every 5 s, while the test watches the headline for three of them and more. */
        const val RENEW_MS = 5_000L
        const val LIMIT_MS = 30_000L
        const val WATCH_MS = 17_000L

        const val CONNECT_MS = 30_000L
        const val UI_MS = 10_000L
        const val POLL_MS = 100L
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
