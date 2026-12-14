package io.github.sanieldous.napreceiver

import android.content.Context
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.camera.StreamTrack
import io.github.sanieldous.napreceiver.core.camera.TrackKind
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.FirstStart
import io.github.sanieldous.napreceiver.core.start.SetupSituation
import io.github.sanieldous.napreceiver.core.start.SetupStep
import io.github.sanieldous.napreceiver.discovery.SearchProblem
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.ui.CameraScreen
import io.github.sanieldous.napreceiver.ui.FilledButton
import io.github.sanieldous.napreceiver.ui.SettingsScreen
import io.github.sanieldous.napreceiver.ui.SetupScreen
import io.github.sanieldous.napreceiver.ui.TestResult
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Single screens with made-up values: texts, layout and what TalkBack is told (O11). */
@RunWith(AndroidJUnit4::class)
class ScreensUiTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createComposeRule()

    /** F3: each reason of a failed test has its own text that says what to do. */
    @Test
    fun everyFailureOfTheConnectionTestSaysWhatToDo() {
        val expected = mapOf(
            ConnectionFailure.AUTHENTICATION_FAILED to R.string.camera_test_auth_failed,
            ConnectionFailure.NO_ANSWER to R.string.camera_test_no_answer,
            ConnectionFailure.NO_ANSWER_THROUGH_VPN to R.string.camera_test_no_answer_vpn,
            ConnectionFailure.NO_WIFI to R.string.camera_test_no_wifi,
            ConnectionFailure.VPN_BLOCKS_HOME_NETWORK to R.string.camera_test_vpn_blocks,
            ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA to R.string.camera_test_no_answer_vpn_mobile,
            ConnectionFailure.NO_WIFI_OR_VPN to R.string.camera_test_no_wifi_or_vpn,
            ConnectionFailure.NOT_IN_VPN to R.string.camera_test_not_in_vpn,
            ConnectionFailure.VPN_WITHOUT_NAME_SERVER to R.string.camera_test_vpn_without_name_server,
            ConnectionFailure.PERMISSION_MISSING to R.string.cause_local_network_permission,
            // Without the button "Ask the camera for its streams" on the screen, as in the setup.
            ConnectionFailure.STREAM_NOT_FOUND to R.string.camera_test_not_found_setup,
            ConnectionFailure.STREAM_UNREADABLE to R.string.camera_test_unreadable,
            ConnectionFailure.MONITORING_RUNNING to R.string.camera_locked_while_monitoring,
        )
        assertEquals("every reason has a text", ConnectionFailure.entries.toSet(), expected.keys)
        var result by mutableStateOf<ConnectionTestResult>(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER))
        var streamsButton by mutableStateOf(false)
        compose.setContent { TestResult(R.string.camera_test_main, result, onAllowLocalNetwork = { }, streamsButton = streamsButton) }

        for ((reason, text) in expected) {
            compose.runOnIdle { result = ConnectionTestResult.Failed(reason, "ERROR_CODE_IO_UNSPECIFIED: DESCRIBE 400") }
            compose.onNodeWithTag("camera_test_failure").assertTextEquals(context.getString(text))
            // The raw technical line is not the message; it waits behind "Details".
            assertTrue(compose.onAllNodesWithTag("camera_test_technical").fetchSemanticsNodes().isEmpty())
            compose.onNodeWithTag("camera_test_details").performClick()
            compose.onNodeWithTag("camera_test_technical").assertTextEquals("ERROR_CODE_IO_UNSPECIFIED: DESCRIBE 400")
        }

        // The test has texts of its own; the short causes of the card and the alarm screen stay short.
        assertNotEquals(context.getString(R.string.cause_authentication_failed), context.getString(R.string.camera_test_auth_failed))
        assertNotEquals(context.getString(R.string.cause_connect_timeout), context.getString(R.string.camera_test_no_answer))

        // Where the button stands, the text points to it.
        compose.runOnIdle {
            result = ConnectionTestResult.Failed(ConnectionFailure.STREAM_NOT_FOUND)
            streamsButton = true
        }
        compose.onNodeWithTag("camera_test_failure").assertTextEquals(context.getString(R.string.camera_test_not_found))

        // Without a technical line there is nothing to unfold.
        compose.runOnIdle { result = ConnectionTestResult.Failed(ConnectionFailure.NO_WIFI) }
        assertTrue(compose.onAllNodesWithTag("camera_test_details").fetchSemanticsNodes().isEmpty())

        // A stream without sound says what to do about it.
        compose.runOnIdle { result = ConnectionTestResult.Reachable(listOf(StreamTrack(TrackKind.VIDEO, "video/avc", "640x360"))) }
        compose.onNodeWithTag("camera_test_no_audio").assertTextEquals(context.getString(R.string.camera_test_no_audio))
    }

    /** F24, O11: in landscape and with twice the font size "Acknowledge alarm" is on the screen. */
    @Test
    fun theAlarmCanBeAcknowledgedInASmallLandscapeWindowWithALargeFont() {
        compose.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(640.dp, 320.dp)) then DeviceConfigurationOverride.FontScale(2f),
            ) {
                AlarmScreen(
                    cause = context.getString(R.string.cause_no_data),
                    seconds = 754,
                    repeatMinutes = 5,
                    onAcknowledge = { },
                    onOpenApp = { },
                )
            }
        }
        val button = compose.onNodeWithTag("alarm_acknowledge")
        button.assertIsDisplayed()
        val screen = compose.onNodeWithTag("alarm_screen").getUnclippedBoundsInRoot()
        val bounds = button.getUnclippedBoundsInRoot()
        assertTrue("the button ends within the screen: $bounds in $screen", bounds.bottom <= screen.bottom && bounds.top >= screen.top)
        // TalkBack reaches it first, although it stands at the bottom.
        compose.onNodeWithTag("alarm_screen").assert(SemanticsMatcher.expectValue(SemanticsProperties.IsTraversalGroup, true))
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.TraversalIndex, -1f))

        // Minutes and seconds instead of "754 s"; the rest scrolls into view.
        val since = context.getString(R.string.alarm_since, context.getString(R.string.duration_minutes, 12, 34))
        compose.onNodeWithText(since).performScrollTo().assertIsDisplayed()
        button.assertIsDisplayed()
    }

    /** O11: the switch of the camera screen is one element with its name, its role and its state. */
    @Test
    fun theSwitchOfTheCameraScreenHasANameARoleAndAState() {
        compose.setContent { NewCameraScreen() }
        compose.onNodeWithTag("camera_audio_only")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(hasMergedText(context.getString(R.string.camera_audio_only_title)))
            .assertIsOff()

        // Switching it on with an empty address tests nothing and points to the field in error.
        compose.onNodeWithTag("camera_audio_only").performClick()
        compose.onNodeWithTag("camera_audio_only").assertIsOff()
        compose.onNodeWithTag("camera_check_fields").assertExists()
        compose.onNodeWithText(context.getString(R.string.camera_problem_main_url)).assertIsDisplayed()
    }

    /**
     * Issue #93: search, sign-in, the question to the camera, and only then the fields to fill in by
     * hand, under a heading. TalkBack follows the same order, because it follows the layout.
     */
    @Test
    fun theCameraScreenLeadsFromTheSearchToTheFieldsByHand() {
        compose.setContent { NewCameraScreen() }
        val order = listOf(
            "camera_back",
            "camera_search_start",
            "camera_user",
            "camera_password",
            "camera_streams_start",
            "camera_by_hand",
            "camera_name",
            "camera_main_url",
            "camera_background_url",
            "camera_test",
            "camera_audio_only",
            "camera_save",
        )
        val tops = order.map { tag -> compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().top }
        assertEquals("in this order from the top: $order", tops.sorted(), tops)
        assertTrue("one below the other: $tops", tops.zipWithNext().all { (a, b) -> a < b })
        compose.onNodeWithTag("camera_by_hand")
            .assertTextEquals(context.getString(R.string.camera_section_by_hand))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithTag("screen_title").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        // Without an address there is nobody to ask yet, and the screen says how to get one.
        compose.onNodeWithTag("camera_streams_start").assertIsNotEnabled()
        compose.onNodeWithTag("camera_streams_needs_address").assertTextEquals(context.getString(R.string.camera_streams_needs_address))
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/")
        compose.onNodeWithTag("camera_streams_start").assertIsEnabled()
        assertTrue(compose.onAllNodesWithTag("camera_streams_needs_address").fetchSemanticsNodes().isEmpty())
    }

    /** Issue #93: the eye shows and hides the password, and says which it does. */
    @Test
    fun theEyeShowsAndHidesThePassword() {
        compose.setContent { NewCameraScreen() }
        val password = compose.onNodeWithTag("camera_password")
        val eye = compose.onNodeWithTag("camera_password_show")
        password.performScrollTo().performTextReplacement("secret")
        // Hidden, the field holds dots; it stays a password field either way (keyboard, autofill).
        password.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        password.assert(!hasEditableText("secret"))
        eye.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_show_password))))

        eye.performClick()
        password.assert(hasEditableText("secret"))
        eye.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_hide_password))))

        eye.performClick()
        password.assert(!hasEditableText("secret"))
        eye.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_show_password))))
    }

    /**
     * Issue #93: with changes that are not saved, the arrow at the top and Android's back both ask
     * before leaving; without changes, and after "discard", they leave.
     */
    @Test
    fun leavingTheCameraScreenAsksOnlyWithChanges() {
        var left = 0
        lateinit var dispatcher: OnBackPressedDispatcher
        compose.setContent {
            dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            NewCameraScreen(onBack = { left++ })
        }
        // Nothing changed: the arrow leaves at once. (Android's back without changes: CameraSetupUiTest.)
        compose.onNodeWithTag("camera_back").performClick()
        compose.runOnIdle { assertEquals(1, left) }

        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_discard_text").assertTextEquals(context.getString(R.string.camera_discard_text))
        compose.onNodeWithTag("camera_discard_keep").performClick()
        for (back in listOf({ compose.onNodeWithTag("camera_back").performClick() }, { compose.runOnIdle { dispatcher.onBackPressed() } })) {
            back()
            compose.onNodeWithTag("camera_discard").assertExists()
            compose.onNodeWithTag("camera_discard_keep").assertTextEquals(context.getString(R.string.action_keep_editing)).performClick()
            assertTrue(compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty())
            compose.runOnIdle { assertEquals(1, left) }
        }
        compose.onNodeWithTag("camera_user").assertTextContains("tester")

        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.onNodeWithTag("camera_discard_confirm").assertTextEquals(context.getString(R.string.action_discard)).performClick()
        compose.runOnIdle { assertEquals(2, left) }
    }

    /**
     * Issue #93: while monitoring runs the fields can be changed as before, but not saved; the
     * question before leaving says so instead of only offering to keep editing.
     */
    @Test
    fun whileMonitoringRunsTheQuestionSaysThatSavingMustWait() {
        var left = 0
        compose.setContent { NewCameraScreen(monitoring = true, onBack = { left++ }) }
        compose.onNodeWithTag("camera_save").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_discard_text").assertTextEquals(context.getString(R.string.camera_discard_text_monitoring))
        compose.onNodeWithTag("camera_discard_keep").performClick()
        compose.onNodeWithTag("camera_user").assertTextContains("tester")
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_discard_confirm").performClick()
        compose.runOnIdle { assertEquals(1, left) }
    }

    /**
     * Issue #93: an alarm that sounds while the camera screen is open is acknowledged right there,
     * with the red button of the home screen at the top, and nothing typed is lost for it.
     */
    @Test
    fun anAlarmIsAcknowledgedOnTheCameraScreenItself() {
        var sounding by mutableStateOf(false)
        var acknowledged = 0
        var left = 0
        compose.setContent {
            NewCameraScreen(alarmSounding = sounding, onAcknowledge = { acknowledged++ }, onBack = { left++ })
        }
        assertTrue(compose.onAllNodesWithTag("camera_acknowledge").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Test camera")

        // The keyboard of the field closes, so that the window is no longer pushed up for it.
        compose.runOnIdle { sounding = true }
        compose.onNodeWithTag("camera_name").assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, false))
        val acknowledge = compose.onNodeWithTag("camera_acknowledge")
        compose.waitUntil(10_000) { runCatching { acknowledge.assertIsDisplayed() }.isSuccess }
        acknowledge.assertTextEquals(context.getString(R.string.action_acknowledge))
        assertTrue("it stands at the top", acknowledge.getUnclippedBoundsInRoot().top >= compose.onNodeWithTag("camera_back").getUnclippedBoundsInRoot().bottom)
        acknowledge.performClick()
        compose.runOnIdle {
            assertEquals(1, acknowledged)
            assertEquals(0, left)
            sounding = false
        }
        assertTrue(compose.onAllNodesWithTag("camera_acknowledge").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("camera_name").assertTextContains("Test camera")
    }

    /**
     * Issue #93: on a stored camera with a device id (F38) and "audio only in the background", an
     * address typed and taken back is no change: leaving does not ask, and both stay as stored.
     */
    @Test
    fun anAddressTakenBackIsNoChangeOfAStoredCamera() {
        val stored = Camera(
            "stored",
            CameraSettings(
                name = "Test camera",
                mainUrl = "rtsp://192.0.2.10:554/stream1",
                backgroundUrl = "rtsp://192.0.2.10:554/stream2",
                audioOnlyInBackground = true,
                deviceId = "urn:uuid:00000000-0000-0000-0000-000000000001",
            ),
            Credentials("tester", "secret"),
        )
        var left = 0
        var saved: Camera? = null
        compose.setContent { NewCameraScreen(camera = stored, onSave = { saved = it }, onBack = { left++ }) }
        val main = compose.onNodeWithTag("camera_main_url")
        val background = compose.onNodeWithTag("camera_background_url")

        // Another host is another camera: the id and the result of the test no longer hold.
        main.performScrollTo().performTextReplacement("rtsp://192.0.2.11:554/stream1")
        background.performScrollTo().performTextReplacement("")
        compose.onNodeWithTag("camera_audio_only").performScrollTo().assertIsOff()
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_discard").assertExists()
        compose.onNodeWithTag("camera_discard_keep").performClick()

        // Back as it was opened: nothing the user cannot see stays changed.
        main.performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream1")
        background.performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream2")
        compose.onNodeWithTag("camera_audio_only").performScrollTo().assertIsOn()
        compose.onNodeWithTag("camera_save").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(stored, saved) }
        compose.onNodeWithTag("camera_back").performClick()
        assertTrue(compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty())
        compose.runOnIdle { assertEquals(1, left) }
    }

    /**
     * Issue #93: the guided way never passes the name field, so a found camera without a name gets
     * its model, and one without either the plain word for a camera. The user can change it.
     */
    @Test
    fun aFoundCameraWithoutANameGetsItsModel() {
        compose.setContent { NewCameraScreen(found = listOf(FoundCamera(host = "192.0.2.10", model = "Test model", rtspPorts = listOf(554)))) }
        compose.onNodeWithTag("camera_search_start").performScrollTo().performClick()
        compose.onNodeWithTag("camera_search_result_192.0.2.10").performClick()
        compose.onNodeWithTag("camera_name").performScrollTo().assert(hasEditableText("Test model"))
    }

    @Test
    fun aFoundCameraWithoutNameOrModelIsCalledCamera() {
        compose.setContent { NewCameraScreen(found = listOf(FoundCamera(host = "192.0.2.10", rtspPorts = listOf(554)))) }
        compose.onNodeWithTag("camera_search_start").performScrollTo().performClick()
        compose.onNodeWithTag("camera_search_result_192.0.2.10").performClick()
        compose.onNodeWithTag("camera_name").performScrollTo().assert(hasEditableText(context.getString(R.string.default_camera_name)))
    }

    /**
     * Issue #93: the settings stand in groups whose titles are headings, the way back is at the top,
     * and the advanced settings join their groups.
     */
    @Test
    fun theSettingsStandInGroupsWithTheWayBackAtTheTop() {
        var left = 0
        compose.setContent {
            SettingsScreen(
                settings = AppSettings(),
                monitoring = false,
                onChange = { },
                fileNote = null,
                fileNoteNames = "",
                onExport = { },
                onImport = { },
                onShowSetup = { },
                onBack = { left++ },
            )
        }
        val basic = listOf("settings_group_alarm", "settings_group_warnings", "settings_group_display")
        for (tag in basic) compose.onNodeWithTag(tag).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        for (tag in listOf("settings_group_sound", "settings_group_connection", "settings_group_diagnostics")) {
            assertTrue("$tag holds only advanced settings", compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty())
        }
        val back = compose.onNodeWithTag("settings_back")
        back.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_back))))
        assertTrue("back is at the top", back.getUnclippedBoundsInRoot().bottom <= top("settings_group_alarm"))

        compose.onNodeWithTag("settings_advanced").performScrollTo().performClick()
        val groups = listOf(
            "settings_group_alarm" to listOf(
                "settings_grace",
                "settings_vibration",
                "settings_alarm_sound",
                "settings_alarm_maximum",
                "settings_detection",
                "settings_silence_on_reconnect",
                "settings_ramp",
                "settings_repeat",
                "settings_reconnect_delay",
            ),
            "settings_group_sound" to listOf("settings_call_quieter", "settings_noise_vibration_always", "settings_silence_hint"),
            "settings_group_warnings" to listOf("settings_battery_warning", "settings_volume_warning", "settings_alarm_volume_warning", "settings_bluetooth_warning"),
            "settings_group_display" to listOf(
                "settings_theme_system",
                "settings_keep_screen_on",
                "settings_level_in_notification",
                "settings_start_after_restart",
            ),
            "settings_group_connection" to listOf("settings_vpn_mobile"),
            "settings_group_diagnostics" to listOf("settings_diagnostic_log", "settings_share_log"),
        )
        val names = listOf(
            R.string.settings_group_alarm,
            R.string.settings_group_sound,
            R.string.settings_group_warnings,
            R.string.settings_group_display,
            R.string.settings_group_connection,
            R.string.settings_group_diagnostics,
        )
        groups.forEachIndexed { index, (group, members) ->
            compose.onNodeWithTag(group)
                .assertTextEquals(context.getString(names[index]))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            val next = groups.getOrNull(index + 1)?.let { top(it.first) } ?: top("settings_export")
            for (member in members) {
                val at = top(member)
                assertTrue("$member stands in $group", at > top(group) && at < next)
            }
        }
        back.performClick()
        compose.runOnIdle { assertEquals(1, left) }
    }

    /**
     * N4a, issue #131: the way through a VPN app over mobile data is switched on only after the
     * question that says what it means; "Cancel" leaves it off, switching it off asks nothing. While
     * it is on, the warning stands below it and the safety note no longer says "never mobile data".
     */
    @Test
    fun theWayThroughAVpnOverMobileDataIsSwitchedOnOnlyAfterTheQuestion() {
        var settings by mutableStateOf(AppSettings())
        compose.setContent {
            SettingsScreen(
                settings = settings,
                monitoring = false,
                onChange = { change -> settings = change(settings) },
                fileNote = null,
                fileNoteNames = "",
                onExport = { },
                onImport = { },
                onShowSetup = { },
                onBack = { },
            )
        }
        compose.onNodeWithTag("settings_advanced").performScrollTo().performClick()
        val switch = compose.onNodeWithTag("settings_vpn_mobile")
        switch.performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(hasMergedText(context.getString(R.string.setting_vpn_mobile_title)))
            .assertIsOff()
        compose.onNodeWithText(context.getString(R.string.setting_vpn_mobile_text)).assertExists()
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.setting_vpn_mobile_warning)).fetchSemanticsNodes().isEmpty())

        // Cancel: nothing changes.
        switch.performClick()
        compose.onNodeWithTag("settings_vpn_mobile_dialog").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.setting_vpn_mobile_confirm_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.setting_vpn_mobile_confirm_text)).assertExists()
        compose.runOnIdle { assertEquals(false, settings.vpnOverMobileData) }
        compose.onNodeWithTag("settings_vpn_mobile_cancel").performClick()
        assertTrue(compose.onAllNodesWithTag("settings_vpn_mobile_dialog").fetchSemanticsNodes().isEmpty())
        compose.runOnIdle { assertEquals(AppSettings(), settings) }
        switch.assertIsOff()

        // Allow: on, with its warning.
        switch.performClick()
        compose.onNodeWithTag("settings_vpn_mobile_confirm").performClick()
        compose.runOnIdle { assertEquals(AppSettings(vpnOverMobileData = true), settings) }
        switch.assertIsOn()
        compose.onNodeWithText(context.getString(R.string.setting_vpn_mobile_warning)).assertExists()
        compose.onNodeWithTag("settings_safety_note").performScrollTo().performClick()
        compose.onNodeWithTag("safety_note_network").assertTextEquals(context.getString(R.string.setup_safety_unencrypted_vpn))
        compose.onNodeWithTag("settings_safety_note_close").performClick()

        // Off again: at once, without a question.
        switch.performScrollTo().performClick()
        assertTrue(compose.onAllNodesWithTag("settings_vpn_mobile_dialog").fetchSemanticsNodes().isEmpty())
        compose.runOnIdle { assertEquals(AppSettings(), settings) }
        compose.onNodeWithTag("settings_safety_note").performScrollTo().performClick()
        compose.onNodeWithTag("safety_note_network").assertTextEquals(context.getString(R.string.setup_safety_unencrypted))
        // Not running: no note about a running monitoring.
        assertTrue(compose.onAllNodesWithTag("settings_vpn_mobile_running").fetchSemanticsNodes().isEmpty())
    }

    /**
     * S3, issue #131: while monitoring runs, the switch for the VPN over mobile data says that it
     * holds for the running monitoring from the next connection attempt, either way; the other
     * settings keep their "from the next start".
     */
    @Test
    fun theSwitchForTheVpnOverMobileDataSaysWhenItHoldsForARunningMonitoring() {
        var settings by mutableStateOf(AppSettings(vpnOverMobileData = true))
        compose.setContent {
            SettingsScreen(
                settings = settings,
                monitoring = true,
                onChange = { change -> settings = change(settings) },
                fileNote = null,
                fileNoteNames = "",
                onExport = { },
                onImport = { },
                onShowSetup = { },
                onBack = { },
            )
        }
        compose.onNodeWithTag("settings_advanced").performScrollTo().performClick()
        compose.onNodeWithTag("settings_vpn_mobile").performScrollTo().assertIsOn()
        compose.onNodeWithTag("settings_vpn_mobile_running").performScrollTo()
            .assertTextEquals(context.getString(R.string.setting_vpn_mobile_running))
        // Switched off during the run: stored at once, the note stays.
        compose.onNodeWithTag("settings_vpn_mobile").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(AppSettings(), settings) }
        compose.onNodeWithTag("settings_vpn_mobile_running").assertExists()
    }

    /**
     * F36, N4a: where the camera is reached only through a VPN app, the search says that it does
     * not look there and that the address can be entered by hand, instead of "no Wi-Fi".
     */
    @Test
    fun theSearchSaysThatItDoesNotLookThroughAVpn() {
        compose.setContent { NewCameraScreen(problem = SearchProblem.THROUGH_VPN) }
        compose.onNodeWithTag("camera_search_start").performScrollTo().performClick()
        compose.onNodeWithTag("camera_search_through_vpn").assertTextEquals(context.getString(R.string.camera_search_through_vpn))
    }

    /**
     * Issue #93: until a step is done, its own action is the filled button and the way on is a quiet
     * "Skip"; once done, "Continue" takes over. The count of the steps keeps its total with or
     * without a camera, because the connection test always counts.
     */
    @Test
    fun theSetupFillsTheButtonOfTheStepAndKeepsItsCount() {
        var step by mutableStateOf(SetupStep.CAMERA)
        var camera by mutableStateOf<Camera?>(null)
        val situation = SetupSituation(localNetworkPermission = false)
        val total = FirstStart.steps(situation).size
        compose.setContent {
            SetupScreen(
                step = step,
                situation = situation,
                camera = camera,
                settings = AppSettings(),
                monitoring = false,
                deviceState = { READY },
                onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onFixStartProblem = { },
                onOpenCamera = { },
                onNext = { },
                onBack = { },
            )
        }
        fun count(number: Int) = compose.onNodeWithTag("setup_step_count").assertTextEquals(context.getString(R.string.setup_step_count, number, total))

        // The camera step without a camera: its action is to set one up, and the way on skips.
        count(2)
        compose.onNodeWithTag("setup_open_camera").assertTextEquals(context.getString(R.string.action_setup_camera))
        compose.onNodeWithTag("setup_skip").assertTextEquals(context.getString(R.string.action_skip))
        assertOnlyFilled("setup_open_camera", "setup_skip")
        assertTrue(compose.onAllNodesWithTag("setup_next").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("setup_back").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_back))))
        assertTrue("back is at the top", top("setup_back") < top("setup_step_count"))
        assertTrue("skip is at the bottom", top("setup_skip") > top("setup_open_camera"))

        // The connection test without a camera is still a step of its own, and says why there is nothing to test.
        compose.runOnIdle { step = SetupStep.CONNECTION_TEST }
        count(3)
        compose.onNodeWithTag("setup_test_no_camera").assertTextEquals(context.getString(R.string.setup_test_no_camera))
        assertOnlyFilled("setup_open_camera", "setup_skip")

        // With a camera the count stays, and the camera step is done: "Continue" is the filled button.
        compose.runOnIdle {
            camera = Camera("test", CameraSettings(name = "Test camera", mainUrl = "rtsp://192.0.2.10:554/stream1"), Credentials())
            step = SetupStep.CAMERA
        }
        count(2)
        compose.onNodeWithTag("setup_next").assertTextEquals(context.getString(R.string.action_continue))
        assertTrue(compose.onAllNodesWithTag("setup_skip").fetchSemanticsNodes().isEmpty())
        assertOnlyFilled("setup_next", "setup_open_camera")
        compose.runOnIdle { step = SetupStep.CONNECTION_TEST }
        count(3)
        assertOnlyFilled("setup_test", "setup_skip")

        // At the end: a word about the media card and its two taps.
        compose.runOnIdle { step = SetupStep.TEST_ALARM }
        count(total)
        compose.onNodeWithTag("setup_media_card").performScrollTo().assertTextEquals(context.getString(R.string.setup_media_card))
        assertOnlyFilled("setup_alarm_start", "setup_skip")
    }

    /**
     * Issue #93 (O8): [filled] is the one filled button of the screen, and each of [others] is there
     * and not filled. Fails when another button is filled as well or the wrong one is.
     */
    private fun assertOnlyFilled(filled: String, vararg others: String) {
        val isFilled = SemanticsMatcher.expectValue(FilledButton, true)
        compose.onNodeWithTag(filled).assert(isFilled)
        for (other in others) compose.onNodeWithTag(other).assert(SemanticsMatcher.expectValue(FilledButton, false))
        assertEquals("filled buttons", 1, compose.onAllNodes(isFilled).fetchSemanticsNodes().size)
    }

    @Composable
    private fun NewCameraScreen(
        camera: Camera? = null,
        monitoring: Boolean = false,
        alarmSounding: Boolean = false,
        found: List<FoundCamera> = emptyList(),
        problem: SearchProblem? = null,
        onSave: (Camera) -> Unit = { },
        onAcknowledge: () -> Unit = { },
        onBack: () -> Unit = { },
    ) {
        CameraScreen(
            camera = camera,
            newId = { "test" },
            credentialsLost = false,
            monitoring = monitoring,
            busy = false,
            saveFailed = false,
            onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
            onTestAudioOnly = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
            onAllowLocalNetwork = { },
            onSearch = { flowOf(SearchState(cameras = found, finished = true, problem = problem)) },
            onFindStreams = { _, _, _, _, _ -> StreamsResult.NoAnswer },
            onSave = onSave,
            onDelete = { },
            onBack = onBack,
            alarmSounding = alarmSounding,
            onAcknowledge = onAcknowledge,
        )
    }

    private fun top(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().top

    private fun hasEditableText(text: String) = SemanticsMatcher("has the editable text \"$text\"") { node ->
        node.config.getOrNull(SemanticsProperties.EditableText)?.text == text
    }

    private fun hasMergedText(text: String) = SemanticsMatcher("has the text \"$text\"") { node ->
        node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == text }
    }

    private companion object {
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
