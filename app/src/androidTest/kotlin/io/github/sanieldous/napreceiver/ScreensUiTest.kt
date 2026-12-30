package io.github.sanieldous.napreceiver

import android.content.Context
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.intl.LocaleList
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
import io.github.sanieldous.napreceiver.core.settings.SettingsCategory
import io.github.sanieldous.napreceiver.core.settings.SettingsItem
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.FirstStart
import io.github.sanieldous.napreceiver.core.start.SetupSituation
import io.github.sanieldous.napreceiver.core.start.SetupStep
import io.github.sanieldous.napreceiver.core.view.PictureInPictureSupport
import io.github.sanieldous.napreceiver.discovery.FoundStream
import io.github.sanieldous.napreceiver.discovery.SearchProblem
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.ui.CameraScreen
import io.github.sanieldous.napreceiver.ui.FilledButton
import io.github.sanieldous.napreceiver.ui.NapColors
import io.github.sanieldous.napreceiver.ui.NapTheme
import io.github.sanieldous.napreceiver.ui.SettingsScreen
import io.github.sanieldous.napreceiver.ui.SetupScreen
import io.github.sanieldous.napreceiver.ui.StreamPickDialog
import io.github.sanieldous.napreceiver.ui.TestResult
import io.github.sanieldous.napreceiver.ui.tag
import io.github.sanieldous.napreceiver.ui.title
import kotlin.math.abs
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
            ConnectionFailure.PERMISSION_MISSING to R.string.camera_local_network_permission,
            // Without the button "Ask the camera for its streams" on the screen, as in the setup.
            ConnectionFailure.STREAM_NOT_FOUND to R.string.camera_test_not_found_setup,
            ConnectionFailure.STREAM_UNREADABLE to R.string.camera_test_unreadable,
            ConnectionFailure.MONITORING_RUNNING to R.string.camera_locked_while_monitoring,
            ConnectionFailure.CERTIFICATE_NOT_CONFIRMED to R.string.camera_test_certificate_not_confirmed,
            ConnectionFailure.CERTIFICATE_CHANGED to R.string.camera_test_certificate_changed,
            ConnectionFailure.NO_TLS to R.string.camera_test_no_tls,
            ConnectionFailure.TLS_FAILED to R.string.camera_test_tls_failed,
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
        assertTrue("a picture this phone shows has no sentence of #356", compose.onAllNodesWithTag("camera_test_unplayable_picture").fetchSemanticsNodes().isEmpty())
    }

    /**
     * Issue #356: the test of a stream whose picture no decoder of this phone takes says so, and
     * points to another main stream only where the page lets the user choose one.
     */
    @Test
    fun theTestOfAPictureThisPhoneCannotShowSaysSo() {
        val unplayable = ConnectionTestResult.Reachable(
            listOf(StreamTrack(TrackKind.VIDEO, "video/hevc", "2304x1296", playable = false), StreamTrack(TrackKind.AUDIO, "audio/mp4a-latm", "16000 Hz")),
        )
        var hint by mutableStateOf(true)
        compose.setContent { TestResult(R.string.camera_test_main, unplayable, onAllowLocalNetwork = { }, streamsButton = true, otherStreamHint = hint) }
        val sentence = context.getString(R.string.camera_test_unplayable_picture)
        compose.onNodeWithTag("camera_test_unplayable_picture").assertTextEquals(sentence + " " + context.getString(R.string.camera_test_other_stream_hint))
        compose.runOnIdle { hint = false }
        compose.onNodeWithTag("camera_test_unplayable_picture").assertTextEquals(sentence)
        // No picture track is named, the sound track is.
        val track = { kind: Int -> context.getString(R.string.camera_test_track, context.getString(kind), "") }
        assertTrue(compose.onAllNodes(hasText(track(R.string.track_video), substring = true)).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasText(track(R.string.track_audio), substring = true)).fetchSemanticsNodes().isNotEmpty())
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
        // Issue #261, question 11: the title is a heading for TalkBack, as the state on the home screen.
        compose.onNodeWithTag("alarm_title")
            .assertTextEquals(context.getString(R.string.alarm_title))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        // Minutes and seconds instead of "754 s"; the rest scrolls into view.
        val since = context.getString(R.string.alarm_since, context.getString(R.string.duration_minutes, 12, 34))
        compose.onNodeWithText(since).performScrollTo().assertIsDisplayed()
        button.assertIsDisplayed()
    }

    /**
     * Issue #264 (screens check of PR 296, runs 51290904635 and 51306813604: "NapReceiver" divided
     * on a phone 320 dp wide at twice the font): the app's name on the alarm screen stays one word
     * on one line at every width of a phone and every font size; where it does not fit beside the
     * icon it moves below it, and takes a font step smaller where it fits no line. The name is not
     * translated, so one language is enough. Found by its text, so that the test runs on the code
     * before the fix and fails there for the divided name.
     */
    @Test
    fun theAppsNameOnTheAlarmScreenStaysWhole() {
        var widthDp by mutableStateOf(320)
        var font by mutableStateOf(1f)
        compose.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(widthDp.dp, 640.dp)) then DeviceConfigurationOverride.FontScale(font),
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
        val name = context.getString(R.string.app_name)
        val failures = mutableListOf<String>()
        for (width in listOf(320, 360, 411)) {
            for (scale in listOf(1f, 1.3f, 1.5f, 2f)) {
                compose.runOnIdle {
                    widthDp = width
                    font = scale
                }
                compose.waitForIdle()
                val node = compose.onNode(hasText(name) and hasAnyAncestor(hasTestTag("alarm_content")), useUnmergedTree = true).fetchSemanticsNode()
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                val layout = layouts.single()
                // By the line's width: a centred line stands centred in a paragraph as wide as the room.
                val lineWidth = layout.getLineRight(0) - layout.getLineLeft(0)
                if (layout.lineCount != 1 || layout.isLineEllipsized(0) || lineWidth > layout.size.width + 1f) {
                    failures += "$width dp, font $scale: \"$name\" in ${layout.lineCount} lines, $lineWidth px wide in ${layout.size}"
                }
                if (width == 411 && scale == 1f) {
                    // Where it fits, the name stands beside the icon, as before.
                    val nameBounds = node.boundsInRoot
                    val icon = compose.onAllNodesWithTag("alarm_app_icon", useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                    if (icon == null || nameBounds.left < icon.right || nameBounds.top >= icon.bottom) {
                        failures += "411 dp, font 1.0: the name $nameBounds does not stand beside the icon $icon"
                    }
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * UI review O3: every row of the stream list is at least 48 dp high, also "No background
     * stream" with one line, so that a tap does not pick the neighbouring stream.
     */
    @Test
    fun everyRowOfTheStreamListIsLargeEnoughToTap() {
        compose.setContent {
            StreamPickDialog(
                load = {
                    StreamsResult.Found(
                        listOf(
                            FoundStream("small", 640, 360, "rtsp://192.0.2.10:554/stream2"),
                            FoundStream("large", 1920, 1080, "rtsp://192.0.2.10:554/stream1"),
                        ),
                    )
                },
                currentMain = "",
                currentBackground = "",
                onApply = { _, _ -> },
                onAllowLocalNetwork = { },
                onClose = { },
            )
        }
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("camera_streams_background_none").fetchSemanticsNodes().isNotEmpty() }
        val rows = compose.onAllNodes(
            SemanticsMatcher("a row of the stream list") { node ->
                val tag = node.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
                tag.startsWith("camera_streams_main_") || tag.startsWith("camera_streams_background_")
            },
        ).fetchSemanticsNodes()
        assertEquals("two main streams, two background streams and none", 5, rows.size)
        val least = with(compose.density) { MIN_TOUCH_DP.dp.toPx() }
        for (row in rows) {
            assertTrue("${row.config[SemanticsProperties.TestTag]}: ${row.size.height} px", row.size.height >= least - 0.5f)
        }
    }

    /**
     * UI review O5: while monitoring runs, the rows of the camera page that take no tap (the two
     * streams, "Search for the camera again", "Delete camera") look locked, as Material draws its
     * locked buttons: none of them keeps the full colour of its words.
     */
    @Test
    fun whileMonitoringTheRowsThatTakeNoTapLookLocked() {
        var monitoring by mutableStateOf(false)
        compose.setContent { NapColors(dark = true) { NewCameraScreen(camera = STORED, monitoring = monitoring) } }
        val rows = listOf("camera_streams_start", "camera_streams_background", "camera_search_start", "camera_delete")
        val strongest = rows.associateWith { tag ->
            compose.onNodeWithTag(tag).performScrollTo().assertIsEnabled()
            strongestColour(tag)
        }
        compose.runOnIdle { monitoring = true }
        for (tag in rows) {
            compose.onNodeWithTag(tag).performScrollTo().assertIsNotEnabled()
            val colour = strongest.getValue(tag)
            val pixels = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
            var full = 0
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) if (sameColour(colour, pixels[x, y])) full++
            assertEquals("$tag: pixels in the full colour $colour while locked", 0, full)
        }
    }

    /** The colour of [tag] that stands out most from its background (the pixel at its corner): its words. */
    private fun strongestColour(tag: String): Color {
        val pixels = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
        val ground = pixels[0, 0]
        var strongest = ground
        var most = 0f
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) {
                val pixel = pixels[x, y]
                val distance = abs(pixel.red - ground.red) + abs(pixel.green - ground.green) + abs(pixel.blue - ground.blue)
                if (distance > most) {
                    most = distance
                    strongest = pixel
                }
            }
        }
        assertTrue("$tag shows words on its ground $ground", most > MIN_WORDS_CONTRAST)
        return strongest
    }

    /** O11: the switch of the camera screen is one element with its name, its role and its state. */
    @Test
    fun theSwitchOfTheCameraScreenHasANameARoleAndAState() {
        val empty = STORED.settings.copy(mainUrl = "", backgroundUrl = "", audioOnlyInBackground = false)
        compose.setContent { NewCameraScreen(camera = STORED.copy(settings = empty)) }
        compose.onNodeWithTag("camera_audio_only")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(hasMergedText(context.getString(R.string.camera_audio_only_title)))
            .assertIsOff()

        // Switching it on with an empty address tests nothing and points to the field in error.
        compose.onNodeWithTag("camera_audio_only").performClick()
        compose.onNodeWithTag("camera_audio_only").assertIsOff()
        compose.onNodeWithTag("camera_check_fields").assertExists()
        // The field in error gets the focus, so the keyboard comes up and the page shrinks above
        // it, a few hundred milliseconds after the click. A scroll made while it still moves can
        // leave the message below the page once it has stopped (run 51523643807, API 37.2, a
        // window 320 × 640 dp). So the scroll waits until keyboard and field are at rest; the
        // message is then found with the keyboard open.
        compose.waitUntilAtRest("camera_main_url")
        compose.onNodeWithText(context.getString(R.string.camera_problem_main_url)).performScrollTo().assertIsDisplayed()
    }

    /**
     * Issue #114, g: the page of a stored camera, from the top: when it was checked last, name,
     * sign-in, streams, what holds for it; the rare things below, "Delete camera" at the bottom.
     * TalkBack follows the same order, because it follows the layout.
     */
    @Test
    fun thePageOfAStoredCameraKeepsTheRareThingsAtTheBottom() {
        compose.setContent { NewCameraScreen(camera = STORED) }
        val order = listOf(
            "camera_back",
            "camera_last_check",
            "camera_name",
            "camera_user",
            "camera_password",
            "camera_streams_start",
            "camera_streams_background",
            "camera_audio_only",
            "camera_search_start",
            "camera_main_url",
            "camera_background_url",
            "camera_save",
            "camera_delete",
        )
        val tops = order.map { tag -> compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().top }
        assertEquals("in this order from the top: $order", tops.sorted(), tops)
        assertTrue("one below the other: $tops", tops.zipWithNext().all { (a, b) -> a < b })
        compose.onNodeWithTag("screen_title").assertTextEquals("Test camera").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        // F4: the stream rows name the path, never the sign-in.
        compose.onNodeWithTag("camera_streams_start").assert(hasMergedText("/stream1"))
        compose.onNodeWithTag("camera_last_check").assert(hasMergedText(context.getString(R.string.camera_last_checked_never)))
        // The assistant is for a new camera only.
        assertTrue(compose.onAllNodesWithTag("camera_sections").fetchSemanticsNodes().isEmpty())
    }

    /**
     * Issue #114, d and the decision of 13.12.2026: a new camera starts with the search, and with
     * nothing found the page says what to check, offers to search again (filled) and to enter the
     * camera by hand. The parts of the assistant are one sentence for TalkBack.
     */
    @Test
    fun aNewCameraStartsWithTheSearchAndOffersTheWayByHand() {
        compose.setContent { NewCameraScreen() }
        compose.onNodeWithTag("camera_find_none").assertIsDisplayed()
        assertOnlyFilled("camera_find_again", "camera_by_hand")
        val order = listOf("camera_back", "camera_sections", "camera_find_none", "camera_find_again", "camera_by_hand")
        val tops = order.map { tag -> compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().top }
        assertTrue("one below the other: $order $tops", tops.zipWithNext().all { (a, b) -> a < b })
        compose.onNodeWithTag("camera_sections").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf(context.getString(R.string.camera_sections_now, context.getString(R.string.camera_section_find))),
            ),
        )
    }

    /** Issue #93: the eye shows and hides the password, and says which it does. */
    @Test
    fun theEyeShowsAndHidesThePassword() {
        compose.setContent { NewCameraScreen() }
        byHand()
        val password = compose.onNodeWithTag("camera_password")
        val eye = compose.onNodeWithTag("camera_password_show")
        password.performScrollTo().performTextReplacement("secret")
        // Hidden, the field holds dots; it stays a password field either way (keyboard, autofill).
        password.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        password.assert(!hasEditableText("secret"))
        eye.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_show_password))))

        compose.tapWhenAtRest("camera_password_show")
        password.assert(hasEditableText("secret"))
        eye.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_hide_password))))

        eye.performClick()
        password.assert(!hasEditableText("secret"))
        eye.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_show_password))))
    }

    /**
     * Issue #93: with changes that are not saved, the arrow at the top and Android's back both ask
     * before leaving; without changes, and after "discard", they leave. Issue #114: on a later page
     * of the assistant they go one page back first, with what was typed kept.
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

        byHand()
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        for (back in listOf({ compose.tapWhenAtRest("camera_back") }, { compose.runOnIdle { dispatcher.onBackPressed() } })) {
            // One page back, without a question; then the question.
            back()
            compose.onNodeWithTag("camera_find").assertExists()
            assertTrue(compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty())
            back()
            compose.onNodeWithTag("camera_discard_text").assertTextEquals(context.getString(R.string.camera_discard_text))
            compose.onNodeWithTag("camera_discard_keep").assertTextEquals(context.getString(R.string.action_keep_editing)).performClick()
            assertTrue(compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty())
            compose.runOnIdle { assertEquals(1, left) }
            byHand()
            compose.onNodeWithTag("camera_user").assertTextContains("tester")
        }

        compose.runOnIdle { dispatcher.onBackPressed() }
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
        compose.setContent { NewCameraScreen(camera = STORED, monitoring = true, onBack = { left++ }) }
        compose.onNodeWithTag("camera_save").inReach().assertIsNotEnabled()
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester2")
        compose.tapWhenAtRest("camera_back")
        compose.onNodeWithTag("camera_discard_text").assertTextEquals(context.getString(R.string.camera_discard_text_monitoring))
        compose.onNodeWithTag("camera_discard_keep").performClick()
        compose.onNodeWithTag("camera_user").assertTextContains("tester2")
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
        byHand()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Test camera")

        // The keyboard of the field closes, so that the window is no longer pushed up for it.
        compose.runOnIdle { sounding = true }
        compose.onNodeWithTag("camera_name").assert(SemanticsMatcher.expectValue(SemanticsProperties.Focused, false))
        val acknowledge = compose.onNodeWithTag("camera_acknowledge")
        compose.waitUntil(10_000) { runCatching { acknowledge.assertIsDisplayed() }.isSuccess }
        acknowledge.assertTextEquals(context.getString(R.string.action_acknowledge))
        assertTrue("it stands at the top", acknowledge.getUnclippedBoundsInRoot().top >= compose.onNodeWithTag("camera_back").getUnclippedBoundsInRoot().bottom)
        compose.tapWhenAtRest("camera_acknowledge")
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
        val stored = STORED
        var left = 0
        var saved: Camera? = null
        compose.setContent { NewCameraScreen(camera = stored, onSave = { saved = it }, onBack = { left++ }) }
        val main = compose.onNodeWithTag("camera_main_url")
        val background = compose.onNodeWithTag("camera_background_url")

        // Another host is another camera: the id and the result of the test no longer hold.
        main.performScrollTo().performTextReplacement("rtsp://192.0.2.11:554/stream1")
        background.performScrollTo().performTextReplacement("")
        compose.onNodeWithTag("camera_audio_only").performScrollTo().assertIsOff()
        compose.tapWhenAtRest("camera_back")
        compose.onNodeWithTag("camera_discard").assertExists()
        compose.onNodeWithTag("camera_discard_keep").performClick()

        // Back as it was opened: nothing the user cannot see stays changed, and nothing is checked.
        main.performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream1")
        background.performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream2")
        compose.onNodeWithTag("camera_audio_only").performScrollTo().assertIsOn()
        compose.tapWhenAtRest("camera_save")
        compose.runOnIdle { assertEquals(stored, saved) }
        compose.onNodeWithTag("camera_back").performClick()
        assertTrue(compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty())
        compose.runOnIdle { assertEquals(1, left) }
    }

    /**
     * UI review O2, F38: while the page of a stored camera is open, the service stores the camera
     * anew (found again at another address, or its device id learnt). The page follows what the user
     * did not change, so that saving a new name keeps the newer address and id instead of writing
     * the old ones back; a name the user typed stays.
     */
    @Test
    fun aCameraStoredAnewWhileItsPageIsOpenIsFollowed() {
        var camera by mutableStateOf(STORED)
        var saved: Camera? = null
        compose.setContent { NewCameraScreen(camera = camera, onSave = { saved = it }) }
        // Found again at another address, with the id read there.
        val moved = STORED.copy(
            settings = STORED.settings.copy(
                mainUrl = "rtsp://192.0.2.11:554/stream1",
                backgroundUrl = "rtsp://192.0.2.11:554/stream2",
                deviceId = "urn:uuid:00000000-0000-0000-0000-000000000002",
            ),
        )
        compose.runOnIdle { camera = moved }
        compose.onNodeWithTag("camera_main_url").performScrollTo().assert(hasEditableText(moved.settings.mainUrl))
        compose.onNodeWithTag("camera_background_url").performScrollTo().assert(hasEditableText(moved.settings.backgroundUrl))
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Nursery")
        // The keyboard slides in for the name and moves the pinned button: a tap aimed before that
        // hits nothing (CI 52693311661: the keyboard was shown 0.3 s after the name got the focus,
        // and the tap in between saved nothing).
        compose.tapWhenAtRest("camera_save")
        compose.runOnIdle {
            assertEquals(moved.copy(settings = moved.settings.copy(name = "Nursery")), saved)
            saved = null
        }

        // The id learnt at the same address; the name typed before stays.
        val learnt = moved.copy(settings = moved.settings.copy(deviceId = "urn:uuid:00000000-0000-0000-0000-000000000003"))
        compose.runOnIdle { camera = learnt }
        compose.onNodeWithTag("camera_name").performScrollTo().assert(hasEditableText("Nursery"))
        compose.tapWhenAtRest("camera_save")
        compose.runOnIdle { assertEquals(learnt.copy(settings = learnt.settings.copy(name = "Nursery")), saved) }
    }

    /**
     * Issue #93: the guided way needs no typing of a name, so a found camera without a name gets
     * its model, and one without either the plain word for a camera. The user can change it.
     */
    @Test
    fun aFoundCameraWithoutANameGetsItsModel() {
        compose.setContent { NewCameraScreen(found = listOf(FoundCamera(host = "192.0.2.10", model = "Test model", rtspPorts = listOf(554)))) }
        compose.onNodeWithTag("camera_search_result_192.0.2.10").performClick()
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        compose.onNodeWithTag("camera_name").performScrollTo().assert(hasEditableText("Test model"))
    }

    @Test
    fun aFoundCameraWithoutNameOrModelIsCalledCamera() {
        compose.setContent { NewCameraScreen(found = listOf(FoundCamera(host = "192.0.2.10", rtspPorts = listOf(554)))) }
        compose.onNodeWithTag("camera_search_result_192.0.2.10").performClick()
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        compose.onNodeWithTag("camera_name").performScrollTo().assert(hasEditableText(context.getString(R.string.default_camera_name)))
    }

    /** Issue #114: from the page "find" of the assistant to the fields by hand, the whole address in one. */
    private fun byHand() {
        compose.onNodeWithTag("camera_by_hand").inReach().performClick()
        compose.onNodeWithTag("camera_name").assertExists()
    }

    /**
     * Issue #114, settings A: the settings open on a list of categories, each one element for
     * TalkBack with its name and its values; the way back and the search are at the top. A category
     * opens its own page with its own way back; "Advanced" at its end is closed until it is opened.
     */
    @Test
    fun theSettingsOpenOnAListOfCategories() {
        var left = 0
        compose.setContent { Settings(onBack = { left++ }) }
        val categories = SettingsCategory.entries
        val tops = categories.map { top(it.tag) }
        assertEquals("in the order of the list", tops.sorted(), tops)
        for (category in categories) {
            val row = compose.onNodeWithTag(category.tag)
            row.assertTextContains(context.getString(category.title))
            row.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            assertTrue("${category.tag} has its values", compose.onNodeWithTag(category.tag + "_value", useUnmergedTree = true).fetchSemanticsNode().config
                .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("").isNotBlank())
        }
        val back = compose.onNodeWithTag("settings_back")
        back.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_back))))
        assertTrue("back is at the top", back.getUnclippedBoundsInRoot().bottom <= top(SettingsCategory.ALARM.tag))
        compose.onNodeWithTag("settings_search")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.settings_search))))
        compose.onNodeWithTag("settings_show_setup").performScrollTo()
        compose.onNodeWithTag("settings_safety_note").performScrollTo()

        compose.onNodeWithTag(SettingsCategory.ALARM.tag).performScrollTo().performClick()
        compose.onNodeWithTag("settings_page_back").assertExists()
        compose.onNodeWithTag("screen_title").assertTextEquals(context.getString(R.string.settings_group_alarm))
        compose.onNodeWithTag("settings_grace").assertExists()
        compose.onNodeWithTag("settings_test_alarm_start").performScrollTo()
        for (tag in listOf("settings_detection", "settings_ramp", "settings_repeat", "settings_reconnect_delay")) {
            assertTrue("$tag is advanced", compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty())
        }
        val advanced = compose.onNodeWithTag("settings_advanced_alarm").performScrollTo()
        advanced.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.settings_collapsed)))
        advanced.assertTextContains(context.getString(R.string.settings_advanced))
        advanced.performClick()
        advanced.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.settings_expanded)))
        // "Advanced" is the end of the page: what it opens stands below it.
        for (tag in listOf("settings_detection", "settings_silence_on_reconnect", "settings_ramp", "settings_repeat", "settings_reconnect_delay")) {
            assertTrue("$tag below Advanced", top(tag) > top("settings_advanced_alarm"))
        }

        compose.onNodeWithTag("settings_page_back").performClick()
        compose.onNodeWithTag(SettingsCategory.ALARM.tag).assertExists()
        compose.runOnIdle { assertEquals(0, left) }
        // Opened again while the settings are open, "Advanced" is still open.
        compose.onNodeWithTag(SettingsCategory.ALARM.tag).performClick()
        compose.onNodeWithTag("settings_reconnect_delay").performScrollTo()
        compose.onNodeWithTag("settings_page_back").performClick()
        compose.onNodeWithTag("settings_back").performClick()
        compose.runOnIdle { assertEquals(1, left) }
    }

    /** Issue #114: every row of the single list before still has its place, in its category. */
    @Test
    fun everyRowOfTheFormerListCanBeReached() {
        compose.setContent { Settings() }
        assertEquals("every row of the list has its tag", SettingsItem.entries.map { it.tag }.toSet(), FORMER_ROWS.mapNotNull { settingsItemOf(it)?.tag }.toSet())
        for (tag in FORMER_ROWS) compose.openSetting(tag).assertExists()
    }

    /**
     * "Reset all" is greyed while every setting is at its default, and then says why instead of
     * looking broken; with one setting changed it can be tapped and the line goes.
     */
    @Test
    fun resetAllSaysWhenEverythingIsAtItsDefault() {
        var settings by mutableStateOf(AppSettings())
        compose.setContent { Settings(settings = settings, onChange = { change -> settings = change(settings) }) }
        val atDefault = context.getString(R.string.settings_reset_at_default)
        compose.openSetting("settings_reset_all")
            .assertIsNotEnabled()
            .assertTextContains(context.getString(R.string.settings_reset_text), substring = true)
            .assertTextContains(atDefault, substring = true)
        compose.runOnIdle { settings = settings.copy(alarmVibration = !settings.alarmVibration) }
        compose.onNodeWithTag("settings_reset_all").assertIsEnabled()
        assertTrue(compose.onAllNodesWithText(atDefault, substring = true).fetchSemanticsNodes().isEmpty())
    }

    /** Issue #114: the line under a category names its values as they are now. */
    @Test
    fun theValuesUnderACategoryFollowTheSettings() {
        var settings by mutableStateOf(AppSettings())
        compose.setContent { Settings(settings = settings, onChange = { change -> settings = change(settings) }) }
        fun value(category: SettingsCategory) = compose.onNodeWithTag(category.tag + "_value", useUnmergedTree = true)
        value(SettingsCategory.ALARM).assertTextEquals(
            listOf(
                context.getString(R.string.settings_summary_grace, 30),
                context.getString(R.string.settings_summary_sound_phone),
                context.getString(R.string.settings_summary_vibration_on),
            ).joinToString(" · "),
        )
        value(SettingsCategory.WARNINGS).assertTextContains(context.getString(R.string.settings_summary_battery, 15), substring = true)

        // Changed on its page, the line says so once the list is back.
        compose.openSetting("settings_vibration").performClick()
        compose.onNodeWithTag("settings_grace_more").performClick()
        compose.onNodeWithTag("settings_page_back").performClick()
        value(SettingsCategory.ALARM).assertTextEquals(
            listOf(
                context.getString(R.string.settings_summary_grace, 31),
                context.getString(R.string.settings_summary_sound_phone),
                context.getString(R.string.settings_summary_vibration_off),
            ).joinToString(" · "),
        )
        compose.runOnIdle { settings = settings.copy(lowBatteryPercent = null, theme = Theme.FOLLOW_SYSTEM, warnOnBluetoothOutput = false) }
        value(SettingsCategory.WARNINGS).assertTextContains(context.getString(R.string.settings_summary_battery_off), substring = true)
        // A warning that is off is named on the list.
        value(SettingsCategory.WARNINGS).assertTextContains(context.getString(R.string.settings_summary_bluetooth_off), substring = true)
        value(SettingsCategory.DISPLAY).assertTextContains(context.getString(R.string.settings_summary_follow_system), substring = true)
    }

    /**
     * F8a, issues #242 and #267: picture-in-picture is on by default and named on the list while
     * on, and says so where the phone has none (it cannot be switched on then, shows off and is
     * not named) or Android switched it off for the app (it can, and the line says that nothing
     * happens until Android allows it).
     */
    @Test
    fun pictureInPictureIsOnByDefaultNamedOnTheListAndSaysWhatThePhoneAllows() {
        var settings by mutableStateOf(AppSettings())
        var support by mutableStateOf(PictureInPictureSupport.AVAILABLE)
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
                pictureInPictureSupport = support,
            )
        }
        val summary = context.getString(R.string.settings_summary_pip)
        fun value() = compose.onNodeWithTag(SettingsCategory.DISPLAY.tag + "_value", useUnmergedTree = true)
        value().assertTextContains(summary, substring = true)
        val row = compose.openSetting("settings_picture_in_picture")
        row.assertIsOn().assertIsEnabled()
        compose.onNodeWithText(context.getString(R.string.setting_pip_text)).assertExists()
        compose.onAllNodesWithText(context.getString(R.string.setting_pip_not_on_this_phone)).assertCountEquals(0)
        compose.onAllNodesWithText(context.getString(R.string.setting_pip_off_in_android)).assertCountEquals(0)

        row.performClick()
        compose.runOnIdle { assertEquals(AppSettings(pictureInPicture = false), settings) }
        row.assertIsOff()
        compose.onNodeWithTag("settings_page_back").performClick()
        assertTrue(
            "not named while off",
            value().fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().none { summary in it.text },
        )
        compose.openSetting("settings_picture_in_picture").performClick()
        compose.runOnIdle { assertEquals(AppSettings(), settings) }

        // Switched off for the app in Android: it can still be switched, and the line says why nothing happens.
        compose.runOnIdle { support = PictureInPictureSupport.OFF_IN_ANDROID }
        compose.openSetting("settings_picture_in_picture").assertIsEnabled()
        compose.onNodeWithText(context.getString(R.string.setting_pip_off_in_android)).assertExists()

        // A phone without picture-in-picture: it cannot be switched on, and the line says so. On by
        // default, it shows off and is not named on the list.
        compose.runOnIdle { support = PictureInPictureSupport.NOT_ON_THIS_PHONE }
        compose.onNodeWithTag("settings_picture_in_picture").assertIsNotEnabled().assertIsOff()
        compose.onNodeWithText(context.getString(R.string.setting_pip_not_on_this_phone)).assertExists()
        compose.onNodeWithTag("settings_page_back").performClick()
        assertTrue(
            "not named where the phone has none",
            value().fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().none { summary in it.text },
        )
    }

    /**
     * Issue #114: the search finds a setting by the words it shows and opens its page there, with
     * "Advanced" open and the row in view. Back leads to the results, then to the list.
     */
    @Test
    fun theSearchFindsASettingAndOpensItsPage() {
        compose.setContent { DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 640.dp))) { Settings() } }
        compose.onNodeWithTag("settings_search").performClick()
        compose.onNodeWithTag("settings_search_field").performTextInput("longest wait")
        val result = compose.onNodeWithTag("settings_search_result_reconnect_delay")
        result.assertTextContains(context.getString(R.string.setting_reconnect_delay_title))
        result.assertTextContains(context.getString(R.string.settings_group_alarm))
        compose.tapWhenAtRest("settings_search_result_reconnect_delay")
        compose.onNodeWithTag("settings_reconnect_delay").assertIsDisplayed()
        compose.onNodeWithTag("settings_advanced_alarm")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.settings_expanded)))

        compose.onNodeWithTag("settings_page_back").performClick()
        compose.onNodeWithTag("settings_search_result_reconnect_delay").assertExists()
        compose.onNodeWithTag("settings_search_field").performTextReplacement("nothing like this")
        compose.onNodeWithTag("settings_search_empty").assertExists()
        compose.tapWhenAtRest("settings_search_back")
        compose.onNodeWithTag("settings_back").assertExists()
        // A row on the list itself is found as well, and the list comes back with it.
        compose.onNodeWithTag("settings_search").performClick()
        compose.onNodeWithTag("settings_search_field").performTextInput("setup")
        compose.tapWhenAtRest("settings_search_result_show_setup")
        compose.onNodeWithTag("settings_show_setup").assertIsDisplayed()
    }

    /**
     * Issue #114: a row the search led to is lit once. Left before its light is out, the page opens
     * the next time at its top, not at that row again.
     */
    @Test
    fun aRowFoundBySearchIsLitOnlyOnce() {
        compose.setContent { DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 640.dp))) { Settings() } }
        compose.onNodeWithTag("settings_search").performClick()
        compose.onNodeWithTag("settings_search_field").performTextInput("longest wait")
        // The results are there before the clock stops.
        compose.onNodeWithTag("settings_search_result_reconnect_delay").assertExists()
        // The tap below runs on a stopped clock, so the keyboard is waited for before it stops.
        compose.waitUntilAtRest("settings_search_result_reconnect_delay")
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("settings_search_result_reconnect_delay").performClick()
            repeat(3) { compose.mainClock.advanceTimeByFrame() }
            compose.onNodeWithTag("settings_page_back").performClick()
            repeat(3) { compose.mainClock.advanceTimeByFrame() }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        // Back on the results where they were, then the list, then the page as usual.
        compose.onNodeWithTag("settings_search_result_reconnect_delay").assertIsDisplayed()
        compose.onNodeWithTag("settings_search_back").performClick()
        compose.onNodeWithTag(SettingsCategory.ALARM.tag).performClick()
        compose.onNodeWithTag("settings_grace").assertIsDisplayed()
        compose.onNodeWithTag("settings_reconnect_delay").assertIsNotDisplayed()
    }

    /** The same in German, with umlauts typed or not. */
    @Test
    fun theSearchFindsASettingInGerman() {
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("de"))) { Settings() }
        }
        compose.onNodeWithTag("settings_search").performClick()
        compose.onNodeWithTag("settings_search_field").performTextInput("Medienlautstarke")
        compose.onNodeWithTag("settings_search_result_volume_warning").assertTextContains("Medienlautstärke", substring = true)
        compose.onNodeWithTag("settings_search_field").performTextReplacement("Bild Sperrbildschirm")
        compose.tapWhenAtRest("settings_search_result_picture_lock_screen")
        compose.onNodeWithTag("settings_picture_lock_screen").assertIsDisplayed()
        compose.onNodeWithTag("screen_title").assertTextEquals("Anzeige")
    }

    /** Issue #114: back from a page, the list stands where it was scrolled to. */
    @Test
    fun theListKeepsItsPlaceWhileAPageIsOpen() {
        compose.setContent { DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 320.dp))) { Settings() } }
        compose.onNodeWithTag("settings_safety_note").performScrollTo()
        compose.onNodeWithTag(SettingsCategory.FILE.tag).performScrollTo()
        val before = top("settings_safety_note")
        compose.onNodeWithTag(SettingsCategory.FILE.tag).performClick()
        compose.onNodeWithTag("settings_page_back").performClick()
        compose.onNodeWithTag("settings_safety_note").assertIsDisplayed()
        assertEquals(before.value, top("settings_safety_note").value, 1f)
    }

    /**
     * Issue #114: at 320 dp and twice the font size the lines of the list wrap or end in "…", and
     * the "−" and "+" of a number stay within the screen.
     */
    @Test
    fun theSettingsFitASmallScreenWithALargeFont() {
        compose.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then DeviceConfigurationOverride.FontScale(2f),
            ) {
                Settings()
            }
        }
        val width = 320.dp
        for (category in SettingsCategory.entries) {
            val row = compose.onNodeWithTag(category.tag).performScrollTo().getUnclippedBoundsInRoot()
            assertTrue("${category.tag} within the screen: $row", row.right <= width + 1.dp)
        }
        compose.onNodeWithTag(SettingsCategory.ALARM.tag).performScrollTo().performClick()
        for (tag in listOf("settings_grace_less", "settings_grace_more")) {
            val button = compose.onNodeWithTag(tag).performScrollTo()
            button.assertIsDisplayed().assertIsEnabled()
            assertTrue("$tag within the screen", button.getUnclippedBoundsInRoot().right <= width + 1.dp)
        }
    }

    @Composable
    private fun Settings(
        settings: AppSettings = AppSettings(),
        onChange: ((AppSettings) -> AppSettings) -> Unit = { },
        onBack: () -> Unit = { },
    ) {
        SettingsScreen(
            settings = settings,
            monitoring = false,
            onChange = onChange,
            fileNote = null,
            fileNoteNames = "",
            onExport = { },
            onImport = { },
            onShowSetup = { },
            onBack = onBack,
        )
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
        // Issue #114: on a page of its own, "Connection to the camera", not folded away.
        val switch = compose.openSetting("settings_vpn_mobile")
        compose.onNodeWithTag("screen_title").assertTextEquals(context.getString(R.string.settings_group_connection))
        switch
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
        compose.openSetting("settings_safety_note").performClick()
        compose.onNodeWithTag("safety_note_network").assertTextEquals(context.getString(R.string.setup_safety_unencrypted_vpn))
        compose.onNodeWithTag("settings_safety_note_close").performClick()
        // The list names it under its category.
        compose.onNodeWithTag(SettingsCategory.CONNECTION.tag + "_value", useUnmergedTree = true)
            .assertTextEquals(context.getString(R.string.settings_summary_vpn_mobile))

        // Off again: at once, without a question.
        compose.openSetting("settings_vpn_mobile").performClick()
        assertTrue(compose.onAllNodesWithTag("settings_vpn_mobile_dialog").fetchSemanticsNodes().isEmpty())
        compose.runOnIdle { assertEquals(AppSettings(), settings) }
        compose.openSetting("settings_safety_note").performClick()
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
        var warning = Color.Unspecified
        var alarmRed = Color.Unspecified
        compose.setContent {
            NapColors(dark = true) {
                warning = NapTheme.extended.warning
                alarmRed = MaterialTheme.colorScheme.error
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
        }
        compose.openSetting("settings_vpn_mobile").assertIsOn()
        compose.onNodeWithTag("settings_vpn_mobile_running").performScrollTo()
            .assertTextEquals(context.getString(R.string.setting_vpn_mobile_running))
        // UI review O1, F8: in the colour of a warning; the red belongs to the alarm alone.
        val pixels = compose.onNodeWithTag("settings_vpn_mobile_running").captureToImage().toPixelMap()
        var inWarning = 0
        var inRed = 0
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) {
                if (sameColour(warning, pixels[x, y])) inWarning++
                if (sameColour(alarmRed, pixels[x, y])) inRed++
            }
        }
        assertEquals("pixels of the note in the alarm red", 0, inRed)
        assertTrue("the note is drawn in the warning colour", inWarning > 0)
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
        // Issue #114: the search runs at once on the page "Find" of a new camera.
        compose.setContent { NewCameraScreen(problem = SearchProblem.THROUGH_VPN) }
        compose.onNodeWithTag("camera_search_through_vpn").assertTextEquals(context.getString(R.string.camera_search_through_vpn))
        // "Enter by hand" stays the way on.
        compose.onNodeWithTag("camera_by_hand").assertExists()
    }

    /** N4a, issue #114: the settings search finds the way through a VPN by the words people use. */
    @Test
    fun theSearchFindsTheWayThroughAVpn() {
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("de"))) { Settings() }
        }
        compose.onNodeWithTag("settings_search").performClick()
        for (words in listOf("VPN", "mobile Daten", "unterwegs")) {
            compose.onNodeWithTag("settings_search_field").performTextReplacement(words)
            compose.onNodeWithTag("settings_search_result_vpn_over_mobile_data").assertExists()
        }
        compose.tapWhenAtRest("settings_search_result_vpn_over_mobile_data")
        compose.onNodeWithTag("settings_vpn_mobile").assertIsDisplayed()
        compose.onNodeWithTag("screen_title").assertTextEquals("Verbindung zur Kamera")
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
        var settings by mutableStateOf(AppSettings())
        var support by mutableStateOf(PictureInPictureSupport.AVAILABLE)
        val situation = SetupSituation(localNetworkPermission = false)
        val total = FirstStart.steps(situation).size
        compose.setContent {
            SetupScreen(
                step = step,
                situation = situation,
                camera = camera,
                settings = settings,
                monitoring = false,
                deviceState = { READY },
                onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onFixStartProblem = { },
                onOpenCamera = { },
                onNext = { },
                onBack = { },
                pictureInPictureSupport = support,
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
        // Issue #267: and a word about the small window, on by default, only where it can open.
        compose.onNodeWithTag("setup_picture_in_picture").performScrollTo()
            .assertTextEquals(context.getString(R.string.setup_picture_in_picture))
        compose.runOnIdle { settings = AppSettings(pictureInPicture = false) }
        compose.onAllNodesWithTag("setup_picture_in_picture").assertCountEquals(0)
        compose.runOnIdle {
            settings = AppSettings()
            support = PictureInPictureSupport.NOT_ON_THIS_PHONE
        }
        compose.onAllNodesWithTag("setup_picture_in_picture").assertCountEquals(0)
        compose.runOnIdle { support = PictureInPictureSupport.OFF_IN_ANDROID }
        compose.onAllNodesWithTag("setup_picture_in_picture").assertCountEquals(0)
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

    /** The colour of a drawn pixel, within the rounding of the capture. */
    private fun sameColour(expected: Color, actual: Color): Boolean =
        abs(expected.red - actual.red) < COLOUR_TOLERANCE &&
            abs(expected.green - actual.green) < COLOUR_TOLERANCE &&
            abs(expected.blue - actual.blue) < COLOUR_TOLERANCE

    private fun hasEditableText(text: String) = SemanticsMatcher("has the editable text \"$text\"") { node ->
        node.config.getOrNull(SemanticsProperties.EditableText)?.text == text
    }

    private fun hasMergedText(text: String) = SemanticsMatcher("has the text \"$text\"") { node ->
        node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == text }
    }

    private companion object {
        /** Two colours count as one within this distance per channel (0 to 1). */
        const val COLOUR_TOLERANCE = 0.02f

        /** Words stand out from their ground by more than this, summed over the three channels. */
        const val MIN_WORDS_CONTRAST = 0.5f

        /** The least size of what can be tapped (O11, Material). */
        const val MIN_TOUCH_DP = 48

        /** How long the stream list may take to show what the made-up camera offers. */
        const val UI_WAIT_MS = 5_000L
        /** A stored camera with a device id (F38) and "audio only in the background". */
        val STORED = Camera(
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

        /** Issue #114: every row of the single list of settings before the categories, by its tag. */
        val FORMER_ROWS = listOf(
            "settings_grace",
            "settings_vibration",
            "settings_alarm_sound",
            "settings_test_alarm_start",
            "settings_alarm_maximum",
            "settings_detection",
            "settings_silence_on_reconnect",
            "settings_ramp",
            "settings_ramp_seconds",
            "settings_repeat",
            "settings_reconnect_delay",
            "settings_call_quieter",
            "settings_noise_vibration_always",
            "settings_noise_vibration_when_inaudible",
            "settings_noise_vibration_never",
            "settings_silence_hint",
            "settings_silence_hint_minutes",
            "settings_battery_warning",
            "settings_battery_warning_percent",
            "settings_volume_warning",
            "settings_volume_warning_percent",
            "settings_alarm_volume_warning",
            "settings_bluetooth_warning",
            "settings_theme_system",
            "settings_keep_screen_on",
            // F8a, issue #242: came after the categories, and must be reachable all the same.
            "settings_picture_in_picture",
            "settings_level_in_notification",
            "settings_notification_picture",
            "settings_picture_lock_screen",
            "settings_picture_zoom",
            "settings_start_after_restart",
            "settings_vpn_mobile",
            "settings_diagnostic_log",
            "settings_rtp_wrap_guard",
            "settings_session_renewal",
            "settings_log_view",
            "settings_log_share",
            "settings_log_save",
            "settings_log_clear",
            "settings_share_log",
            "settings_export",
            "settings_import",
            "settings_reset_all",
            "settings_show_setup",
            "settings_safety_note",
            // G6: added after the categories, on the list itself.
            "settings_privacy_policy",
            "settings_legal_notice",
            // O2b, issue #262: added after the categories, on the list itself.
            "settings_licences",
        )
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
