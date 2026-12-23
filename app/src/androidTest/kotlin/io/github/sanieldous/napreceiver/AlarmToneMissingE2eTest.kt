package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck
import io.github.sanieldous.napreceiver.core.alarm.TestAlarm
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.AlarmPlayer
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F23, review of PR #281 (S3, owner question 1): the sentence that the alarm tone does not play
 * stands not only on the alarm screen. The home screen says it during an alarm and the test alarm,
 * and the alarm notification carries it as a line, written in when the tone goes missing and
 * taken out when it plays again. The tone is made to fail through the debug seam
 * [AlarmPlayer.failingTonesForTests]; "plays" is the app's own check, as in [AlarmToneE2eTest].
 * The phone is in use and the app in front, so Android shows the notification at the top and the
 * home screen stays (AlarmScreenE2eTest).
 */
@RunWith(AndroidJUnit4::class)
class AlarmToneMissingE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var alarmVolumeBefore = -1

    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        Phone.screenOnAndUnlocked()
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        AlarmPlayer.failingTonesForTests = 0
        // The sentence for a tone that is missing for another reason than an alarm volume of zero.
        alarmVolumeBefore = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, (audio.getStreamMaxVolume(AudioManager.STREAM_ALARM) + 1) / 2, 0)
        Cleanup.clearStores(context)
        SettingsStore(context).save(SHORT)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        notifications.cancelAll()
        MonitorMode.notice = ""
        DiagnosticLog.clear()
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        try {
            AlarmPlayer.failingTonesForTests = 0
            if (MonitorMode.testAlarmSounding) context.startService(MonitorService.acknowledgeTestIntent(context))
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
                Phone.finishAll(AlarmActivity::class.java)
                scenario?.close()
            } finally {
                Cleanup.clearStores(context)
                notifications.cancelAll()
                MonitorMode.notice = ""
                if (alarmVolumeBefore >= 0) audio.setStreamVolume(AudioManager.STREAM_ALARM, alarmVolumeBefore, 0)
            }
        }
        Phone.waitFor("the test alarm is over", UI_MS) { !MonitorMode.testAlarmSounding }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The alarm of a real outage cannot start its tone. The home screen says so on the card of the
     * alarm, and the alarm notification has the sentence as a line. Once the tone plays, the line
     * leaves both, while the notification of the alarm stays.
     *
     * Fails on main: the home screen has no such line ("home_alarm_tone_missing" never appears),
     * and the notification's text is the cause alone.
     */
    @Test
    fun aRealAlarmWithoutItsToneSaysSoOnTheHomeScreenAndInTheNotification() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        Phone.waitFor("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        AlarmPlayer.failingTonesForTests = MANY_FAILURES

        relay().cut()
        Phone.waitFor("the alarm", ALARM_MS) { MonitorMode.state == WatchdogState.ALARM && MonitorMode.alarmSounding }
        Phone.waitFor("the tone is reported missing", UI_MS) { MonitorMode.alarmToneMissing }
        val sentence = context.getString(R.string.alarm_tone_missing)

        // The screen reads the state in effects whose delays run on the clock of the compose test;
        // only a wait of the compose rule lets that clock go on.
        compose.waitUntil(UI_MS) { homeLine() == sentence }
        Phone.waitFor("the alarm notification says the tone is missing: ${alarmTexts()}", UI_MS) {
            alarmTexts().let { texts -> texts.isNotEmpty() && texts.all { sentence in it } }
        }

        // The tone may play from now on: the next start plays it, at the latest after the minute.
        AlarmPlayer.failingTonesForTests = 0
        Phone.waitFor("the tone plays again", AlarmToneCheck.SLOW_ATTEMPT_MS + RESTART_MARGIN_MS) { !MonitorMode.alarmToneMissing }
        assertTrue("the alarm still sounds", MonitorMode.alarmSounding)
        Phone.waitFor("the line leaves the alarm notification: ${alarmTexts()}", UI_MS) {
            alarmTexts().let { texts -> texts.isNotEmpty() && texts.none { sentence in it } }
        }
        compose.waitUntil(UI_MS) { homeLine() == null }

        context.startService(MonitorService.acknowledgeIntent(context))
        Phone.waitFor("acknowledged", UI_MS) { !MonitorMode.alarmSounding }
    }

    /**
     * O12: a test alarm whose tone cannot start. Its notification is posted before the tone starts
     * and gets the line written in afterwards; the home screen says it as well. Acknowledged while
     * no check ever saw the tone play, its end says that it only vibrated.
     *
     * Fails on main: neither the home screen nor the notification says it, and the end of the test
     * carries nothing about the tone.
     */
    @Test
    fun aTestAlarmWithoutItsToneSaysSoOnTheHomeScreenAndInItsNotification() {
        AlarmPlayer.failingTonesForTests = MANY_FAILURES
        val endsBefore = MonitorMode.testAlarmEnded?.number ?: 0
        context.startService(MonitorService.testAlarmIntent(context))
        Phone.waitFor("the test alarm sounds", UI_MS) { MonitorMode.testAlarmSounding }
        Phone.waitFor("the tone is reported missing", UI_MS) { MonitorMode.alarmToneMissing }
        val sentence = context.getString(R.string.alarm_tone_missing)

        compose.waitUntil(UI_MS) { homeLine() == sentence }
        Phone.waitFor("the notification of the test says the tone is missing: ${alarmTexts()}", UI_MS) {
            alarmTexts().let { texts -> texts.isNotEmpty() && texts.all { sentence in it } }
        }
        assertTrue(
            "the notification is the test's own: ${alarmTexts()}",
            alarmTexts().all { context.getString(R.string.test_alarm_text) in it },
        )

        context.startService(MonitorService.acknowledgeTestIntent(context))
        Phone.waitFor("the test alarm is over", UI_MS) { !MonitorMode.testAlarmSounding }
        val ended = checkNotNull(MonitorMode.testAlarmEnded)
        assertTrue("a new end", ended.number > endsBefore)
        assertEquals(TestAlarm.End.ACKNOWLEDGED, ended.how)
        assertEquals(TestAlarm.ToneAtEnd.NEVER_PLAYED, ended.tone)
        Phone.waitFor("the notification of the test is gone", UI_MS) { alarmNotification() == null }
        compose.waitUntil(UI_MS) { homeLine() == null }
        assertFalse(MonitorMode.alarmToneMissing)
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    /** The text of the line on the home screen, or null while there is none. */
    private fun homeLine(): String? = runCatching {
        compose.onAllNodesWithTag("home_alarm_tone_missing").fetchSemanticsNodes()
            .firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
    }.getOrNull()

    private fun alarmNotification(): Notification? =
        notifications.activeNotifications
            .firstOrNull { it.notification.channelId == NotificationChannels.ALARM }
            ?.notification

    /** The short and the long text of the alarm notification; empty while there is none. */
    private fun alarmTexts(): List<String> {
        val extras = alarmNotification()?.extras ?: return emptyList()
        return listOf(Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT).map { extras.getCharSequence(it)?.toString().orEmpty() }
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val CONNECT_MS = 30_000L
        const val ALARM_MS = 45_000L
        const val UI_MS = 10_000L

        /** The slow new start comes at the first check after the minute: up to one interval later. */
        const val RESTART_MARGIN_MS = AlarmToneCheck.INTERVAL_MS + 10_000L

        /** More failing starts than a test can use up. */
        const val MANY_FAILURES = 100
    }
}
