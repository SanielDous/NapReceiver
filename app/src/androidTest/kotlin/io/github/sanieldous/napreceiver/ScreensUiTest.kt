package io.github.sanieldous.napreceiver

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.StreamTrack
import io.github.sanieldous.napreceiver.core.camera.TrackKind
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.ui.CameraScreen
import io.github.sanieldous.napreceiver.ui.TestResult
import kotlinx.coroutines.flow.emptyFlow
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
            ConnectionFailure.NO_WIFI to R.string.camera_test_no_wifi,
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
        compose.setContent {
            CameraScreen(
                camera = null,
                newId = { "test" },
                credentialsLost = false,
                monitoring = false,
                busy = false,
                saveFailed = false,
                onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onTestAudioOnly = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onAllowLocalNetwork = { },
                onSearch = { emptyFlow() },
                onFindStreams = { _, _, _, _, _ -> StreamsResult.NoAnswer },
                onSave = { },
                onDelete = { },
                onBack = { },
            )
        }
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

    private fun hasMergedText(text: String) = SemanticsMatcher("has the text \"$text\"") { node ->
        node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == text }
    }
}
