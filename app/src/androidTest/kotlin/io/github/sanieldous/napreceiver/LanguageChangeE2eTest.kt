package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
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
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #230: a parent who changes the language of the app at night, under Settings -> Apps ->
 * App languages, must not stop the sound or the alarm. Against the test camera of
 * `e2e/start-camera.sh`, through a [TcpRelay] for the alarm; detection time and grace period are
 * the shortest the settings allow (T3), as in [OutageE2eTest].
 */
@RunWith(AndroidJUnit4::class)
class LanguageChangeE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var alarmScreen: ActivityScenario<AlarmActivity>? = null

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        AppLanguage.reset()
        Cleanup.clearStores(context)
        SettingsStore(context).save(SHORT)
        // O8: these tests begin on the home screen, past the guided first start.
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
                alarmScreen?.close()
                scenario?.close()
            } finally {
                try {
                    // The other tests of the shard run in the emulator's language; this waits for it.
                    AppLanguage.reset()
                } finally {
                    Cleanup.clearStores(context)
                    notifications.cancelAll()
                    MonitorMode.notice = ""
                }
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * Monitoring runs with the screen closed, as at night, and the language of the app changes:
     * the same service goes on, the state stays connected past the detection time without an
     * outage or an alarm, and the test tone keeps arriving. The channels take the new language.
     */
    @Test
    fun monitoringGoesOnWhenTheLanguageOfTheAppChanges() {
        val language = AppLanguage.others().first()
        startConnected()
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs in TONE_LEVEL_DBFS }
        // Night: the app is not on screen, only the service runs.
        scenario?.close()
        scenario = null
        val service = runningService()
        DiagnosticLog.clear()
        val buffersBefore = meter.totalBuffers

        AppLanguage.use(language)
        holdsFor("monitoring stays connected", DETECTION_MS + WATCH_MARGIN_MS) {
            MonitorMode.state == WatchdogState.CONNECTED && !MonitorMode.alarm
        }

        assertEquals("the same service runs, not one started anew", service, runningService())
        assertSame("the same service publishes the level meter", meter, MonitorMode.levelMeter)
        assertTrue("audio was decoded after the change", meter.totalBuffers > buffersBefore)
        waitUntil("the tone still arrives", UI_MS) { meter.probeDbfs in TONE_LEVEL_DBFS }
        assertFalse("no outage after the change: ${DiagnosticLog.text()}", "-> INTERRUPTED" in DiagnosticLog.text())
        assertFalse(MonitorMode.alarmSounding)
        // L3: the service names the channels in the new language, without a screen of the app.
        val alarmChannel = AppLanguage.words(language).getString(R.string.channel_alarm)
        waitUntil("the alarm channel is named in $language", UI_MS) { AppLanguage.channelName(NotificationChannels.ALARM) == alarmChannel }
    }

    /**
     * The alarm sounds and its screen is open when the language of the app changes: the screen is
     * built anew in that language and still offers to acknowledge; the alarm sound goes on, from
     * the same service, and nothing acknowledges it.
     */
    @Test
    fun anAlarmGoesOnWhenTheLanguageOfTheAppChanges() {
        val language = AppLanguage.others().first()
        val words = AppLanguage.words(language)
        startConnected()
        relay().cut()
        waitUntil("the alarm", GRACE_MS + DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.ALARM }
        waitUntil("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
        waitUntil("the alarm sound plays as an alarm", UI_MS) { alarmPlays() }
        alarmScreen = ActivityScenario.launch(AlarmActivity::class.java)
        waitUntil("the alarm screen shows", UI_MS) {
            compose.onAllNodesWithTag("alarm_acknowledge").fetchSemanticsNodes().isNotEmpty()
        }
        val service = runningService()

        AppLanguage.use(language)
        waitUntil("the alarm screen speaks $language", UI_MS) {
            runCatching {
                compose.onNodeWithTag("alarm_acknowledge").assertTextEquals(words.getString(R.string.action_acknowledge))
            }.isSuccess
        }
        holdsFor("the alarm goes on", ALARM_WATCH_MS) {
            MonitorMode.state == WatchdogState.ALARM && MonitorMode.alarmSounding && MonitorMode.alarm && alarmPlays()
        }
        assertEquals("the alarm screen is still open", Lifecycle.State.RESUMED, checkNotNull(alarmScreen).state)
        assertEquals("the same service runs, not one started anew", service, runningService())
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    private fun alarmPlays(): Boolean =
        context.getSystemService(AudioManager::class.java).activePlaybackConfigurations
            .any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    /**
     * The process and start time of the running monitoring service: a service that Android ended
     * and started anew, or a new process, would differ.
     */
    // getRunningServices is deprecated for the services of other apps; an app still gets its own.
    @Suppress("DEPRECATION")
    private fun runningService(): Pair<Int, Long> {
        val info = context.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
            .single { it.service.className == MonitorService::class.java.name }
        return info.pid to info.activeSince
    }

    /** Checks [condition] every [POLL_MS] for [durationMs]; fails at the first time it does not hold. */
    private fun holdsFor(what: String, durationMs: Long, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + durationMs
        while (SystemClock.elapsedRealtime() < end) {
            if (!condition()) {
                throw AssertionError(
                    "$what did not hold: state ${MonitorMode.state}, alarm ${MonitorMode.alarm}, " +
                        "sounding ${MonitorMode.alarmSounding}, watchdog \"${MonitorMode.watchdogText}\"\n${DiagnosticLog.text()}",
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
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val DETECTION_MS = 3_000L
        const val GRACE_MS = 10_000L
        const val SLOW_MARGIN_MS = 15_000L

        /** Past the detection time, with ticks of the watchdog to spare. */
        const val WATCH_MARGIN_MS = 7_000L

        /** Long enough for a screen built anew to have acknowledged, or the sound to have ended. */
        const val ALARM_WATCH_MS = 6_000L
        const val UI_MS = 15_000L
        const val POLL_MS = 100L
        const val TEST_TONE_HZ = 1000.0

        /** ffmpeg's sine source has an amplitude of 1/8, which is -18 dBFS. */
        val TONE_LEVEL_DBFS = -24.0..-12.0
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
