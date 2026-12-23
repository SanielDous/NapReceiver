package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.AlarmPlayer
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
 * Decision of 22.12.2026 (issue #261, point 6) and review finding O3/O4: the alarm of a real outage
 * whose tone cannot be started. Before, the service said "the alarm sounds" whatever the player
 * returned, nothing looked again, and the tone never came. Now the alarm runs on, the phone
 * vibrates, the alarm screen says that the tone does not play, and the tone is started again until
 * it plays. "Plays" is read from Android's list of active players with the usage of an alarm, not
 * from a flag of the app.
 */
@RunWith(AndroidJUnit4::class)
class AlarmToneE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var alarmScreen: ActivityScenario<AlarmActivity>? = null

    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        AlarmPlayer.failingTonesForTests = 0
        Cleanup.clearStores(context)
        SettingsStore(context).save(SHORT)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        try {
            AlarmPlayer.failingTonesForTests = 0
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
                alarmScreen?.close()
                scenario?.close()
            } finally {
                Cleanup.clearStores(context)
                context.getSystemService(NotificationManager::class.java).cancelAll()
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The alarm's tone fails to start, and its first new starts fail as well. The alarm runs on
     * and says so honestly (log, state, alarm screen); a minute later the app starts the tone
     * again, it plays, the screen stops saying it is missing, and acknowledging silences it.
     */
    @Test
    fun anAlarmWhoseToneCannotStartSaysSoAndStartsItLater() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        // The start of the tone and its three quick new starts fail; the one a minute later plays.
        AlarmPlayer.failingTonesForTests = 1 + AlarmToneCheck.QUICK_ATTEMPTS

        relay().cut()
        waitUntil("the alarm", ALARM_MS) { MonitorMode.state == WatchdogState.ALARM && MonitorMode.alarmSounding }
        val alarmAt = SystemClock.elapsedRealtime()
        waitUntil("the service says whether it found an alarm sound", UI_MS) { "sound available=" in DiagnosticLog.text() }
        assertTrue("the service says honestly that no sound started: ${log()}", "sound available=false" in DiagnosticLog.text())
        waitUntil("the tone is reported missing", UI_MS) { MonitorMode.alarmToneMissing }
        assertFalse("no alarm player is active: ${players()}", alarmPlays())

        alarmScreen = ActivityScenario.launch(AlarmActivity::class.java)
        waitUntil("the alarm screen says that the tone does not play", UI_MS) {
            runCatching { compose.onAllNodesWithTag("alarm_tone_missing").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
        compose.onNodeWithTag("alarm_tone_missing").assertIsDisplayed()
        waitUntil("the quick new starts are tried and logged", UI_MS) {
            DiagnosticLog.text().lines().count { "starting it again" in it } >= AlarmToneCheck.QUICK_ATTEMPTS
        }
        assertTrue("the alarm still runs while its tone is missing", MonitorMode.alarmSounding && MonitorMode.alarmToneMissing)

        waitUntil("the tone is started again and plays", AlarmToneCheck.SLOW_ATTEMPT_MS + RESTART_MARGIN_MS) { alarmPlays() }
        assertTrue(
            "the late start came about a minute after the alarm, not by itself earlier",
            SystemClock.elapsedRealtime() - alarmAt >= AlarmToneCheck.SLOW_ATTEMPT_MS - TIMING_SLACK_MS,
        )
        waitUntil("the check confirms the tone", UI_MS) { !MonitorMode.alarmToneMissing }
        // A minute without a touch: the emulator's screen may have gone off and taken the alarm
        // screen out of the resumed state, where the test cannot read it. Someone woken looks at it.
        Phone.screenOnAndUnlocked()
        var problem = "none"
        try {
            waitUntil("the alarm screen no longer says the tone is missing", UI_MS) {
                runCatching { compose.onAllNodesWithTag("alarm_tone_missing").fetchSemanticsNodes().isEmpty() }
                    .onFailure { problem = it.toString() }
                    .getOrDefault(false)
            }
        } catch (timeout: AssertionError) {
            throw AssertionError("${timeout.message}\nlast problem reading the screen: $problem; alarm screen ${alarmScreen?.state}")
        }
        assertTrue("the log says the tone plays again: ${log()}", "alarm sound plays again" in DiagnosticLog.text())

        context.startService(MonitorService.acknowledgeIntent(context))
        waitUntil("acknowledged", UI_MS) { !MonitorMode.alarmSounding }
        waitUntil("the alarm tone has stopped: ${players()}", UI_MS) { !alarmPlays() }
        assertFalse(MonitorMode.alarmToneMissing)
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun alarmPlays(): Boolean =
        context.getSystemService(AudioManager::class.java).activePlaybackConfigurations
            .any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    private fun players(): String =
        context.getSystemService(AudioManager::class.java).activePlaybackConfigurations.joinToString("\n") { it.toString() }

    private fun log(): String = DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n")

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError("Timed out after $timeoutMs ms waiting until $what.\n${log()}")
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val CONNECT_MS = 30_000L

        /** Detection time and grace period, with a generous margin for slow runners. */
        const val ALARM_MS = 45_000L
        const val UI_MS = 10_000L

        /** The slow new start comes at the first check after the minute: up to one interval later. */
        const val RESTART_MARGIN_MS = AlarmToneCheck.INTERVAL_MS + 10_000L
        const val TIMING_SLACK_MS = 2_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
    }
}
