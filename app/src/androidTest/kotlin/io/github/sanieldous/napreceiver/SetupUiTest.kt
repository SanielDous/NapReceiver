package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.alarm.TestAlarm
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.AlarmPlayer
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import io.github.sanieldous.napreceiver.playback.RestartNotice
import io.github.sanieldous.napreceiver.ui.FilledButton
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** O8, O13: the guided first start of a new install, against the test camera of `e2e/start-camera.sh`. */
@RunWith(AndroidJUnit4::class)
class SetupUiTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The tests open the activity themselves, after they have prepared what it finds. */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        clearCameras()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        // A new install: the guided first start was never finished.
        SetupMarker(context).finished = false
        DeviceChecks.fixedForTests = READY
        MonitorMode.notice = ""
    }

    @After
    fun tearDown() {
        try {
            instrumentation.runOnMainSync { MonitorMode.alarmSounding = false }
            if (MonitorMode.testAlarmSounding) {
                context.startService(MonitorService.acknowledgeTestIntent(context))
                compose.waitUntil(10_000) { !MonitorMode.testAlarmSounding }
            }
            MonitorService.testAlarmLimitForTestsMs = null
            if (MonitorMode.state != WatchdogState.OFF) {
                context.startService(MonitorService.stopIntent(context))
                compose.waitUntil(10_000) { MonitorMode.state == WatchdogState.OFF }
            }
            scenario?.close()
        } finally {
            clearCameras()
            // The other tests begin on the home screen.
            SetupMarker(context).finished = true
            DeviceChecks.fixedForTests = null
        }
        // Issue #183: the next class may start the service in its first second; it must not reach
        // the instance that is still being destroyed.
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** O13: the first screen is the safety note, and there is no way past it but to acknowledge it. */
    @Test
    fun theFirstStartShowsTheSafetyNoteThatMustBeAcknowledged() {
        open()
        waitForTag("safety_note")
        assertTrue(compose.onAllNodesWithTag("setup_next").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("setup_skip").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("setup_back").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_title").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithTag("setup_acknowledge").performClick()
        waitForTag("setup_back")
        assertTrue(compose.onAllNodesWithTag("safety_note").fetchSemanticsNodes().isEmpty())
        // Back leads to the note again, which still has to be acknowledged.
        compose.onNodeWithTag("setup_back").performClick()
        waitForTag("setup_acknowledge")
        assertFalse(SetupMarker(context).finished)
    }

    /** Every step but the note can be skipped; at the end the home screen follows, and it stays so. */
    @Test
    fun skippingEveryStepLeadsHomeAndTheSetupDoesNotComeBack() {
        open()
        waitForTag("setup_acknowledge")
        compose.onNodeWithTag("setup_acknowledge").performClick()
        skipToHome()
        assertTrue(SetupMarker(context).finished)

        // Built anew, the activity stays on the home screen.
        checkNotNull(scenario).recreate()
        waitForTag("home_setup_camera")

        // And a new start of the app does not open the setup again.
        checkNotNull(scenario).close()
        open()
        waitForTag("home_setup_camera")
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("setup").fetchSemanticsNodes().isEmpty())
    }

    /**
     * The step the user is on survives the activity being built anew, and so does "What happens
     * without it?" unfolded on it (issue #114).
     */
    @Test
    fun thePositionSurvivesARecreate() {
        open()
        waitForTag("setup_acknowledge")
        compose.onNodeWithTag("setup_acknowledge").performClick()
        waitForText(context.getString(R.string.setup_step_count, 2, stepCount()))
        goOn()
        waitForText(context.getString(R.string.setup_step_count, 3, stepCount()))
        assertTrue("folded at first", compose.onAllNodesWithTag("setup_without_text").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("setup_without").performScrollTo().performClick()
        waitForTag("setup_without_text")

        checkNotNull(scenario).recreate()
        waitForText(context.getString(R.string.setup_step_count, 3, stepCount()))
        waitForTag("setup_without_text")
        compose.onNodeWithTag("setup_without")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.settings_expanded)))
    }

    /** O8 with the real camera screen: a camera is set up, and the next step tests it. */
    @Test
    fun theConnectionTestStepSucceedsWithTheTestCamera() {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        open()
        waitForTag("setup_acknowledge")
        compose.onNodeWithTag("setup_acknowledge").performClick()
        // Android 17 asks for the local network first; the rule has allowed it.
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            waitForTag("setup_next")
            compose.onNodeWithTag("setup_next").assertTextEquals(context.getString(R.string.action_continue))
            compose.onNodeWithTag("setup_next").performClick()
        }
        waitForTag("setup_open_camera")
        assertSkipOnly()
        compose.onNodeWithTag("setup_open_camera").performClick()

        // Issue #114: the assistant of the camera screen, by hand, and its check before saving.
        waitForTag("camera_sections")
        compose.enterCamera("Test camera", RtspUrl.redacted(cameraUrl), user, password)
        compose.saveCheckedCamera()

        // Back in the setup, one step further.
        waitForTag("setup_test")
        compose.onNodeWithTag("setup_test").performClick()
        waitForText(context.getString(R.string.camera_test_ok))
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(context.getString(R.string.action_continue)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("setup_next").assertTextEquals(context.getString(R.string.action_continue))

        // Back goes to the camera step, which now names the camera.
        compose.onNodeWithTag("setup_back").performClick()
        waitForTagText("setup_camera_state", context.getString(R.string.setup_camera_stored, "Test camera"))
    }

    /**
     * O8 when the user says no: the notification and battery steps say what is missing, offer the
     * way to it and can be skipped; they follow when Android changes its answer. Without a camera
     * the home screen then offers to set one up, and no way to start.
     */
    @Test
    fun refusedStepsSayWhatIsMissingAndCanBeSkipped() {
        DeviceChecks.fixedForTests = READY.copy(notificationsAllowed = false, batteryOptimized = true)
        open()
        waitForTag("setup_acknowledge")
        compose.onNodeWithTag("setup_acknowledge").performClick()
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            waitForText(context.getString(R.string.setup_network_title))
            compose.onNodeWithTag("setup_next").performClick()
        }
        waitForTag("setup_open_camera")
        assertSkipOnly()
        compose.onNodeWithTag("setup_skip").performClick()

        // The connection test without a camera says there is nothing to test, and is skipped too.
        waitForTag("setup_test_no_camera")
        assertSkipOnly()
        compose.onNodeWithTag("setup_skip").performClick()

        // Notifications refused.
        waitForText(context.getString(R.string.setup_notifications_title))
        waitForTagText("setup_state", context.getString(R.string.setup_not_allowed))
        compose.onNodeWithTag("setup_allow").assertExists()
        waitForText(context.getString(R.string.setup_notifications_if_refused))
        assertSkipOnly()
        // Allowed in the settings of Android: the step follows by itself.
        DeviceChecks.fixedForTests = READY.copy(batteryOptimized = true)
        waitForTagText("setup_state", context.getString(R.string.setup_allowed))
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("setup_allow").fetchSemanticsNodes().isEmpty() }
        waitForTagText("setup_next", context.getString(R.string.action_continue))
        assertTrue(compose.onAllNodesWithTag("setup_skip").fetchSemanticsNodes().isEmpty())
        // And taken back again: skipping is still the way on.
        DeviceChecks.fixedForTests = READY.copy(notificationsAllowed = false, batteryOptimized = true)
        waitForTag("setup_skip")
        assertSkipOnly()
        compose.onNodeWithTag("setup_skip").performClick()

        // Battery optimisation left on.
        waitForText(context.getString(R.string.setup_battery_title))
        waitForTagText("setup_state", context.getString(R.string.setup_battery_on))
        compose.onNodeWithTag("setup_battery_open").assertExists()
        assertSkipOnly()
        compose.onNodeWithTag("setup_skip").performClick()

        // The test alarm is skipped as well; the setup is done.
        waitForTag("setup_alarm_start")
        assertSkipOnly()
        compose.onNodeWithTag("setup_skip").performClick()
        waitForTag("home_setup_camera")
        assertTrue(SetupMarker(context).finished)
        assertTrue("no camera, no start", compose.onAllNodesWithTag("home_start").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("home_setup_camera").performClick()
        waitForTag("camera_find")
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /** N5a, Android 17 and newer: the step for the local network says no access, and can be skipped. */
    @Test
    fun aRefusedLocalNetworkSaysSoAndCanBeSkipped() {
        assumeTrue("the permission exists from Android 17", Build.VERSION.SDK_INT >= ANDROID_17)
        DeviceChecks.fixedForTests = READY.copy(localNetworkAllowed = false)
        open()
        waitForTag("setup_acknowledge")
        compose.onNodeWithTag("setup_acknowledge").performClick()
        waitForText(context.getString(R.string.setup_network_title))
        waitForTagText("setup_state", context.getString(R.string.setup_not_allowed))
        compose.onNodeWithTag("setup_allow").assertExists()
        waitForText(context.getString(R.string.setup_network_if_refused))
        assertSkipOnly()
        compose.onNodeWithTag("setup_skip").performClick()
        waitForTag("setup_open_camera")
    }

    /** The setup opened from the settings leads back there, and the first start stays finished. */
    @Test
    fun theSetupFromTheSettingsLeadsBackToTheSettings() {
        SetupMarker(context).finished = true
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_show_setup")
        compose.onNodeWithTag("settings_show_setup").performScrollTo().performClick()
        waitForTag("setup_acknowledge")
        compose.onNodeWithTag("setup_acknowledge").performClick()
        waitForTag("setup_back")
        compose.onNodeWithTag("setup_back").performClick()
        waitForTag("setup_acknowledge")

        // Android's back on the safety note: from the settings it leads there, not out of the app.
        checkNotNull(scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForTag("settings_show_setup")
        assertTrue(compose.onAllNodesWithTag("setup").fetchSemanticsNodes().isEmpty())
        assertTrue(SetupMarker(context).finished)
    }

    /** An install that already has a camera is not sent through the setup. */
    @Test
    fun anInstallWithACameraDoesNotSeeTheSetup() {
        storeCamera()
        open()
        waitForTag("home_start")
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("setup").fetchSemanticsNodes().isEmpty())
        assertFalse(SetupMarker(context).finished)
    }

    /** The setup and the safety note can be opened again from the settings. */
    @Test
    fun theSetupAndTheNoteCanBeOpenedFromTheSettings() {
        SetupMarker(context).finished = true
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()

        waitForTag("settings_safety_note")
        compose.onNodeWithTag("settings_safety_note").performScrollTo().performClick()
        waitForTag("safety_note")
        compose.onNodeWithTag("settings_safety_note_close").performClick()

        compose.onNodeWithTag("settings_show_setup").performScrollTo().performClick()
        waitForTag("setup_acknowledge")
        compose.onNodeWithTag("setup_acknowledge").performClick()
        skipToHome()
    }

    /**
     * O12: the test alarm sounds through the service, the way of a real alarm, with its notification
     * on the alarm channel said as a test. It is no alarm of monitoring: the setup stays open, and
     * the button ends it.
     */
    @Test
    fun theTestAlarmSoundsThroughTheServiceAndIsAcknowledged() {
        SetupMarker(context).finished = true
        open()
        toTestAlarmFromTheSettings()
        compose.onNodeWithTag("setup_alarm_start").performClick()
        waitForTag("setup_alarm_sounding")
        assertTrue(MonitorMode.testAlarmSounding)
        // The tone itself, on the alarm stream, as the real alarm (O12).
        compose.waitUntil(10_000) { Phone.alarmAudibleProblem().isEmpty() }
        assertFalse("nothing may take it for an alarm of monitoring", MonitorMode.alarmSounding)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        compose.waitUntil(10_000) { testAlarmNotification() != null }
        val shown = checkNotNull(testAlarmNotification())
        assertEquals(context.getString(R.string.test_alarm_title), shown.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(Notification.CATEGORY_ALARM, shown.category)
        assertTrue("it opens the alarm screen", shown.fullScreenIntent != null)
        // O8: while it sounds, acknowledging is the one filled button and "Done" waits outlined.
        val filled = SemanticsMatcher.expectValue(FilledButton, true)
        compose.onNodeWithTag("setup_alarm_acknowledge").assert(filled)
        compose.onNodeWithTag("setup_next").assert(SemanticsMatcher.expectValue(FilledButton, false))
        assertEquals(1, compose.onAllNodes(filled).fetchSemanticsNodes().size)
        compose.onNodeWithTag("setup_alarm_acknowledge").performClick()
        waitForText(context.getString(R.string.setup_alarm_acknowledged))
        assertTrue(compose.onAllNodesWithTag("setup_alarm_sounding").fetchSemanticsNodes().isEmpty())
        compose.waitUntil(10_000) { testAlarmNotification() == null }
        assertFalse(MonitorMode.testAlarmSounding)
        compose.waitUntil(10_000) { !Phone.anyAlarmPlayer() }
        compose.onNodeWithTag("setup_next").assertTextEquals(context.getString(R.string.action_done)).assert(filled)
        assertEquals(1, compose.onAllNodes(filled).fetchSemanticsNodes().size)
    }

    /**
     * O12: leaving the step does not end the test, so that the alarm screen can be seen over the
     * lock screen; it ends by itself. The limit is shortened for the test.
     */
    @Test
    fun theTestAlarmGoesOnWhenTheStepIsLeftAndEndsByItself() {
        MonitorService.testAlarmLimitForTestsMs = TEST_ALARM_LIMIT_MS
        SetupMarker(context).finished = true
        open()
        toTestAlarmFromTheSettings()
        DiagnosticLog.clear()
        compose.onNodeWithTag("setup_alarm_start").performClick()
        waitForTag("setup_alarm_sounding")
        compose.onNodeWithTag("setup_back").performClick()
        compose.waitForIdle()
        assertTrue("the step left, the test sounds on", MonitorMode.testAlarmSounding)
        compose.waitUntil(TEST_ALARM_LIMIT_MS + 10_000) { !MonitorMode.testAlarmSounding }
        assertTrue(DiagnosticLog.text(), "test alarm ended: BY_ITSELF" in DiagnosticLog.text())
        compose.waitUntil(10_000) { testAlarmNotification() == null }
    }

    /** A test alarm stops when monitoring starts, and cannot be started while it runs. */
    @Test
    fun theTestAlarmGivesWayToMonitoring() {
        storeCamera()
        SetupMarker(context).finished = true
        open()
        toTestAlarmFromTheSettings()
        DiagnosticLog.clear()
        compose.onNodeWithTag("setup_alarm_start").performClick()
        waitForTag("setup_alarm_sounding")

        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        compose.waitUntil(10_000) { MonitorMode.state != WatchdogState.OFF }
        waitForTag("setup_alarm_locked")
        assertTrue(compose.onAllNodesWithTag("setup_alarm_sounding").fetchSemanticsNodes().isEmpty())
        assertFalse(MonitorMode.testAlarmSounding)
        assertTrue(DiagnosticLog.text(), "test alarm ended: MONITORING_STARTED" in DiagnosticLog.text())
        compose.waitUntil(10_000) { testAlarmNotification() == null }
        compose.onNodeWithTag("setup_alarm_start").assertIsNotEnabled()

        // Asked for all the same, the service refuses it.
        context.startService(MonitorService.testAlarmIntent(context))
        compose.waitUntil(10_000) { "test alarm refused: MONITORING" in DiagnosticLog.text() }
        assertFalse(MonitorMode.testAlarmSounding)
        assertTrue(MonitorMode.state != WatchdogState.OFF)
    }

    /** O12: the button in the settings sounds the same test, and the settings stay open. */
    @Test
    fun theTestAlarmOfTheSettingsKeepsTheSettingsOpen() {
        SetupMarker(context).finished = true
        open()
        // Issue #114: on the page "Alarm" of the settings.
        compose.openSetting("settings_test_alarm_start").performClick()
        waitForTag("settings_test_alarm_sounding")
        assertTrue(MonitorMode.testAlarmSounding)
        compose.waitUntil(10_000) { testAlarmNotification() != null }
        compose.onNodeWithTag("settings_test_alarm_acknowledge").performScrollTo().performClick()
        waitForTag("settings_test_alarm_note")
        assertFalse(MonitorMode.testAlarmSounding)
        assertTrue(compose.onAllNodesWithTag("settings_page_back").fetchSemanticsNodes().isNotEmpty())
    }

    /**
     * F23, review of PR #281 (owner question 1): a test alarm whose tone cannot start says so on
     * the last page of the setup while it sounds, with the sentence of the alarm screen, and its end
     * says that it only vibrated. The tone fails through the debug seam of the alarm player.
     *
     * Fails on main: the page has no line about the tone ("setup_alarm_tone_missing"), and the end
     * says only "The test alarm is over." ("setup_alarm_tone_note" never appears).
     */
    @Test
    fun aTestAlarmWithoutItsToneSaysSoInTheSetupAndAtItsEnd() {
        withToneFailing {
            SetupMarker(context).finished = true
            open()
            toTestAlarmFromTheSettings()
            compose.onNodeWithTag("setup_alarm_start").performClick()
            waitForTag("setup_alarm_sounding")
            waitForTagText("setup_alarm_tone_missing", context.getString(R.string.alarm_tone_missing))
            compose.onNodeWithTag("setup_alarm_acknowledge").performClick()
            compose.waitUntil(10_000) { !MonitorMode.testAlarmSounding }
            waitForTagText("setup_alarm_note", context.getString(R.string.setup_alarm_acknowledged))
            waitForTagText("setup_alarm_tone_note", context.getString(R.string.test_alarm_tone_never_played))
            assertTrue(compose.onAllNodesWithTag("setup_alarm_tone_missing").fetchSemanticsNodes().isEmpty())
        }
    }

    /**
     * F23: the same on the page "Alarm" of the settings: the sentence under the test that sounds,
     * and a line under the note on its end.
     *
     * Fails on main: neither "settings_test_alarm_tone_missing" nor "settings_test_alarm_tone_note"
     * exists there.
     */
    @Test
    fun aTestAlarmWithoutItsToneSaysSoInTheSettingsAndAtItsEnd() {
        withToneFailing {
            SetupMarker(context).finished = true
            open()
            compose.openSetting("settings_test_alarm_start").performClick()
            waitForTag("settings_test_alarm_sounding")
            waitForTagText("settings_test_alarm_tone_missing", context.getString(R.string.alarm_tone_missing))
            compose.onNodeWithTag("settings_test_alarm_acknowledge").performScrollTo().performClick()
            compose.waitUntil(10_000) { !MonitorMode.testAlarmSounding }
            waitForTag("settings_test_alarm_note")
            waitForTagText("settings_test_alarm_tone_note", context.getString(R.string.test_alarm_tone_never_played))

            // Issue #326: the line stays as long as the note on the end, and the end of the next
            // test alarm takes its place: one whose tone plays leaves no line.
            compose.waitForIdle()
            assertTrue(compose.onAllNodesWithTag("settings_test_alarm_tone_note").fetchSemanticsNodes().isNotEmpty())
            AlarmPlayer.failingTonesForTests = 0
            val endsBefore = checkNotNull(MonitorMode.testAlarmEnded).number
            compose.onNodeWithTag("settings_test_alarm_start").performScrollTo().performClick()
            waitForTag("settings_test_alarm_sounding")
            assertTrue("the tone of the second test plays", !MonitorMode.alarmToneMissing)
            compose.onNodeWithTag("settings_test_alarm_acknowledge").performScrollTo().performClick()
            compose.waitUntil(10_000) { !MonitorMode.testAlarmSounding }
            val ended = checkNotNull(MonitorMode.testAlarmEnded)
            assertTrue("a new end", ended.number > endsBefore)
            assertEquals(TestAlarm.ToneAtEnd.PLAYING, ended.tone)
            waitForTag("settings_test_alarm_note")
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("settings_test_alarm_tone_note").fetchSemanticsNodes().isEmpty() }
        }
    }

    /**
     * Runs [block] while every start of the alarm tone fails, at an alarm volume above zero (the
     * sentence for a volume of zero is another), and puts both back.
     */
    private fun withToneFailing(block: () -> Unit) {
        val audio = context.getSystemService(AudioManager::class.java)
        val before = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, (audio.getStreamMaxVolume(AudioManager.STREAM_ALARM) + 1) / 2, 0)
        AlarmPlayer.failingTonesForTests = MANY_FAILURES
        try {
            block()
        } finally {
            AlarmPlayer.failingTonesForTests = 0
            audio.setStreamVolume(AudioManager.STREAM_ALARM, before, 0)
        }
    }

    /**
     * Issue #114: wherever the user goes in the settings, the test alarm keeps a way to stop it in
     * view: a bar at the top of the list, the search and every page, "Alarm" scrolled down to
     * "Advanced" included, also when the settings are opened anew from home.
     */
    @Test
    fun theTestAlarmCanBeAcknowledgedFromEveryPageOfTheSettings() {
        SetupMarker(context).finished = true
        open()
        compose.openSetting("settings_test_alarm_start").performClick()
        waitForTag("settings_test_alarm_sounding")
        barShown()

        // Down on "Alarm", under "Advanced", where the row of the test alarm is scrolled away.
        compose.openSetting("settings_reconnect_delay")
        barShown()
        compose.onNodeWithTag("settings_page_back").performClick()
        barShown()
        compose.onNodeWithTag("settings_search").performClick()
        waitForTag("settings_search_field")
        barShown()
        compose.onNodeWithTag("settings_search_back").performClick()
        compose.openSetting("settings_theme_system")
        barShown()

        // Home, and the settings opened again while it sounds.
        compose.onNodeWithTag("settings_page_back").performClick()
        waitForTag("settings_back")
        compose.onNodeWithTag("settings_back").performClick()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_back")
        barShown()
        compose.onNodeWithTag("settings_test_alarm_bar_acknowledge").performClick()
        compose.waitUntil(10_000) { !MonitorMode.testAlarmSounding }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("settings_test_alarm_bar").fetchSemanticsNodes().isEmpty() }
    }

    /**
     * The bar of the test alarm is in view. A slow emulator may outlast the minute of a test alarm
     * (O12) over all the steps: then a new one is started, so that each step sees a sounding one.
     */
    private fun barShown() {
        if (!MonitorMode.testAlarmSounding) {
            context.startService(MonitorService.testAlarmIntent(context))
            compose.waitUntil(10_000) { MonitorMode.testAlarmSounding }
        }
        waitForTag("settings_test_alarm_bar_acknowledge")
        compose.onNodeWithTag("settings_test_alarm_bar_acknowledge").assertIsDisplayed()
    }

    /** With "always at full volume" the test raises the alarm volume and puts it back afterwards. */
    @Test
    fun theTestAlarmPutsTheAlarmVolumeBack() {
        SettingsStore(context).save(AppSettings(alarmVolume = AlarmVolume.ALWAYS_MAXIMUM))
        val audio = context.getSystemService(AudioManager::class.java)
        val before = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val low = audio.getStreamMinVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
        audio.setStreamVolume(AudioManager.STREAM_ALARM, low, 0)
        try {
            assertEquals(low, audio.getStreamVolume(AudioManager.STREAM_ALARM))
            SetupMarker(context).finished = true
            open()
            toTestAlarmFromTheSettings()
            compose.onNodeWithTag("setup_alarm_start").performClick()
            waitForTag("setup_alarm_sounding")
            compose.waitUntil(10_000) { audio.getStreamVolume(AudioManager.STREAM_ALARM) == maximum }
            compose.onNodeWithTag("setup_alarm_acknowledge").performClick()
            compose.waitUntil(10_000) { audio.getStreamVolume(AudioManager.STREAM_ALARM) == low }
        } finally {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, before, 0)
        }
    }

    /** A tap on the notification after a restart does not lead past the note of a first start. */
    @Test
    fun aRestartTapDoesNotPassTheSafetyNote() {
        scenario = ActivityScenario.launch(RestartNotice.tapIntent(context))
        waitForTag("safety_note")
        Thread.sleep(SETTLE_MS)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("safety_note").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithTag("home_title").fetchSemanticsNodes().isEmpty())
    }

    /**
     * A real alarm while the setup is open brings the home screen with its acknowledge button. The
     * alarm is the state the service shows; the service itself is not needed for this.
     */
    @Test
    fun aRealAlarmDuringTheSetupShowsHome() {
        SetupMarker(context).finished = true
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_show_setup")
        compose.onNodeWithTag("settings_show_setup").performScrollTo().performClick()
        waitForTag("safety_note")

        instrumentation.runOnMainSync { MonitorMode.alarmSounding = true }
        waitForTag("home_acknowledge")
        assertTrue(compose.onAllNodesWithTag("setup").fetchSemanticsNodes().isEmpty())
    }

    /** The notification of the test alarm, on the channel of the alarm. */
    private fun testAlarmNotification(): Notification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.notification.channelId == NotificationChannels.ALARM }
            ?.notification

    private fun toTestAlarmFromTheSettings() {
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_show_setup")
        compose.onNodeWithTag("settings_show_setup").performScrollTo().performClick()
        waitForTag("setup_acknowledge")
        compose.onNodeWithTag("setup_acknowledge").performClick()
        repeat(MAX_STEPS) {
            if (compose.onAllNodesWithTag("setup_alarm_start").fetchSemanticsNodes().isEmpty()) {
                goOn()
                compose.waitForIdle()
            }
        }
        waitForTag("setup_alarm_start")
        // Until the test alarm was started once, the last button skips.
        assertSkipOnly()
    }

    private fun skipToHome() {
        repeat(MAX_STEPS) {
            if (compose.onAllNodesWithTag("setup").fetchSemanticsNodes().isNotEmpty()) {
                goOn()
                compose.waitForIdle()
            }
        }
        waitForTag("home_title")
        assertTrue(compose.onAllNodesWithTag("setup").fetchSemanticsNodes().isEmpty())
    }

    /** The way on from a step: "Continue" or "Done" once it is done, a quiet "Skip" until then. */
    private fun goOn() {
        // Waits for the way on of the step, whichever it is, instead of looking only once.
        var way: String? = null
        compose.waitUntil(10_000) {
            way = runCatching {
                listOf("setup_next", "setup_skip").firstOrNull { compose.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }
            }.getOrNull()
            way != null
        }
        compose.onNodeWithTag(checkNotNull(way)).performClick()
    }

    /** Issue #93: a step that is not done offers "Skip" as a text button, and no filled way on. */
    private fun assertSkipOnly() {
        compose.onNodeWithTag("setup_skip").assertTextEquals(context.getString(R.string.action_skip))
        assertTrue(compose.onAllNodesWithTag("setup_next").fetchSemanticsNodes().isEmpty())
    }

    /**
     * Safety note, camera, connection test, notifications, battery, test alarm, and the local
     * network from Android 17. The connection test counts with or without a camera (issue #93).
     */
    private fun stepCount(): Int = if (Build.VERSION.SDK_INT >= ANDROID_17) 7 else 6

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun storeCamera() {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = "Test camera", mainUrl = RtspUrl.redacted(cameraUrl)),
            credentials = Credentials(user, password),
        )
        store.save(camera)
        store.selectedId = camera.id
    }

    private fun clearCameras() {
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun waitForText(text: String) {
        compose.waitUntil(30_000) {
            runCatching {
                compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }.getOrDefault(false)
        }
    }

    /** The step polls the phone twice a second; its text follows. */
    private fun waitForTagText(tag: String, text: String) {
        compose.waitUntil(10_000) {
            runCatching {
                compose.onAllNodesWithTag(tag).fetchSemanticsNodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") == text
                }
            }.getOrDefault(false)
        }
    }

    private fun waitForTag(tag: String) {
        // While a system window covers the app for a moment there is no screen to look at.
        compose.waitUntil(10_000) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val MAX_STEPS = 8
        const val SETTLE_MS = 2_000L
        const val TEST_ALARM_LIMIT_MS = 8_000L

        /** More failing starts of the alarm tone than a test can use up. */
        const val MANY_FAILURES = 100
        val READY = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = false,
            batteryPercent = 90,
            charging = true,
            localNetworkAllowed = true,
            notificationsAllowed = true,
        )
    }
}
