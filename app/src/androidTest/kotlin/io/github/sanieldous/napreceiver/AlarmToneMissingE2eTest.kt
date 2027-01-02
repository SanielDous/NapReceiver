package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneCheck
import io.github.sanieldous.napreceiver.core.alarm.TestAlarm
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.AlarmPlayer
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
 * F23, issue #326 (owner decision of 24.12.2026): the sentence that the alarm tone is not heard
 * stands not only on the alarm screen. The home screen says it during an alarm and the test alarm,
 * and the alarm notification carries it as a line, written in when the tone goes missing and taken
 * out when it plays again, each time without alerting again. The tone is made to fail through the
 * debug seam [AlarmPlayer.failingTonesForTests], as in [AlarmToneE2eTest] (PR #281); a mode that
 * silences alarms is switched on with Android's own command, as in [DeviceNotesE2eTest]. "Plays"
 * is the app's own check. The phone is in use and the app in front, so Android shows the
 * notification at the top and the home screen stays (AlarmScreenE2eTest), except where a test
 * locks the phone itself.
 */
@RunWith(AndroidJUnit4::class)
class AlarmToneMissingE2eTest {

    /** Outermost: a failed tear-down never hides the test's own failure in the report. */
    @get:Rule(order = Int.MIN_VALUE)
    val firstFailure = FirstFailureFirst()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private var alarmVolumeBefore = -1

    /** Set when the test allowed the full screen intent itself; taken back at the end. */
    private var fullScreenAllowedByTest = false

    /** Set when the test switched the lock screen on (without a PIN); switched off again at the end. */
    private var lockScreenOnByTest = false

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
        setDnd("off", NotificationManager.INTERRUPTION_FILTER_ALL)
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
            // Whatever happened: "Do not disturb" off, so that no other test runs under it.
            shell("cmd notification set_dnd off")
            Phone.screenOnAndUnlocked()
        } finally {
            if (lockScreenOnByTest) Phone.shell("locksettings set-disabled true")
            try {
                AlarmPlayer.failingTonesForTests = 0
                MonitorService.refuseForegroundForTests = false
                MonitorService.loseAlarmRewritesForTests = 0
                if (MonitorMode.testAlarmSounding) context.startService(MonitorService.acknowledgeTestIntent(context))
                // The alarm that says monitoring ended has no monitoring to stop.
                if (MonitorMode.alarmSounding && MonitorMode.state == WatchdogState.OFF) {
                    context.startService(MonitorService.acknowledgeIntent(context))
                    Phone.waitFor("the alarm is acknowledged", UI_MS) { !MonitorMode.alarmSounding }
                }
                Cleanup.stopMonitoring(context)
            } finally {
                try {
                    relay?.close()
                    Cleanup.closeScreens(scenario)
                    if (fullScreenAllowedByTest) Phone.shell("appops set ${context.packageName} $FULL_SCREEN_OP default")
                } finally {
                    Cleanup.clearStores(context)
                    notifications.cancelAll()
                    MonitorMode.notice = ""
                    if (alarmVolumeBefore >= 0) audio.setStreamVolume(AudioManager.STREAM_ALARM, alarmVolumeBefore, 0)
                }
            }
        }
        Phone.waitFor("the test alarm is over", UI_MS) { !MonitorMode.testAlarmSounding }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The alarm of a real outage cannot start its tone. The home screen says so on the card of the
     * alarm, and the alarm notification has the sentence as a line. Then the phone is locked and
     * dark, as at night after a look at the alarm. Once the tone plays after all, the line leaves
     * the notification, while the notification of the alarm stays: the rewrite may alert only once
     * (Android's flag for it is set), and it neither turns the screen on nor opens the alarm screen
     * again, though the full screen intent is allowed. Unlocked, the home screen has lost the line.
     *
     * Fails on main: the home screen has no such line ("home_alarm_tone_missing" never appears),
     * and the notification's text is the cause alone.
     */
    @Test
    fun aRealAlarmWithoutItsToneSaysSoAndTheLineGoesSilentlyWhenTheTonePlays() {
        allowFullScreen()
        useLockScreen()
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
        waitForTexts("the alarm notification says the tone is missing") { texts -> texts.all { sentence in it } }

        // Night again: no alarm screen, the screen dark and locked. While the phone was in use, the
        // alarm came as a heads-up; Android opens the alarm screen of such a notification by itself
        // once the screen goes off (both CI runs of this test: within 0.1 s of the screen going off,
        // with no new post of the app in between; other Android versions may not). That is wanted
        // for the alarm. The test closes that screen and lets the phone go dark again, until it
        // stays dark and without the alarm screen for a while: the state the rewrite below must
        // leave alone, and there no second chance is given.
        var dark = false
        var tries = 0
        while (!dark && tries < DARK_TRIES) {
            tries++
            // Android opens that screen while the screen comes on and the lock screen moves aside
            // for it; a finish asked in that moment did not take until the phone was unlocked
            // (CI run 51588141339: no pause of the screen for 10 s, the lock screen still turning
            // to "occluded"). So the move is let finish before the screen is closed.
            if (tries > 1) SystemClock.sleep(OCCLUDE_SETTLE_MS)
            Phone.finishAll(AlarmActivity::class.java)
            Phone.waitFor("the alarm screen is closed", UI_MS) { Phone.resumed<AlarmActivity>() == null }
            // Not Phone.screenOff(), which waits to see the screen off: Android may open the alarm
            // screen, and turn the screen on for it, before the first look (CI run 52750393805:
            // under 0.2 s after the screen went off). Then this try is over, like any other that
            // ends with the alarm screen.
            Phone.shell("input keyevent KEYCODE_SLEEP")
            Phone.waitFor("the screen is off, or the alarm screen opened by itself", UI_MS) {
                !Phone.interactive() || Phone.resumed<AlarmActivity>() != null
            }
            Phone.waitFor("the lock screen is shown", LOCK_MS) { Phone.keyguardLocked() }
            dark = staysDark(QUIET_MS)
        }
        // Two tries are the rule: on the first the screen goes off for the first time since the
        // heads-up, and Android turns it into the alarm screen (above); on the second the phone
        // stays dark. A third would mean Android woke the phone once more (CI run 51584082136: 2).
        Log.i(TAG, "dark and without the alarm screen after $tries of $DARK_TRIES tries: $dark")
        assertTrue("the phone stays dark and without the alarm screen before the tone plays ($tries tries)", dark)

        // The tone may play from now on: the next start plays it, at the latest after the minute.
        AlarmPlayer.failingTonesForTests = 0
        Phone.waitFor("the tone plays again", AlarmToneCheck.SLOW_ATTEMPT_MS + RESTART_MARGIN_MS) { !MonitorMode.alarmToneMissing }
        assertTrue("the alarm still sounds", MonitorMode.alarmSounding)
        waitForTexts("the line leaves the alarm notification") { texts -> texts.none { sentence in it } }
        assertTrue("the rewritten notification may alert only once", onlyAlertsOnce())
        // A rewrite that alerted again would turn the screen on and open the alarm screen at once.
        val quietUntil = SystemClock.elapsedRealtime() + QUIET_MS
        while (SystemClock.elapsedRealtime() < quietUntil) {
            assertFalse("the rewrite turned the screen on", Phone.interactive())
            assertTrue("the rewrite opened the alarm screen again", Phone.resumed<AlarmActivity>() == null)
            SystemClock.sleep(POLL_MS)
        }

        Phone.screenOnAndUnlocked()
        compose.waitUntil(UI_MS) { homeLine() == null }
        context.startService(MonitorService.acknowledgeIntent(context))
        Phone.waitFor("acknowledged", UI_MS) { !MonitorMode.alarmSounding }
        // Monitoring goes on after the acknowledge, and with it the service and its tick: the
        // notification of the alarm must not come back from there (review of PR #344, round 2).
        assertTrue("monitoring goes on after the acknowledge", MonitorMode.state != WatchdogState.OFF)
        assertAlarmNotificationStaysGone()
    }

    /**
     * O12: a test alarm whose tone cannot start. Its notification is posted before the tone starts
     * and gets the line written in afterwards, without alerting again; the home screen says it as
     * well. Acknowledged while no check ever saw the tone play, its end says that it only vibrated.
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
        waitForTexts("the notification of the test says the tone is missing") { texts -> texts.all { sentence in it } }
        assertTrue(
            "the notification is the test's own: ${alarmTexts()}",
            alarmTexts().all { context.getString(R.string.test_alarm_text) in it },
        )
        assertTrue("the line was written in without alerting again", onlyAlertsOnce())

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

    /**
     * F23: the tone of a test alarm fails at its start and at the first quick new starts, and the
     * last quick one plays. The line stands on the home screen and in the notification while the
     * tone is missing and goes from both once the check sees it play, while the test still
     * sounds. Acknowledged then, the end says nothing about the tone: it played at the end.
     */
    @Test
    fun theLineGoesWhenTheToneOfATestAlarmPlaysAfterAll() {
        // The start and all quick new starts but the last fail; that one plays.
        AlarmPlayer.failingTonesForTests = AlarmToneCheck.QUICK_ATTEMPTS
        val endsBefore = MonitorMode.testAlarmEnded?.number ?: 0
        context.startService(MonitorService.testAlarmIntent(context))
        Phone.waitFor("the test alarm sounds", UI_MS) { MonitorMode.testAlarmSounding }
        val sentence = context.getString(R.string.alarm_tone_missing)
        // Missing from the failed start until the check after the last quick start, about 8 s.
        compose.waitUntil(UI_MS) { homeLine() == sentence }

        Phone.waitFor("the tone plays after all", QUICK_PLAY_MS) { !MonitorMode.alarmToneMissing && AlarmPlayer.failingTonesForTests == 0 }
        assertTrue("the test still sounds", MonitorMode.testAlarmSounding)
        compose.waitUntil(UI_MS) { homeLine() == null }
        waitForTexts("the line leaves the notification") { texts -> texts.none { sentence in it } }
        assertTrue("the line was taken out without alerting again", onlyAlertsOnce())

        context.startService(MonitorService.acknowledgeTestIntent(context))
        Phone.waitFor("the test alarm is over", UI_MS) { !MonitorMode.testAlarmSounding }
        val ended = checkNotNull(MonitorMode.testAlarmEnded)
        assertTrue("a new end", ended.number > endsBefore)
        assertEquals("the tone played at the end", TestAlarm.ToneAtEnd.PLAYING, ended.tone)
    }

    /**
     * Review of PR #344, round 2: should Android refuse the rewrite through startForeground of a
     * test alarm that stands in front, the plain way still takes the line out, and the refusal is
     * logged once for the alarm, not at every look of the tick.
     */
    @Test
    fun aRefusedRewriteInFrontStillTakesTheLineOutAndIsLoggedOnce() {
        AlarmPlayer.failingTonesForTests = AlarmToneCheck.QUICK_ATTEMPTS
        context.startService(MonitorService.testAlarmIntent(context))
        Phone.waitFor("the test alarm sounds", UI_MS) { MonitorMode.testAlarmSounding }
        val sentence = context.getString(R.string.alarm_tone_missing)
        waitForTexts("the notification of the test says the tone is missing") { texts -> texts.all { sentence in it } }
        MonitorService.refuseForegroundForTests = true

        Phone.waitFor("the tone plays after all", QUICK_PLAY_MS) { !MonitorMode.alarmToneMissing && AlarmPlayer.failingTonesForTests == 0 }
        waitForTexts("the line leaves the notification") { texts -> texts.none { sentence in it } }
        assertTrue("the line was taken out without alerting again", onlyAlertsOnce())
        // A few looks of the tick more: the refusal is not tried and logged again.
        SystemClock.sleep(STAYS_GONE_MS)
        val refusals = DiagnosticLog.text().split("not allowed to go in front").size - 1
        assertEquals("the refusal is logged once: ${DiagnosticLog.text()}", 1, refusals)
        assertTrue("the test still sounds", MonitorMode.testAlarmSounding)

        MonitorService.refuseForegroundForTests = false
        context.startService(MonitorService.acknowledgeTestIntent(context))
        Phone.waitFor("the test alarm is over", UI_MS) { !MonitorMode.testAlarmSounding }
        assertAlarmNotificationStaysGone()
    }

    /**
     * Issue #414: Android can lose a rewrite of the alarm notification without telling the app (two
     * calls of startForeground within milliseconds, or more than about five posts a second). The
     * service looks at what Android lists and writes it again: the line comes although its first
     * rewrite was lost, and leaves although that rewrite was lost too, each time without alerting
     * again. The log says so each time, at most five times in a row (a slow system may list a
     * repair later than the next look, which then writes it once more), and nothing is written
     * again once Android lists the words that were written.
     *
     * Fails before the fix: the line never comes; the app takes it for shown.
     */
    @Test
    fun aLostRewriteOfTheAlarmNotificationIsWrittenAgain() {
        AlarmPlayer.failingTonesForTests = AlarmToneCheck.QUICK_ATTEMPTS
        MonitorService.loseAlarmRewritesForTests = 1
        context.startService(MonitorService.testAlarmIntent(context))
        Phone.waitFor("the test alarm sounds", UI_MS) { MonitorMode.testAlarmSounding }
        val sentence = context.getString(R.string.alarm_tone_missing)
        waitForTexts("the notification of the test says the tone is missing") { texts -> texts.all { sentence in it } }
        assertEquals("the first rewrite was lost", 0, MonitorService.loseAlarmRewritesForTests)
        val first = repairs()
        assertTrue("the first lost rewrite was written again:\n${DiagnosticLog.text()}", first.isNotEmpty())
        assertTrue("the line was written in without alerting again", onlyAlertsOnce())

        MonitorService.loseAlarmRewritesForTests = 1
        Phone.waitFor("the tone plays after all", QUICK_PLAY_MS) { !MonitorMode.alarmToneMissing && AlarmPlayer.failingTonesForTests == 0 }
        waitForTexts("the line leaves the notification") { texts -> texts.none { sentence in it } }
        assertEquals("the second rewrite was lost", 0, MonitorService.loseAlarmRewritesForTests)
        assertTrue("the line was taken out without alerting again", onlyAlertsOnce())
        val both = repairs()
        assertTrue("the second lost rewrite was written again:\n${DiagnosticLog.text()}", both.size > first.size)
        assertTrue("at most five times in a row: $both", both.all { it in 1..5 })
        // A few looks of the tick more: Android lists what was written, so nothing is written again.
        SystemClock.sleep(STAYS_GONE_MS)
        assertEquals("nothing is written again once the words agree:\n${DiagnosticLog.text()}", both, repairs())

        context.startService(MonitorService.acknowledgeTestIntent(context))
        Phone.waitFor("the test alarm is over", UI_MS) { !MonitorMode.testAlarmSounding }
        assertAlarmNotificationStaysGone()
    }

    /**
     * Review of PR #284, S1, for the new places: a test alarm under total silence, which silences
     * alarms. Android starts no tone and drops the vibration. The home screen and the notification
     * name the mode with the sentence of the alarm screen, not "the alarm volume is off, the phone
     * vibrates"; the end of the test says that it neither rang nor vibrated.
     */
    @Test
    fun aTestAlarmUnderAModeThatSilencesAlarmsNamesTheModeEverywhere() {
        setDnd("on", NotificationManager.INTERRUPTION_FILTER_NONE)
        val endsBefore = MonitorMode.testAlarmEnded?.number ?: 0
        context.startService(MonitorService.testAlarmIntent(context))
        Phone.waitFor("the test alarm sounds", UI_MS) { MonitorMode.testAlarmSounding }
        val sentence = context.getString(R.string.alarm_tone_missing_dnd)

        compose.waitUntil(UI_MS) { homeLine() == sentence }
        waitForTexts("the notification of the test names the mode") { texts -> texts.all { sentence in it } }
        val volumeZero = context.getString(R.string.alarm_tone_missing_volume_zero)
        assertTrue("no word of the alarm volume: ${alarmTexts()}", alarmTexts().none { volumeZero in it })

        context.startService(MonitorService.acknowledgeTestIntent(context))
        Phone.waitFor("the test alarm is over", UI_MS) { !MonitorMode.testAlarmSounding }
        val ended = checkNotNull(MonitorMode.testAlarmEnded)
        assertTrue("a new end", ended.number > endsBefore)
        assertEquals(TestAlarm.ToneAtEnd.SILENCED_BY_MODE, ended.tone)
        compose.waitUntil(UI_MS) { homeLine() == null }
        // The mode still silences alarms, so the sentence would still be chosen: the notification
        // must not come back from the tick that looks once a second (review of PR #344, S5).
        assertAlarmNotificationStaysGone()
    }

    /**
     * F23 (review of PR #357): the test alarm under a mode that silences alarms, with monitoring
     * off. The home screen has no note of #284 then, so the card's sentence naming the mode has
     * its own button "Einstellung öffnen" below it, the only way to the mode on the screen; a tap
     * opens Android's page for the mode, as on the alarm screen.
     */
    @Test
    fun duringATestAlarmUnderAModeTheHomeScreenOpensAndroidsPageForTheMode() {
        setDnd("on", NotificationManager.INTERRUPTION_FILTER_NONE)
        context.startService(MonitorService.testAlarmIntent(context))
        Phone.waitFor("the test alarm sounds", UI_MS) { MonitorMode.testAlarmSounding }
        compose.waitUntil(UI_MS) { homeLine() == context.getString(R.string.alarm_tone_missing_dnd) }
        compose.waitUntil(UI_MS) { tagCount("home_alarm_tone_missing_open_dnd") == 1 }
        assertEquals("no second way to the mode", 0, tagCount("home_open_dnd"))
        assertTrue("Android's page is not in front before the tap", !settingsInFront())

        compose.onNodeWithTag("home_alarm_tone_missing_open_dnd").performScrollTo().performClick()
        Phone.waitFor("Android's settings come to the front", UI_MS) { settingsInFront() }
        assertTrue("the test still sounds", MonitorMode.testAlarmSounding)
        // Back to the app, as the user would go; the test alarm is acknowledged in tearDown.
        Phone.shell("input keyevent KEYCODE_BACK")
    }

    /**
     * F23 (review of PR #344, S5): a mode that silences alarms ends while the test alarm sounds.
     * The sentence naming the mode leaves the home screen and the notification, which is written
     * again without alerting; nothing about the mode stays. Tone and vibration, which the mode
     * kept away from the start, both come (issue #183).
     */
    @Test
    fun theSentenceAboutTheModeGoesWhenTheModeEndsDuringTheAlarm() {
        setDnd("on", NotificationManager.INTERRUPTION_FILTER_NONE)
        context.startService(MonitorService.testAlarmIntent(context))
        Phone.waitFor("the test alarm sounds", UI_MS) { MonitorMode.testAlarmSounding }
        val sentence = context.getString(R.string.alarm_tone_missing_dnd)
        compose.waitUntil(UI_MS) { homeLine() == sentence }
        waitForTexts("the notification of the test names the mode") { texts -> texts.all { sentence in it } }

        setDnd("off", NotificationManager.INTERRUPTION_FILTER_ALL)
        compose.waitUntil(UI_MS) { homeLine() != sentence }
        waitForTexts("the mode leaves the notification") { texts -> texts.none { sentence in it } }
        assertTrue("the test still sounds", MonitorMode.testAlarmSounding)
        assertTrue("the mode was taken out without alerting again", onlyAlertsOnce())
        Phone.waitFor("the phone vibrates after the mode", UI_MS) { Phone.alarmVibrates() }
        Phone.waitFor("the tone plays after the mode", AlarmToneCheck.INTERVAL_MS + UI_MS) { Phone.alarmSoundPlays() }

        context.startService(MonitorService.acknowledgeTestIntent(context))
        Phone.waitFor("the test alarm is over", UI_MS) { !MonitorMode.testAlarmSounding }
        assertAlarmNotificationStaysGone()
    }

    /**
     * F41 with F23 (review of PR #344, S5): the alarm that says monitoring ended, the one a sleeping
     * user hears after the process died and could not be resumed, cannot start its tone. The
     * service stands in front with its notification, which carries the sentence; once the tone
     * plays after all, the line leaves it without alerting again. After the acknowledge it stays
     * gone, also over several looks of the tick.
     */
    @Test
    fun theAlarmThatSaysMonitoringEndedSaysWhenItsToneDoesNotPlay() =
        theEndedAlarmSaysWhenItsToneDoesNotPlay(refuseRewrite = false)

    /** The same where Android refuses the rewrite through startForeground: the plain way takes the id of this alarm too (issue #395). */
    @Test
    fun theAlarmThatSaysMonitoringEndedIsRewrittenAlsoWhenAndroidRefusesTheFront() =
        theEndedAlarmSaysWhenItsToneDoesNotPlay(refuseRewrite = true)

    private fun theEndedAlarmSaysWhenItsToneDoesNotPlay(refuseRewrite: Boolean) {
        // The start and all quick new starts but the last fail; that one plays.
        AlarmPlayer.failingTonesForTests = AlarmToneCheck.QUICK_ATTEMPTS
        // A run of a camera that is no longer stored: it cannot be resumed (ResumeAfterDeathTest).
        MonitoringMarker(context).startRun("deleted", SystemClock.elapsedRealtime() - 2_000)
        context.startService(Intent(context, MonitorService::class.java).setAction(MonitorService.ACTION_RESTARTED_FOR_TESTS))
        Phone.waitFor("the alarm sounds", UI_MS) { MonitorMode.alarmSounding }
        assertEquals(context.getString(R.string.alarm_title_ended), MonitorMode.alarmTitle)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        val sentence = context.getString(R.string.alarm_tone_missing)
        waitForTexts("the notification says the tone is missing") { texts -> texts.all { sentence in it } }
        MonitorService.refuseForegroundForTests = refuseRewrite

        Phone.waitFor("the tone plays after all", QUICK_PLAY_MS) { !MonitorMode.alarmToneMissing && AlarmPlayer.failingTonesForTests == 0 }
        assertTrue("the alarm still sounds", MonitorMode.alarmSounding)
        waitForTexts("the line leaves the notification") { texts -> texts.none { sentence in it } }
        assertTrue("the line was taken out without alerting again", onlyAlertsOnce())
        // Rewritten in its place, not beside it under the id of an alarm of monitoring (issue #395).
        val alarm = notifications.activeNotifications.filter { AppGroups.isTheAlarm(it) }.singleOrNull()
        assertTrue("one alarm notification:\n${AppGroups.shown(notifications)}", alarm != null && AppGroups.isTheEndedAlarm(alarm))

        context.startService(MonitorService.acknowledgeIntent(context))
        Phone.waitFor("acknowledged", UI_MS) { !MonitorMode.alarmSounding }
        assertAlarmNotificationStaysGone()
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    /** The text of the line on the home screen, or null while there is none. */
    private fun homeLine(): String? = runCatching {
        compose.onAllNodesWithTag("home_alarm_tone_missing").fetchSemanticsNodes()
            .firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
    }.getOrNull()

    private fun tagCount(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    /** An activity of Android's settings app is the resumed one, as the activity manager lists it. */
    private fun settingsInFront(): Boolean =
        Phone.shell("dumpsys activity activities").lineSequence()
            .filter { "ResumedActivity" in it }
            .any { "com.android.settings" in it }

    /** The alarm notification of the service; not the notice that monitoring ended (F41), which has an id of its own. */
    private fun alarmNotification(): Notification? =
        notifications.activeNotifications
            .firstOrNull { AppGroups.isTheAlarm(it) }
            ?.notification

    /** The alarm notification is gone and stays so for longer than two looks of the tick of the service. */
    private fun assertAlarmNotificationStaysGone() {
        Phone.waitFor("the alarm notification is gone", UI_MS) { alarmNotification() == null }
        val until = SystemClock.elapsedRealtime() + STAYS_GONE_MS
        while (SystemClock.elapsedRealtime() < until) {
            assertTrue("the alarm notification came back: ${alarmTexts()}", alarmNotification() == null)
            SystemClock.sleep(POLL_MS)
        }
    }

    /**
     * The repairs of the alarm notification in the app's log, each with its number in a row. Read on
     * the main thread, where the look and its line belong together.
     */
    private fun repairs(): List<Int> {
        var text = ""
        instrumentation.runOnMainSync { text = DiagnosticLog.text() }
        return Regex("""stands with older words, written again \((\d+)\)""").findAll(text).map { it.groupValues[1].toInt() }.toList()
    }

    /** The short and the long text of the alarm notification; empty while there is none. */
    private fun alarmTexts(): List<String> {
        val extras = alarmNotification()?.extras ?: return emptyList()
        return listOf(Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT).map { extras.getCharSequence(it)?.toString().orEmpty() }
    }

    /**
     * Waits until the alarm notification stands and its texts meet [condition]. A failure shows
     * how they are at the end of the wait, every notification of the app and the log of the app
     * (issue #414: the message used to show the texts from before the wait).
     */
    private fun waitForTexts(what: String, condition: (List<String>) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + UI_MS
        var texts = alarmTexts()
        while (texts.isEmpty() || !condition(texts)) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw AssertionError(
                    "Timed out after $UI_MS ms waiting until $what. The texts of the alarm notification now: $texts\n" +
                        "tone missing: ${MonitorMode.alarmToneMissing}, alarm volume: ${audio.getStreamVolume(AudioManager.STREAM_ALARM)}, " +
                        "filter: ${notifications.currentInterruptionFilter}\n" +
                        "Listed:\n${AppGroups.shown(notifications)}\nLog of the app:\n${DiagnosticLog.text()}",
                )
            }
            SystemClock.sleep(POLL_MS)
            texts = alarmTexts()
        }
    }

    /** Whether the screen stays off and the alarm screen closed for [ms]; false at the first sign of either. */
    private fun staysDark(ms: Long): Boolean {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) {
            if (Phone.interactive() || Phone.resumed<AlarmActivity>() != null) return false
            SystemClock.sleep(POLL_MS)
        }
        return true
    }

    /** The alarm notification as it stands now carries Android's flag to alert only once. */
    private fun onlyAlertsOnce(): Boolean =
        alarmNotification()?.let { (it.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0 } ?: false

    /**
     * Android 14 and newer let only some apps use the full screen intent; an app installed by adb
     * usually may. Where it may not, the test allows it and takes that back at the end.
     */
    private fun allowFullScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || notifications.canUseFullScreenIntent()) return
        Phone.shell("appops set ${context.packageName} $FULL_SCREEN_OP allow")
        fullScreenAllowedByTest = true
        Phone.waitFor("the full screen intent is allowed", UI_MS) { notifications.canUseFullScreenIntent() }
    }

    /**
     * The pipeline's emulator has the lock screen switched off (`locksettings get-disabled`); the
     * test switches it on, without a PIN, and off again at the end.
     */
    private fun useLockScreen() {
        if (Phone.shell("locksettings get-disabled").trim() != "true") return
        Phone.shell("locksettings set-disabled false")
        lockScreenOnByTest = true
    }

    /** Switches "Do not disturb" with Android's own command and waits until the phone says so. */
    private fun setDnd(mode: String, filter: Int) {
        shell("cmd notification set_dnd $mode")
        Phone.waitFor("do not disturb is $mode", UI_MS) { notifications.currentInterruptionFilter == filter }
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val FULL_SCREEN_OP = "USE_FULL_SCREEN_INTENT"

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val CONNECT_MS = 30_000L
        const val ALARM_MS = 45_000L
        const val UI_MS = 10_000L
        const val LOCK_MS = 5_000L
        const val POLL_MS = 100L

        /** How long after the rewrite the phone must stay dark and without the alarm screen. */
        const val QUIET_MS = 3_000L

        /** How often the phone is sent dark again before the rewrite, should Android wake it. */
        const val DARK_TRIES = 3

        /** Time for the lock screen to make way for the alarm screen Android opened (about 0.5 s in CI). */
        const val OCCLUDE_SETTLE_MS = 2_000L

        /** Longer than two looks of the service's tick (one a second) at the sentence about the tone. */
        const val STAYS_GONE_MS = 3_000L

        const val TAG = "AlarmToneMissingE2e"

        /** The slow new start comes at the first check after the minute: up to one interval later. */
        const val RESTART_MARGIN_MS = AlarmToneCheck.INTERVAL_MS + 10_000L

        /** The last quick new start, its check, and room for a slow runner. */
        const val QUICK_PLAY_MS = (AlarmToneCheck.QUICK_ATTEMPTS + 1) * AlarmToneCheck.CONFIRM_MS + 10_000L

        /** More failing starts than a test can use up. */
        const val MANY_FAILURES = 100
    }
}
