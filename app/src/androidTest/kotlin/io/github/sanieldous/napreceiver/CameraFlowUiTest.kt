package io.github.sanieldous.napreceiver

import android.content.Context
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.camera.StreamTrack
import io.github.sanieldous.napreceiver.core.camera.TrackKind
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.data.LastCheck
import io.github.sanieldous.napreceiver.discovery.FoundStream
import io.github.sanieldous.napreceiver.discovery.SearchProblem
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.discovery.StreamsResult
import io.github.sanieldous.napreceiver.playback.LevelMeter
import io.github.sanieldous.napreceiver.playback.LiveCheck
import io.github.sanieldous.napreceiver.playback.LivePreview
import io.github.sanieldous.napreceiver.ui.CameraScreen
import io.github.sanieldous.napreceiver.ui.FilledButton
import io.github.sanieldous.napreceiver.ui.SLOW_CHECK_MS
import io.github.sanieldous.napreceiver.ui.SWAP_GUARD_MS
import io.github.sanieldous.napreceiver.ui.checkTime
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transformWhile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #114, camera variant A, with made-up cameras: the assistant for a new camera (find, sign
 * in, check) and the page of a stored camera, in each of the cases a to g and f1 to f3 of the
 * issue, the way back, and an alarm on every page and during the change of a page.
 */
@RunWith(AndroidJUnit4::class)
class CameraFlowUiTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @get:Rule
    val compose = createComposeRule()

    private val search = MutableStateFlow(SearchState())
    private var checked = mutableListOf<String>()
    private var check: suspend (String) -> LiveCheck = { LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) }
    private var streams: StreamsResult = StreamsResult.NoAnswer
    private var saved: Camera? = null
    private var passed: LastCheck? = null
    private var allowed = 0
    private var sounding by mutableStateOf(false)
    private var monitoring by mutableStateOf(false)
    private var testAlarm by mutableStateOf(false)
    private var left = 0
    private val asked = mutableListOf<String>()
    private var height by mutableStateOf<Dp?>(null)
    private var german = false
    private var lastCheck: LastCheck? = null

    // The lifecycle the screen sees, so that a test can send the app to the background.
    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    private fun screen(camera: Camera? = null) {
        compose.setContent {
            val window = height?.let { Modifier.fillMaxWidth().height(it) } ?: Modifier.fillMaxSize()
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                if (german) {
                    DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList("de"))) {
                        Box(window) { CameraUnderTest(camera) }
                    }
                } else {
                    Box(window) { CameraUnderTest(camera) }
                }
            }
        }
    }

    @Composable
    private fun CameraUnderTest(camera: Camera?) {
        CameraScreen(
            camera = camera,
            newId = { "new" },
            credentialsLost = false,
            monitoring = monitoring,
            busy = false,
            saveFailed = false,
            onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
            onTestAudioOnly = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
            onAllowLocalNetwork = { allowed++ },
            // Ends with the first state that says so, like the real search.
            onSearch = { search.takeWhileIncluding { !it.finished } },
            onFindStreams = { host, _, _, _, _ ->
                asked += host
                streams
            },
            onSave = { saved = it },
            onDelete = { },
            onBack = { left++ },
            alarmSounding = sounding,
            onAcknowledge = { sounding = false },
            testAlarmSounding = testAlarm,
            onAcknowledgeTestAlarm = { testAlarm = false },
            onCheck = { url ->
                checked += url
                check(url)
            },
            onCheckPassed = { passed = it },
            lastCheck = lastCheck,
        )
    }

    /** Owner, 13.12.2026: "Enter by hand" during the search, with results, and without. */
    @Test
    fun enteringByHandIsAlwaysOffered() {
        screen()
        compose.onNodeWithTag("camera_find_radar").assertExists()
        compose.onNodeWithTag("camera_by_hand").inReach().assertIsDisplayed()
        // a: what is found shows while the search goes on.
        search.value = SearchState(cameras = listOf(TAPO))
        compose.onNodeWithTag("camera_search_result_192.0.2.10").assertExists()
        compose.onNodeWithTag("camera_by_hand").inReach().assertIsDisplayed()
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        compose.onNodeWithTag("camera_find_title").assertTextEquals(context.resources.getQuantityString(R.plurals.camera_find_found, 1, 1))
        compose.onNodeWithTag("camera_by_hand").inReach().assertIsDisplayed()
    }

    /** c: several cameras; a device without a port for streams is greyed at the end and cannot be picked. */
    @Test
    fun severalCamerasArePickedFromAList() {
        search.value = SearchState(cameras = listOf(OTHER_DEVICE, TAPO, REOLINK), finished = true)
        screen()
        compose.onNodeWithTag("camera_find_next").assertIsNotEnabled()
        compose.onNodeWithTag("camera_search_result_192.0.2.99").assertIsNotEnabled()
        val tops = listOf("192.0.2.10", "192.0.2.11", "192.0.2.99").map { compose.onNodeWithTag("camera_search_result_$it").getUnclippedBoundsInRoot().top }
        assertEquals("the device without a port is last", tops.sorted(), tops)
        compose.onNodeWithTag("camera_search_result_192.0.2.11").performClick()
        compose.onNodeWithTag("camera_find_next").assertIsEnabled().inReach().performClick()
        compose.onNodeWithTag("camera_name").assert(hasEditableText("Reolink"))
        compose.onNodeWithTag("camera_signin_found").assertExists()
    }

    /**
     * c, review of #124, finding 5: while the search runs nothing is picked for the user, also when
     * one camera has come so far; a second may still come. "Continue" needs a choice.
     */
    @Test
    fun nothingIsPickedWhileTheSearchRuns() {
        screen()
        search.value = SearchState(cameras = listOf(TAPO))
        compose.onNodeWithTag("camera_find_next").assertIsNotEnabled()
        search.value = SearchState(cameras = listOf(TAPO, REOLINK))
        search.value = SearchState(cameras = listOf(TAPO, REOLINK), finished = true)
        compose.onNodeWithTag("camera_find_next").assertIsNotEnabled()
        // A single camera is picked only once the search has ended.
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        compose.onNodeWithTag("camera_find_again").performScrollTo().performClick()
        compose.onNodeWithTag("camera_find_next").assertIsEnabled()
    }

    /** Review of #124, finding 5: "by hand" starts only from a camera the user chose, and what the app filled in is no change. */
    @Test
    fun byHandStartsOnlyFromACameraTheUserChose() {
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        screen()
        // Picked by the app alone: by hand starts empty.
        compose.onNodeWithTag("camera_by_hand").inReach().performClick()
        compose.onNodeWithTag("camera_host").assert(hasEditableText(""))
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_back").performClick()
        compose.runOnIdle { assertEquals("left without a question", 1, left) }
    }

    /** Review of #124, finding 5: tapped by the user, the camera is the start, and leaving untouched asks nothing. */
    @Test
    fun byHandStartsFromTheCameraTapped() {
        search.value = SearchState(cameras = listOf(TAPO, REOLINK), finished = true)
        screen()
        compose.onNodeWithTag("camera_search_result_192.0.2.11").performClick()
        compose.onNodeWithTag("camera_by_hand").inReach().performClick()
        compose.onNodeWithTag("camera_host").assert(hasEditableText("192.0.2.11"))
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_back").performClick()
        assertFalse("nothing typed, nothing asked", has("camera_discard"))
        compose.runOnIdle { assertEquals(1, left) }
    }

    /**
     * Review of #124, finding 6: an address typed letter by letter does not move a sign-in out of it
     * before it is whole; when the field is left it moves, and an empty part empties nothing.
     */
    @Test
    fun anAddressTypedLetterByLetterKeepsTheSignIn() {
        search.value = SearchState(finished = true)
        screen()
        compose.enterCameraByHand()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Test camera")
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement(PASSWORD)
        val typed = "rtsp://bob@192.0.2.10:554/stream1"
        compose.onNodeWithTag("camera_main_url").performScrollTo().performClick()
        for (char in typed) compose.onNodeWithTag("camera_main_url").performTextInput(char.toString())
        compose.onNodeWithTag("camera_main_url").assert(hasEditableText(typed))
        compose.onNodeWithTag("camera_user").assert(hasEditableText("tester"))
        // Left: the user name moves, the password typed before stays.
        compose.onNodeWithTag("camera_user").performScrollTo().performClick()
        compose.onNodeWithTag("camera_main_url").assert(hasEditableText("rtsp://192.0.2.10:554/stream1"))
        compose.onNodeWithTag("camera_user").assert(hasEditableText("bob"))
        compose.tapWhenAtRest("camera_signin_next")
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.runOnIdle { assertEquals(listOf("rtsp://bob:secret@192.0.2.10:554/stream1"), checked) }
    }

    /** Review of #124, finding 6: a pasted address with an @ in its password keeps the password whole. */
    @Test
    fun aPastedPasswordWithAnAtStaysWhole() {
        search.value = SearchState(finished = true)
        screen()
        compose.enterCameraByHand()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Test camera")
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://tester:p@ss@192.0.2.10:554/stream1")
        compose.onNodeWithTag("camera_main_url").assert(hasEditableText("rtsp://192.0.2.10:554/stream1"))
        compose.onNodeWithTag("camera_credentials_moved").assertExists()
        // "Done" on the keyboard of the password goes on, like the button.
        compose.onNodeWithTag("camera_password").performScrollTo().performClick()
        compose.onNodeWithTag("camera_password").performImeAction()
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.runOnIdle { assertEquals(listOf("rtsp://tester:p%40ss@192.0.2.10:554/stream1"), checked) }
    }

    /**
     * F36, issue #430: the page names the phone's own hotspot only where it is searched, and says so
     * when a VPN app keeps the search out of it, beside a Wi-Fi and without one.
     */
    @Test
    fun thePageNamesTheHotspotOnlyWhereItIsSearched() {
        fun shown(id: Int) = compose.onAllNodesWithText(context.getString(id), substring = true).fetchSemanticsNodes().isNotEmpty()
        search.value = SearchState()
        screen()
        compose.waitForIdle()
        assertTrue("the Wi-Fi alone", shown(R.string.camera_find_where) && !shown(R.string.camera_find_where_hotspot))
        search.value = SearchState(inHotspot = true)
        compose.waitForIdle()
        assertTrue("the hotspot too", shown(R.string.camera_find_where_hotspot))
        search.value = SearchState(finished = true, inHotspot = true)
        compose.waitForIdle()
        assertTrue("nothing found, the hotspot too", shown(R.string.camera_find_none_wifi_hotspot))
        assertFalse("no VPN", has("camera_hotspot_behind_vpn"))

        // A search that has ended shows nothing new; the next one does.
        fun searchAgain(result: SearchState) {
            search.value = result
            compose.onNodeWithTag("camera_find_again").inReach().performClick()
            compose.waitForIdle()
        }
        searchAgain(SearchState(finished = true, hotspotBehindVpn = true))
        assertTrue("nothing found in the Wi-Fi", shown(R.string.camera_find_none_wifi) && !shown(R.string.camera_find_none_wifi_hotspot))
        assertTrue("and the VPN is named beside it", has("camera_hotspot_behind_vpn"))
        searchAgain(SearchState(finished = true, problem = SearchProblem.HOTSPOT_BEHIND_VPN))
        // The note alone was on the page before too: only the title tells this result from the last one.
        assertFalse("the result before is gone", has("camera_find_none"))
        assertTrue("no search through a VPN app", shown(R.string.camera_find_through_vpn_title))
        assertTrue("the VPN is named", has("camera_hotspot_behind_vpn"))
        assertFalse("and not a missing Wi-Fi", shown(R.string.camera_search_no_wifi))
        compose.onNodeWithTag("camera_by_hand").inReach().assertIsDisplayed()
    }

    /** d: nothing found says what to check; N5a: a missing permission is offered. */
    @Test
    fun withNothingFoundThePageSaysWhatToCheck() {
        search.value = SearchState(finished = true)
        screen()
        compose.onNodeWithTag("camera_find_none").assertIsDisplayed()
        compose.onNodeWithTag("camera_find_again").assert(SemanticsMatcher.expectValue(FilledButton, true))
        compose.onNodeWithTag("camera_by_hand").inReach().assertIsDisplayed()

        search.value = SearchState(finished = true, problem = SearchProblem.PERMISSION_MISSING)
        compose.onNodeWithTag("camera_find_again").inReach().performClick()
        // N5a: allowing is the main action of the page, filled.
        compose.onNodeWithTag("camera_find_allow").inReach().assert(SemanticsMatcher.expectValue(FilledButton, true)).performClick()
        compose.runOnIdle { assertEquals(1, allowed) }
        compose.onNodeWithTag("camera_by_hand").inReach().assertIsDisplayed()
    }

    /** b1, b2, b3: a found camera is signed in to, asked for its streams, checked and saved. */
    @Test
    fun aFoundCameraIsCheckedAndSaved() {
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        streams = StreamsResult.Found(
            listOf(
                FoundStream("small", 640, 360, "rtsp://192.0.2.10:554/stream2"),
                FoundStream("large", 1920, 1080, "rtsp://192.0.2.10:554/stream1"),
            ),
        )
        screen()
        // One camera found is picked already.
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        compose.onNodeWithTag("camera_name").assert(hasEditableText("Tapo C110"))
        compose.onNodeWithTag("camera_account_hint").assertExists()
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        compose.tapWhenAtRest("camera_signin_next")

        compose.waitUntil(5_000) { has("camera_check_passed") }
        for (row in listOf("reachable", "signed_in", "streams", "picture", "sound")) compose.onNodeWithTag("camera_check_row_$row").assertExists()
        compose.onNodeWithTag("camera_check_row_streams").assertTextContains(
            context.resources.getQuantityString(R.plurals.camera_row_streams, 2, 2),
        )
        // The background stream first, then the main stream, which keeps playing for the page.
        compose.runOnIdle {
            assertEquals(listOf("rtsp://tester:secret@192.0.2.10:554/stream2", "rtsp://tester:secret@192.0.2.10:554/stream1"), checked)
        }
        compose.tapWhenAtRest("camera_save")
        compose.runOnIdle {
            val camera = checkNotNull(saved)
            assertEquals("rtsp://192.0.2.10:554/stream1", camera.settings.mainUrl)
            assertEquals("rtsp://192.0.2.10:554/stream2", camera.settings.backgroundUrl)
            assertEquals("urn:uuid:tapo", camera.settings.deviceId)
            assertEquals(Credentials("tester", "secret"), camera.credentials)
            assertEquals("rtsp://192.0.2.10:554/stream1", checkNotNull(passed).mainUrl)
            assertTrue(checkNotNull(passed).picture)
        }
    }

    /** e: the manufacturer suggests the path; a whole address pasted is split, its sign-in moved. */
    @Test
    fun byHandTheManufacturerSuggestsThePath() {
        search.value = SearchState(finished = true)
        screen()
        compose.enterCameraByHand(whole = false)
        compose.onNodeWithTag("camera_path").assert(hasEditableText("/stream1"))
        compose.onNodeWithTag("camera_maker_Reolink").performScrollTo().performClick()
        compose.onNodeWithTag("camera_path").assert(hasEditableText("/h264Preview_01_main"))
        compose.onNodeWithTag("camera_maker_Hikvision").performScrollTo().performClick()
        compose.onNodeWithTag("camera_path").assert(hasEditableText("/Streaming/Channels/101"))
        compose.onNodeWithTag("camera_maker_Dahua").performScrollTo().performClick()
        compose.onNodeWithTag("camera_path").assert(hasEditableText("/cam/realmonitor?channel=1&subtype=0"))

        // Pasted into the address field: the parts go to their fields, the sign-in to its own (F4).
        compose.onNodeWithTag("camera_host").performScrollTo().performTextReplacement("rtsp://tester:secret@192.0.2.10:8554/cam")
        compose.onNodeWithTag("camera_host").assert(hasEditableText("192.0.2.10"))
        compose.onNodeWithTag("camera_port").assert(hasEditableText("8554"))
        compose.onNodeWithTag("camera_path").assert(hasEditableText("/cam"))
        compose.onNodeWithTag("camera_user").assert(hasEditableText("tester"))
        compose.onNodeWithTag("camera_credentials_moved").assertExists()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Test camera")
        compose.tapWhenAtRest("camera_signin_next")
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.runOnIdle { assertEquals(listOf("rtsp://tester:secret@192.0.2.10:8554/cam"), checked) }
    }

    /** f1: a refused password leads back to the sign-in, the field in error, the hint kept. */
    @Test
    fun aRefusedPasswordLeadsBackToTheSignIn() {
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.AUTHENTICATION_FAILED, "401"), false, null) }
        enterByHand()
        compose.waitUntil(5_000) { has("camera_sign_in_refused") }
        compose.onNodeWithTag("camera_password").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        compose.onNodeWithTag("camera_account_hint").assertExists()
        compose.onNodeWithTag("camera_user").assert(hasEditableText("tester"))
        compose.onNodeWithTag("camera_signin_next").assertTextEquals(context.getString(R.string.action_try_again))
        // Typed anew, the error goes.
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret2")
        assertFalse(has("camera_sign_in_refused"))
    }

    /** f2: without sound the camera cannot be saved, not even without the check. */
    @Test
    fun withoutSoundTheCameraIsNotSaved() {
        check = { LiveCheck(PICTURE_AND_SOUND, soundArrived = false, preview = null) }
        enterByHand()
        compose.waitUntil(5_000) { has("camera_check_no_sound") }
        assertFalse(has("camera_save"))
        assertFalse(has("camera_save_unchecked"))
        compose.onNodeWithTag("camera_check_row_sound").assertTextContains(context.getString(R.string.camera_row_sound_failed))
        // Track named, nothing arrived: said as such, and the track is no "sound".
        compose.onNodeWithTag("camera_check_no_sound").assertTextEquals(context.getString(R.string.camera_check_sound_silent_title))
        val chip = context.getString(R.string.camera_test_track, context.getString(R.string.track_audio_silent), "G.711 A-law, 8000 Hz")
        val shown = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        // The chip writes the codec as the stream names it, in small letters.
        assertTrue("the chip says $chip: $shown", shown.any { it.equals(chip, ignoreCase = true) })
        // While the same streams are checked again, saving unchecked is not offered either.
        val gate = CompletableDeferred<Unit>()
        check = {
            gate.await()
            LiveCheck(PICTURE_AND_SOUND, soundArrived = false, preview = null)
        }
        compose.tapWhenAtRest("camera_check_again")
        compose.waitUntil(5_000) { has("camera_check_cancel") }
        assertFalse("not offered during the check", has("camera_save_unchecked"))
        gate.complete(Unit)
        compose.waitUntil(5_000) { has("camera_check_no_sound") }
        compose.runOnIdle { assertEquals(2, checked.size) }
    }

    /**
     * O8: opened from the setup, the camera screen ends a test alarm that still sounds, with the bar
     * of the settings and the setup; beside the button of a real alarm, never in its place.
     */
    @Test
    fun aTestAlarmIsEndedFromTheCameraScreen() {
        testAlarm = true
        screen()
        compose.onNodeWithTag("camera_test_alarm_bar").assertExists()
        sounding = true
        compose.onNodeWithTag("camera_acknowledge").assertExists()
        compose.onNodeWithTag("camera_test_alarm_bar").assertExists()
        // The real alarm's button stands first, above the bar.
        val button = compose.onNodeWithTag("camera_acknowledge").fetchSemanticsNode().boundsInRoot
        val bar = compose.onNodeWithTag("camera_test_alarm_bar").fetchSemanticsNode().boundsInRoot
        assertTrue("the alarm above the test", button.bottom <= bar.top)
        compose.onNodeWithTag("camera_test_alarm_bar_acknowledge").performClick()
        compose.runOnIdle {
            assertFalse(testAlarm)
            assertTrue("the real alarm still sounds", sounding)
        }
        assertFalse(has("camera_test_alarm_bar"))
    }

    /**
     * Review of #124, G: saving unchecked is no way out of a check that is still under way; it is
     * offered once the check has gone on for a while without an answer.
     */
    @Test
    fun savingUncheckedWaitsForASlowCheck() {
        check = { awaitCancellation() }
        enterByHand()
        compose.waitUntil(5_000) { has("camera_check_cancel") }
        assertFalse("not at once", has("camera_save_unchecked"))
        compose.waitUntil(SLOW_CHECK_MS + 5_000) { has("camera_save_unchecked") }
    }

    /** Review of #124, F: the row counts the streams of this camera only, after the host filter. */
    @Test
    fun theRowCountsOnlyTheStreamsOfThisCamera() {
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        streams = StreamsResult.Found(
            listOf(
                FoundStream("large", 1920, 1080, "rtsp://192.0.2.10:554/stream1"),
                FoundStream("elsewhere", 1920, 1080, "rtsp://192.0.2.77:554/stream1"),
            ),
        )
        screen()
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement(PASSWORD)
        compose.tapWhenAtRest("camera_signin_next")
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.onNodeWithTag("camera_check_row_streams")
            .assertTextEquals(context.resources.getQuantityString(R.plurals.camera_row_streams, 1, 1))
        compose.runOnIdle { assertEquals(listOf("rtsp://tester:secret@192.0.2.10:554/stream1"), checked) }
    }

    /**
     * Review of #124, A: the main action moves between the bottom of the window and the end of the
     * page when the window gets lower (a keyboard opening); a field keeps its focus meanwhile, and
     * what is typed arrives.
     */
    @Test
    fun aFieldKeepsItsFocusWhenTheMainActionMoves() {
        search.value = SearchState(finished = true)
        height = TALL_WINDOW
        screen()
        compose.enterCameraByHand(whole = false)
        compose.waitUntil(5_000) { has("camera_pinned") }
        // A window just above the height that pins the action, measured: the keyboard of the
        // emulator then takes it below.
        val density = compose.density.density
        val page = compose.onNodeWithTag("camera_sign_in").fetchSemanticsNode().boundsInRoot.height / density
        val threshold = PIN_MIN_HEIGHT_DP + PIN_PER_FONT_DP * compose.density.fontScale
        compose.runOnIdle { height = TALL_WINDOW - (page - threshold).dp + 4.dp }
        compose.waitUntil(5_000) { has("camera_pinned") }

        compose.onNodeWithTag("camera_user").performScrollTo().performClick()
        compose.onNodeWithTag("camera_user").assertIsFocused()
        // Through the input connection the field opened for the keyboard. The focus is checked
        // before each input, as typing would ask for it again.
        compose.onNodeWithTag("camera_user").performTextInput("te")
        compose.onNodeWithTag("camera_user").assertIsFocused().assert(hasEditableText("te"))

        // Lower: the action goes to the end of the page; the field keeps the focus.
        compose.runOnIdle { height = LOW_WINDOW }
        compose.waitUntil(5_000) { !has("camera_pinned") }
        compose.onNodeWithTag("camera_user").assertIsFocused()
        compose.onNodeWithTag("camera_user").performTextInput("st")

        // Higher again: pinned, and still the same field. The whole window, as the open keyboard
        // takes its room from the page too.
        compose.runOnIdle { height = null }
        compose.waitUntil(5_000) { has("camera_pinned") }
        compose.onNodeWithTag("camera_user").assertIsFocused()
        compose.onNodeWithTag("camera_user").performTextInput("er")
        compose.onNodeWithTag("camera_user").assertIsFocused().assert(hasEditableText("tester"))
    }

    /**
     * Review of #124, 5: when the check passes, "Save" takes the place of "Cancel". A tap meant for
     * "Cancel" that lands on "Save" right then saves nothing; a double tap's time later it saves.
     */
    @Test
    fun aTapMeantForCancelDoesNotSave() {
        val gate = CompletableDeferred<Unit>()
        check = {
            gate.await()
            LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null)
        }
        enterByHand()
        compose.waitUntil(5_000) { has("camera_check_cancel") }
        compose.mainClock.autoAdvance = false
        try {
            gate.complete(Unit)
            compose.mainClock.advanceTimeUntil(5_000) { has("camera_save") }
            compose.onNodeWithTag("camera_save").performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { assertNull("the tap was meant for Cancel", saved) }
            compose.mainClock.advanceTimeBy(SWAP_GUARD_MS + 100)
            compose.onNodeWithTag("camera_save").performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { assertEquals("rtsp://192.0.2.10:554/stream1", saved?.settings?.mainUrl) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    /** f2: a stream without an audio track says that, not that its sound got lost. */
    @Test
    fun aStreamWithoutAnAudioTrackSaysSo() {
        check = { LiveCheck(ConnectionTestResult.Reachable(listOf(VIDEO)), soundArrived = false, preview = null) }
        enterByHand()
        compose.waitUntil(5_000) { has("camera_check_no_sound") }
        compose.onNodeWithTag("camera_check_no_sound").assertTextEquals(context.getString(R.string.camera_check_no_audio_track_title))
        assertFalse(has("camera_save_unchecked"))
    }

    /** f1: after a refused sign-in, the same sign-in is not offered for saving unchecked while it is tried again. */
    @Test
    fun aRefusedSignInIsNotSavedUncheckedDuringTheNextTry() {
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.AUTHENTICATION_FAILED, "401"), false, null) }
        enterByHand()
        compose.waitUntil(5_000) { has("camera_sign_in_refused") }
        val gate = CompletableDeferred<Unit>()
        check = {
            gate.await()
            LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null)
        }
        compose.tapWhenAtRest("camera_signin_next")
        compose.waitUntil(5_000) { has("camera_check_cancel") }
        assertFalse("not offered for a refused sign-in", has("camera_save_unchecked"))
        gate.complete(Unit)
        compose.waitUntil(5_000) { has("camera_check_failed") }
        assertFalse(has("camera_save_unchecked"))
    }

    /**
     * Review of #124, finding 1: "Enter by hand" after a camera was picked and its streams found
     * forgets that camera. The camera typed is checked alone, its sign-in goes to no other host,
     * and neither the background stream nor the id of the camera picked before is saved with it.
     */
    @Test
    fun byHandAfterAPickedCameraChecksOnlyTheTypedCamera() {
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        streams = StreamsResult.Found(
            listOf(
                FoundStream("small", 640, 360, "rtsp://192.0.2.10:554/stream2"),
                FoundStream("large", 1920, 1080, "rtsp://192.0.2.10:554/stream1"),
            ),
        )
        screen()
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement(PASSWORD)
        compose.tapWhenAtRest("camera_signin_next")
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.onNodeWithTag("camera_check_streams").assertExists()

        // Back to the search, and on by hand with another camera.
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_by_hand").inReach().performClick()
        compose.onNodeWithTag("camera_paste_url").performScrollTo().performClick()
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.20:554/live")
        compose.runOnIdle { checked.clear() }
        compose.tapWhenAtRest("camera_signin_next")
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.runOnIdle {
            assertEquals(listOf("rtsp://tester:secret@192.0.2.20:554/live"), checked)
            assertTrue("no other host is asked: $asked", asked.all { it == "192.0.2.10" })
        }
        assertFalse("no streams of the camera picked before", has("camera_check_streams"))
        compose.tapWhenAtRest("camera_save")
        compose.runOnIdle {
            val camera = checkNotNull(saved)
            assertEquals("rtsp://192.0.2.20:554/live", camera.settings.mainUrl)
            assertEquals("", camera.settings.backgroundUrl)
            assertNull(camera.settings.deviceId)
        }
    }

    /** Review of #124, finding 2: the app goes to the background during a check: it stops, and nothing plays on. */
    @Test
    fun aCheckStopsWhenTheAppGoesToTheBackground() {
        var cancelled = false
        check = {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        enterByHand()
        compose.waitUntil(5_000) { checked.isNotEmpty() }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.waitUntil(5_000) { cancelled }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithTag("camera_check_interrupted").assertExists()
        // Checked again by hand, it runs.
        check = { LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) }
        compose.tapWhenAtRest("camera_check_again")
        compose.waitUntil(5_000) { has("camera_check_passed") }
    }

    /** Review of #124, finding 2: monitoring starts during a check: it stops. */
    @Test
    fun aCheckStopsWhenMonitoringStarts() {
        var cancelled = false
        check = {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        enterByHand()
        compose.waitUntil(5_000) { checked.isNotEmpty() }
        compose.runOnIdle { monitoring = true }
        compose.waitUntil(5_000) { cancelled }
        compose.onNodeWithTag("camera_check_interrupted").assertExists()
    }

    /** Review of #124, finding 2: a check that ends while the app is in the background keeps no player. */
    @Test
    fun aCheckEndingInTheBackgroundKeepsNoPlayer() {
        val before = LivePreview.open.get()
        check = {
            val preview = LivePreview(ExoPlayer.Builder(context).build(), LevelMeter())
            owner.registry.currentState = Lifecycle.State.CREATED
            LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = preview)
        }
        enterByHand()
        compose.waitUntil(5_000) { checked.isNotEmpty() }
        compose.runOnIdle {
            owner.registry.currentState = Lifecycle.State.RESUMED
            assertEquals("the player is released", before, LivePreview.open.get())
        }
    }

    /** f3: sound without a picture can be saved, and the page says so clearly. */
    @Test
    fun soundWithoutAPictureCanBeSaved() {
        check = { LiveCheck(ConnectionTestResult.Reachable(listOf(AUDIO)), soundArrived = true, preview = null) }
        enterByHand()
        compose.waitUntil(5_000) { has("camera_check_no_picture") }
        compose.onNodeWithTag("camera_save").assertTextEquals(context.getString(R.string.action_save_anyway))
        compose.tapWhenAtRest("camera_save")
        compose.runOnIdle {
            assertEquals("Test camera", saved?.settings?.name)
            assertFalse(checkNotNull(passed).picture)
        }
    }

    /** The camera is off: who cannot wait saves without the check, with the notice. */
    @Test
    fun aCameraNotReachedCanBeSavedWithoutTheCheck() {
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null) }
        enterByHand()
        compose.waitUntil(5_000) { has("camera_check_failed") }
        // The row says that the camera did not answer; title and text do not say it again.
        compose.onNodeWithTag("camera_check_failed").assertTextEquals(context.getString(R.string.camera_check_not_reached_title))
        compose.onNodeWithTag("camera_test_failure").assertTextEquals(context.getString(R.string.camera_check_not_reached_text))
        compose.onNodeWithTag("camera_save_unchecked").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("rtsp://192.0.2.10:554/stream1", saved?.settings?.mainUrl)
            assertNull("nothing passed", passed)
        }
    }

    /** Back goes one page back with everything kept; from the first page it leaves (see ScreensUiTest). */
    @Test
    fun backGoesOnePageBackWithTheInputKept() {
        enterByHand()
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_sign_in").assertExists()
        compose.onNodeWithTag("camera_name").assert(hasEditableText("Test camera"))
        compose.onNodeWithTag("camera_main_url").assert(hasEditableText("rtsp://192.0.2.10:554/stream1"))
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_find").assertExists()
        compose.onNodeWithTag("camera_by_hand").inReach().performClick()
        compose.onNodeWithTag("camera_user").assert(hasEditableText("tester"))
        assertEquals(6, text("camera_password").length)
    }

    /** F4: the password is in no text, description or tag of the screen, only as dots. */
    @Test
    fun thePasswordIsNotInTheSemanticsTree() {
        enterByHand()
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_sign_in").assertExists()
        for (unmerged in listOf(false, true)) {
            val nodes = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = unmerged).fetchSemanticsNodes()
            for (node in nodes) {
                // InputText is the text a field holds before it is drawn; Compose keeps it in the
                // field itself, for the field and for a password manager. Only the password field,
                // marked as one, may hold the password there.
                val input = node.config.getOrNull(SemanticsProperties.InputText)?.text.orEmpty()
                if (PASSWORD in input) {
                    assertEquals("camera_password", node.config.getOrNull(SemanticsProperties.TestTag))
                    assertTrue("marked as a password", SemanticsProperties.Password in node.config)
                }
                val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                    listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text) +
                    listOfNotNull(node.config.getOrNull(SemanticsProperties.StateDescription)) +
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                    listOfNotNull(node.config.getOrNull(SemanticsProperties.TestTag))
                assertTrue("no password in $texts", texts.none { PASSWORD in it })
            }
        }
        // What TalkBack and every other accessibility service get: the password is nowhere in it.
        val told = mutableListOf<String>()
        compose.waitUntil(5_000) {
            told.clear()
            val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
            root?.let { collect(it, told) }
            // The page is there for them once the name typed on it is.
            told.any { "Test camera" in it }
        }
        assertTrue("no password in what accessibility services get: $told", told.none { PASSWORD in it })
        compose.onNode(isRoot()).assertExists()
    }

    /** Every text an accessibility service can read of [node] and its children. */
    private fun collect(node: AccessibilityNodeInfo, into: MutableList<String>) {
        listOfNotNull(node.text, node.contentDescription, node.stateDescription, node.hintText, node.tooltipText, node.paneTitle, node.error, node.viewIdResourceName)
            .forEach { into += it.toString() }
        node.extras.keySet().forEach { key -> into += node.extras.get(key).toString() }
        for (index in 0 until node.childCount) node.getChild(index)?.let { collect(it, into) }
    }

    /** An alarm on every page: the button is there at once, and what was typed stays. */
    @Test
    fun anAlarmOnEveryPageShowsTheButtonAtOnce() {
        screen()
        for (page in listOf("camera_find", "camera_sign_in", "camera_check")) {
            when (page) {
                "camera_sign_in" -> {
                    compose.onNodeWithTag("camera_by_hand").inReach().performClick()
                    compose.onNodeWithTag("camera_paste_url").performScrollTo().performClick()
                    compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Test camera")
                    compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream1")
                    compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement(PASSWORD)
                }

                "camera_check" -> {
                    compose.tapWhenAtRest("camera_signin_next")
                    compose.waitUntil(5_000) { has("camera_check_passed") }
                }
            }
            compose.onNodeWithTag(page).assertExists()
            compose.runOnIdle { sounding = true }
            compose.onNodeWithTag("camera_acknowledge").assertIsDisplayed()
            compose.onNodeWithTag(page).assertExists()
            compose.onNodeWithTag("camera_acknowledge").performClick()
            compose.runOnIdle { assertFalse(sounding) }
        }
        compose.onNodeWithTag("camera_back").performClick()
        compose.onNodeWithTag("camera_password").assert(SemanticsMatcher("six characters") { text(it).length == PASSWORD.length })
    }

    /** Frame-exact (NavigationUiTest): an alarm while a page slides in shows the button in the next frame. */
    @Test
    fun anAlarmDuringTheChangeOfAPageShowsTheButtonAtOnce() {
        // The pages slide only with animations on in Android; the emulator of the pipeline has them off.
        val scale = shell("settings get global animator_duration_scale").trim()
        shell("settings put global animator_duration_scale 1")
        try {
            alarmDuringTheChangeOfAPage()
        } finally {
            shell("settings put global animator_duration_scale ${scale.takeIf { it.toFloatOrNull() != null } ?: "1"}")
        }
    }

    private fun alarmDuringTheChangeOfAPage() {
        search.value = SearchState(finished = true)
        screen()
        compose.onNodeWithTag("camera_by_hand").inReach()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("camera_by_hand").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        // Midway: both pages are there.
        assertTrue("the change has begun", has("camera_sign_in") && has("camera_find"))
        InstrumentationRegistry.getInstrumentation().runOnMainSync { sounding = true }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("camera_acknowledge").assertIsDisplayed()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("camera_acknowledge").assertIsDisplayed()
        assertFalse("the page that went is gone", has("camera_find"))
    }

    /** g: on the page of a stored camera, a changed sign-in is checked before saving; without sound it stays. */
    @Test
    fun aStoredCameraIsCheckedBeforeSavingWhenTheSignInChanged() {
        check = { LiveCheck(PICTURE_AND_SOUND, soundArrived = false, preview = null) }
        screen(STORED)
        compose.onNodeWithTag("camera_last_check").assertExists()
        // A change of the name alone is saved at once, without a check.
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret2")
        compose.tapAfterTyping("camera_save") { has("camera_save_no_sound") }
        compose.runOnIdle { assertNull("not saved without sound", saved) }

        // Not reached: saving without the check is offered, with the notice.
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null) }
        compose.tapAfterTyping("camera_save") { has("camera_save_check_failed") }
        compose.onNodeWithTag("camera_save_unchecked").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(Credentials("tester", "secret2"), saved?.credentials) }

        // It passes: saved, and the check is kept.
        saved = null
        check = { LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) }
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret3")
        compose.tapAfterTyping("camera_save") { saved != null }
        compose.runOnIdle { assertEquals("rtsp://192.0.2.10:554/stream1", passed?.mainUrl) }
    }

    /**
     * Review of #124, finding 3: during the check before saving the fields are locked and the check
     * can be stopped; asked whether to leave, it stops, and nothing is saved behind the question.
     */
    @Test
    fun theCheckBeforeSavingLocksTheFieldsAndStops() {
        var cancelled = false
        check = {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        screen(STORED)
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret2")
        compose.tapAfterTyping("camera_save") { has("camera_save_checking") }
        compose.onNodeWithTag("camera_name").assertIsNotEnabled()
        compose.onNodeWithTag("camera_password").assertIsNotEnabled()
        compose.onNodeWithTag("camera_save_check_cancel").performScrollTo().performClick()
        compose.waitUntil(5_000) { cancelled }
        compose.onNodeWithTag("camera_name").assertIsEnabled()

        // Back during the check: the question comes, the check stops, nothing is saved.
        cancelled = false
        compose.tapAfterTyping("camera_save") { has("camera_save_checking") }
        compose.onNodeWithTag("camera_back").performClick()
        compose.waitUntil(5_000) { has("camera_discard") }
        compose.waitUntil(5_000) { cancelled }
        compose.runOnIdle { assertNull("nothing saved behind the question", saved) }
    }

    /**
     * Review of #124, finding 4: the stored camera follows the rules of the assistant. A refused
     * sign-in is not saved unchecked; a failing background stream is named as such.
     */
    @Test
    fun aStoredCameraIsNotSavedUncheckedAfterARefusal() {
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.AUTHENTICATION_FAILED, "401"), false, null) }
        screen(STORED)
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("wrong")
        compose.tapAfterTyping("camera_save") { has("camera_save_check_failed") }
        assertFalse("no saving unchecked after a refusal", has("camera_save_unchecked"))
        // It says what to do instead, and does not offer what is not there.
        compose.onNodeWithTag("camera_save_check_failed").assertTextEquals(
            context.getString(R.string.camera_save_check_failed) + " " + context.getString(R.string.camera_save_check_failed_sign_in),
        )
        compose.runOnIdle { assertNull(saved) }
    }

    /** Review of #124, B: where saving unchecked is offered, the sentence says so. */
    @Test
    fun aStoredCameraNotReachedOffersSavingUnchecked() {
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null) }
        screen(STORED)
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret2")
        compose.tapAfterTyping("camera_save") { has("camera_save_check_failed") }
        compose.onNodeWithTag("camera_save_check_failed").assertTextEquals(
            context.getString(R.string.camera_save_check_failed) + " " + context.getString(R.string.camera_save_check_failed_unchecked),
        )
        compose.onNodeWithTag("camera_save_unchecked").performScrollTo().assertIsEnabled()
    }

    /** Review of #124, D: the check before saving stops when the app goes to the background or monitoring starts. */
    @Test
    fun theCheckBeforeSavingStopsInTheBackgroundAndForMonitoring() {
        var cancelled = 0
        check = {
            try {
                awaitCancellation()
            } finally {
                cancelled++
            }
        }
        screen(STORED)
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret2")
        compose.tapAfterTyping("camera_save") { has("camera_save_checking") }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.waitUntil(5_000) { cancelled == 1 }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithTag("camera_save_interrupted").assertExists()
        assertFalse(has("camera_save_checking"))

        compose.tapAfterTyping("camera_save") { has("camera_save_checking") }
        assertFalse("a new check, a new start", has("camera_save_interrupted"))
        compose.runOnIdle { monitoring = true }
        compose.waitUntil(5_000) { cancelled == 2 }
        compose.onNodeWithTag("camera_save_interrupted").assertExists()
        compose.runOnIdle { assertNull("nothing saved", saved) }
    }

    /** Review of #124, G: the time of the last check is written in the language of the app. */
    @Test
    fun theLastCheckIsDatedInTheLanguageOfTheApp() {
        german = true
        lastCheck = LastCheck(LAST_CHECK_AT, STORED.settings.mainUrl, picture = true)
        screen(STORED)
        val shown = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        assertTrue("a German month: $shown", shown.any { "Dez." in it && "192.0.2.10" in it })
        assertTrue("Dez." in checkTime(LAST_CHECK_AT, Locale.GERMANY, hours24 = true))
        assertTrue("Dec" in checkTime(LAST_CHECK_AT, Locale.US, hours24 = false))
    }

    @Test
    fun aStoredCameraNamesAFailingBackgroundStream() {
        val background = STORED.copy(settings = STORED.settings.copy(backgroundUrl = "rtsp://192.0.2.10:554/stream2"))
        // F1: the background stream gets the live check of the main stream; here it does not answer.
        check = { url -> if (url.endsWith("/stream2")) LiveCheck(NO_ANSWER, false, null) else LiveCheck(PICTURE_AND_SOUND, true, null) }
        screen(background)
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret2")
        compose.tapAfterTyping("camera_save") { has("camera_save_background_failed") }
        // The main stream passed and only the background stream did not: the page says exactly that,
        // not that the check failed.
        assertFalse(has("camera_save_check_failed"))
        compose.onNodeWithTag("camera_save_main_passed").assertTextEquals(
            context.getString(R.string.camera_check_stream_main, "/stream1", context.getString(R.string.camera_check_proof_picture_sound)),
        )
        compose.onNodeWithTag("camera_save_background_failed").assertTextEquals(
            context.getString(R.string.camera_check_stream_background, "/stream2", context.getString(R.string.camera_check_proof_failed)),
        )
        // Issue #132: as the main stream played, the camera is not said to be off.
        compose.onNodeWithTag("camera_test_failure").assertTextEquals(context.getString(R.string.camera_check_stream_no_answer_text))
        // Exactly one filled action: saving without the background stream; "Save" would only check
        // the same again and is "Check again" here.
        assertFalse(has("camera_save"))
        compose.onNodeWithTag("camera_check_again").assertTextEquals(context.getString(R.string.action_check_again))
        assertTrue(has("camera_save_without_background"))
        // F18b: saved unchecked, only the background stream is unchecked.
        compose.onNodeWithTag("camera_save_unchecked_note").performScrollTo()
            .assertTextEquals(context.getString(R.string.camera_save_unchecked_background_note))
        compose.onNodeWithTag("camera_save_unchecked").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("rtsp://192.0.2.10:554/stream2", checkNotNull(saved).settings.backgroundUrl) }
    }

    /**
     * F1 in the assistant: a background stream chosen from the list does not answer. The page names
     * the main stream as passed and this one as not, with one filled action; saved unchecked, only
     * the background stream is unchecked (F18b).
     */
    @Test
    fun aChosenBackgroundStreamThatDoesNotAnswerIsNamedBesideThePassedMainStream() {
        check = { url -> if (url.endsWith("/stream8")) LiveCheck(NO_ANSWER, false, null) else LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) }
        streams = StreamsResult.Found(THREE_STREAMS_ANNOUNCED)
        signInToTheFoundCamera()
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.tapWhenAtRest("camera_check_streams")
        compose.waitUntil(5_000) { has("camera_streams_apply") }
        compose.onNodeWithTag("camera_streams_background_rtsp://192.0.2.10:554/stream8").performScrollTo().performClick()
        compose.onNodeWithTag("camera_streams_apply").performClick()
        compose.waitUntil(5_000) { has("camera_check_background_failed") }
        compose.mainClock.advanceTimeBy(SWAP_GUARD_MS + 100)
        compose.onNodeWithTag("camera_check_main_stream").assertTextEquals(
            context.getString(R.string.camera_check_stream_main, "mainStream ${size(2304, 1296)}", context.getString(R.string.camera_check_proof_picture_sound)),
        )
        compose.onNodeWithTag("camera_check_background_failed").assertTextEquals(
            context.getString(R.string.camera_check_stream_background, "jpegStream ${size(640, 360)}", context.getString(R.string.camera_check_proof_failed)),
        )
        compose.onNodeWithTag("camera_check_background_why").assertTextEquals(context.getString(R.string.camera_check_stream_no_answer_text))
        assertFalse(has("camera_save"))
        assertTrue(has("camera_save_without_background"))
        compose.onNodeWithTag("camera_save_unchecked_note").performScrollTo()
            .assertTextEquals(context.getString(R.string.camera_save_unchecked_background_note))
        compose.onNodeWithTag("camera_save_unchecked").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("rtsp://192.0.2.10:554/stream8", checkNotNull(saved).settings.backgroundUrl) }
    }

    /** Issue #132: what the camera announces as unplayable (JPEG, no sound) is tried last, here never. */
    @Test
    fun announcedStreamsThatWillNotDoAreTriedLast() {
        check = { url -> if (url.endsWith("/stream8")) LiveCheck(NO_ANSWER, false, null) else LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) }
        streams = StreamsResult.Found(THREE_STREAMS_ANNOUNCED)
        signInToTheFoundCamera()
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.runOnIdle { assertEquals(listOf(signedIn("/stream2"), signedIn("/stream1")), checked) }
        compose.onNodeWithTag("camera_check_main_stream").assertTextEquals(
            context.getString(R.string.camera_check_stream_main, "mainStream ${size(2304, 1296)}", context.getString(R.string.camera_check_proof_picture_sound)),
        )
        compose.onNodeWithTag("camera_check_background_stream").assertTextEquals(
            context.getString(R.string.camera_check_stream_background, "minorStream ${size(1280, 720)}", context.getString(R.string.camera_check_proof_sound)),
        )
        assertFalse(has("camera_check_skipped"))
        compose.tapWhenAtRest("camera_save")
        compose.runOnIdle {
            assertEquals("rtsp://192.0.2.10:554/stream1", checkNotNull(saved).settings.mainUrl)
            assertEquals("rtsp://192.0.2.10:554/stream2", checkNotNull(saved).settings.backgroundUrl)
        }
    }

    /**
     * Issue #132: announced as nothing special, the smallest stream is tried first for the
     * background; it does not answer and is skipped, named in a quiet note, and marked in the list.
     */
    @Test
    fun aStreamThatDoesNotAnswerIsSkippedAndNamed() {
        val gate = CompletableDeferred<Unit>()
        check = { url ->
            if (url.endsWith("/stream8")) {
                gate.await()
                LiveCheck(NO_ANSWER, false, null)
            } else {
                LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null)
            }
        }
        streams = StreamsResult.Found(THREE_STREAMS)
        signInToTheFoundCamera()
        // Which stream is played, while it is.
        compose.waitUntil(5_000) { has("camera_check_progress") }
        compose.onNodeWithTag("camera_check_progress")
            .assertTextEquals(context.getString(R.string.camera_check_progress, 1, 3, "jpegStream ${size(640, 360)}"))
        gate.complete(Unit)
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.runOnIdle { assertEquals(listOf(signedIn("/stream8"), signedIn("/stream2"), signedIn("/stream1")), checked) }
        val note = compose.onNodeWithTag("camera_check_skipped")
        note.assertTextEquals(
            context.getString(R.string.camera_check_stream_skipped, "jpegStream ${size(640, 360)}", context.getString(R.string.camera_check_skip_no_answer)),
        )
        // Information, not a warning: nothing on the page is in the colour of a warning for it.
        assertFalse(has("camera_check_background_failed"))
        compose.onNodeWithTag("camera_check_background_stream").assertTextContains("minorStream", substring = true)

        // The list of streams still offers it, marked.
        compose.tapWhenAtRest("camera_check_streams")
        // The mark is part of its row, whose semantics are merged: it is looked for in the unmerged tree.
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("camera_streams_mark", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val marks = compose.onAllNodesWithTag("camera_streams_mark", useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
        assertTrue(
            marks.toString(),
            context.getString(R.string.camera_streams_skipped, context.getString(R.string.camera_check_skip_no_answer)) in marks,
        )
        assertTrue(marks.toString(), context.getString(R.string.camera_streams_proven) in marks)
    }

    /** Issue #132: a background stream without sound is skipped; then the main stream is used for both. */
    @Test
    fun withoutAStreamOfItsOwnTheMainStreamRunsInTheBackground() {
        check = { url ->
            if (url.endsWith("/stream1")) {
                LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null)
            } else {
                LiveCheck(ConnectionTestResult.Reachable(listOf(VIDEO)), soundArrived = false, preview = null)
            }
        }
        streams = StreamsResult.Found(THREE_STREAMS_ANNOUNCED.take(2))
        signInToTheFoundCamera()
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.onNodeWithTag("camera_check_background_stream")
            .assertTextEquals(context.getString(R.string.camera_check_stream_background_none))
        compose.onNodeWithTag("camera_check_skipped").assertTextEquals(
            context.getString(R.string.camera_check_stream_skipped, "minorStream ${size(1280, 720)}", context.getString(R.string.camera_check_skip_no_sound)),
        )
        compose.tapWhenAtRest("camera_save")
        compose.runOnIdle {
            assertEquals("rtsp://192.0.2.10:554/stream1", checkNotNull(saved).settings.mainUrl)
            assertEquals("", checkNotNull(saved).settings.backgroundUrl)
        }
    }

    /**
     * Issue #132: the camera answered (it listed its streams), but none of them does: the page names
     * the stream and does not ask whether the camera is switched on.
     */
    @Test
    fun aStreamThatDoesNotAnswerIsNoCameraSwitchedOff() {
        check = { LiveCheck(NO_ANSWER, false, null) }
        streams = StreamsResult.Found(THREE_STREAMS_ANNOUNCED)
        signInToTheFoundCamera()
        compose.waitUntil(5_000) { has("camera_check_failed") }
        compose.onNodeWithTag("camera_check_failed").assertTextEquals(context.getString(R.string.camera_check_stream_no_answer_title))
        compose.onNodeWithTag("camera_check_failed_stream")
            .assertTextEquals(context.getString(R.string.camera_check_failed_stream, "mainStream ${size(2304, 1296)}"))
        compose.onNodeWithTag("camera_test_failure").assertTextEquals(context.getString(R.string.camera_check_stream_no_answer_text))
        compose.onNodeWithTag("camera_check_row_reachable").assertTextEquals(context.getString(R.string.camera_row_reachable))
        // Two streams for the background, then the main stream; none played twice.
        compose.runOnIdle { assertEquals(listOf(signedIn("/stream2"), signedIn("/stream8"), signedIn("/stream1")), checked) }
    }

    /**
     * N4a, issue #131: with the way through a VPN app allowed, but neither Wi-Fi nor a usable VPN,
     * the check stops at its first stream, names no row of the camera as failed and says what to do
     * with the phone.
     */
    @Test
    fun withoutWifiOrAVpnTheCheckStopsAndSaysWhatToDo() {
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_WIFI_OR_VPN), false, null) }
        streams = StreamsResult.Found(THREE_STREAMS_ANNOUNCED)
        signInToTheFoundCamera()
        compose.waitUntil(5_000) { has("camera_check_failed") }
        compose.onNodeWithTag("camera_check_failed").assertTextEquals(context.getString(R.string.camera_check_not_reached_title))
        compose.onNodeWithTag("camera_test_failure").assertTextEquals(context.getString(R.string.camera_test_no_wifi_or_vpn))
        assertFalse("no row of the camera", has("camera_check_row_reachable"))
        compose.runOnIdle { assertEquals("one stream tried, then stopped: $checked", 1, checked.size) }
    }

    /** N4a, issue #131: as without Wi-Fi, a camera typed by hand can then be saved unchecked. */
    @Test
    fun withoutWifiOrAVpnTheCameraCanBeSavedUnchecked() {
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_WIFI_OR_VPN), false, null) }
        enterByHand()
        compose.waitUntil(5_000) { has("camera_check_failed") }
        compose.onNodeWithTag("camera_test_failure").assertTextEquals(context.getString(R.string.camera_test_no_wifi_or_vpn))
        compose.onNodeWithTag("camera_save_unchecked").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("rtsp://192.0.2.10:554/stream1", saved?.settings?.mainUrl)
            assertNull("nothing passed", passed)
        }
    }

    /**
     * F1: a background stream chosen from the list is played like the main stream; without decoded
     * sound the camera is not saved as checked with it. The honest way on is saving without a
     * background stream of its own, with the check of the main stream; saving unchecked with it is
     * not offered (f2).
     */
    @Test
    fun aChosenBackgroundStreamWithoutSoundIsNotSavedAsChecked() {
        check = { url ->
            if (url.endsWith("/stream8")) {
                LiveCheck(ConnectionTestResult.Reachable(listOf(VIDEO, AUDIO)), soundArrived = false, preview = null)
            } else {
                LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null)
            }
        }
        streams = StreamsResult.Found(THREE_STREAMS_ANNOUNCED)
        signInToTheFoundCamera()
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.tapWhenAtRest("camera_check_streams")
        compose.waitUntil(5_000) { has("camera_streams_apply") }
        compose.onNodeWithTag("camera_streams_background_rtsp://192.0.2.10:554/stream8").performScrollTo().performClick()
        compose.onNodeWithTag("camera_streams_apply").performClick()
        compose.waitUntil(5_000) { has("camera_save_without_background") }
        compose.mainClock.advanceTimeBy(SWAP_GUARD_MS + 100)
        assertFalse("not saved as checked with it", has("camera_save"))
        assertFalse("not unchecked either", has("camera_save_unchecked"))
        compose.onNodeWithTag("camera_check_background_why").assertTextEquals(context.getString(R.string.camera_check_background_no_sound))
        compose.onNodeWithTag("camera_save_without_background").inReach().performClick()
        compose.runOnIdle {
            assertEquals("rtsp://192.0.2.10:554/stream1", checkNotNull(saved).settings.mainUrl)
            assertEquals("", checkNotNull(saved).settings.backgroundUrl)
            assertEquals("rtsp://192.0.2.10:554/stream1", passed?.mainUrl)
        }
    }

    /** F1, the same on the page of a stored camera: the background stream needs decoded sound too. */
    @Test
    fun aStoredCameraWithASilentBackgroundStreamIsSavedWithoutIt() {
        check = { url ->
            if (url.endsWith("/stream2")) {
                LiveCheck(ConnectionTestResult.Reachable(listOf(VIDEO, AUDIO)), soundArrived = false, preview = null)
            } else {
                LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null)
            }
        }
        screen(STORED.copy(settings = STORED.settings.copy(backgroundUrl = "rtsp://192.0.2.10:554/stream2")))
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret2")
        compose.tapAfterTyping("camera_save") { has("camera_save_without_background") }
        compose.onNodeWithTag("camera_save_background_failed").assertTextEquals(
            context.getString(R.string.camera_check_stream_background, "/stream2", context.getString(R.string.camera_check_proof_failed)),
        )
        compose.onNodeWithTag("camera_save_no_sound").assertTextEquals(context.getString(R.string.camera_check_background_no_sound))
        assertFalse("one filled action", has("camera_save"))
        compose.runOnIdle { assertNull("not saved as checked with it", saved) }
        assertFalse("not unchecked either", has("camera_save_unchecked"))
        compose.onNodeWithTag("camera_save_without_background").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("", checkNotNull(saved).settings.backgroundUrl)
            assertEquals("rtsp://192.0.2.10:554/stream1", passed?.mainUrl)
        }
    }

    /**
     * Issue #132: after a proof in which no stream passed, "Check again" asks the camera and proves
     * its streams anew, not only the stream the failed proof wrote into the form.
     */
    @Test
    fun checkingAgainAfterAFailedProofProvesAllStreamsAgain() {
        check = { LiveCheck(NO_ANSWER, false, null) }
        streams = StreamsResult.Found(THREE_STREAMS_ANNOUNCED.take(2))
        signInToTheFoundCamera()
        compose.waitUntil(5_000) { has("camera_check_failed") }
        val before = compose.runOnIdle { checked.size }
        check = { LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) }
        compose.mainClock.advanceTimeBy(SWAP_GUARD_MS + 100)
        compose.tapWhenAtRest("camera_check_again")
        compose.waitUntil(5_000) { has("camera_check_passed") }
        compose.runOnIdle {
            assertEquals("the camera is asked again", 2, asked.size)
            assertEquals(listOf(signedIn("/stream2"), signedIn("/stream1")), checked.drop(before))
        }
        compose.onNodeWithTag("camera_check_background_stream").assertTextContains("minorStream", substring = true)
    }

    @Test
    fun aStoredCameraWithAChangedNameIsSavedWithoutACheck() {
        screen(STORED)
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Nursery")
        compose.tapAfterTyping("camera_save") { saved != null }
        compose.runOnIdle {
            assertEquals("Nursery", saved?.settings?.name)
            assertTrue("nothing checked", checked.isEmpty())
        }
    }

    /** The one camera found, signed in to, on to the check. */
    private fun signInToTheFoundCamera() {
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        screen()
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement(PASSWORD)
        compose.tapWhenAtRest("camera_signin_next")
    }

    private fun signedIn(path: String) = "rtsp://tester:$PASSWORD@192.0.2.10:554$path"

    private fun size(width: Int, height: Int) = context.getString(R.string.camera_streams_size, width, height)

    /** By hand to the check of the test values: name, address with path, user and password. */
    private fun enterByHand() {
        search.value = SearchState(finished = true)
        screen()
        compose.enterCameraByHand()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Test camera")
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream1")
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement(PASSWORD)
        compose.tapWhenAtRest("camera_signin_next")
    }

    private fun shell(command: String): String =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    private fun has(tag: String): Boolean = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun text(tag: String): String = text(compose.onNodeWithTag(tag).fetchSemanticsNode())

    private fun text(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun hasEditableText(text: String) = SemanticsMatcher("has the editable text \"$text\"") { node ->
        node.config.getOrNull(SemanticsProperties.EditableText)?.text == text
    }

    private companion object {
        val TALL_WINDOW = 520.dp
        val LOW_WINDOW = 240.dp

        // As in PageColumn: the height a page needs for its main action to be pinned.
        const val PIN_MIN_HEIGHT_DP = 160
        const val PIN_PER_FONT_DP = 60

        /** 12 December 2026, 21:40 UTC. */
        const val LAST_CHECK_AT = 1_797_111_600_000L

        const val PASSWORD = "secret"
        val VIDEO = StreamTrack(TrackKind.VIDEO, "H.264", "1920x1080")
        val AUDIO = StreamTrack(TrackKind.AUDIO, "G.711 A-law", "8000 Hz")
        val PICTURE_AND_SOUND = ConnectionTestResult.Reachable(listOf(VIDEO, AUDIO))
        val NO_ANSWER = ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER, "no answer within 4999 ms")

        // Issue #132: three streams as a camera named them, at a documentation address.
        val THREE_STREAMS = listOf(
            FoundStream("mainStream", 2304, 1296, "rtsp://192.0.2.10:554/stream1"),
            FoundStream("minorStream", 1280, 720, "rtsp://192.0.2.10:554/stream2"),
            FoundStream("jpegStream", 640, 360, "rtsp://192.0.2.10:554/stream8"),
        )
        val THREE_STREAMS_ANNOUNCED = listOf(
            THREE_STREAMS[0].copy(videoEncoding = "H264", announcesAudio = true),
            THREE_STREAMS[1].copy(videoEncoding = "H264", announcesAudio = true),
            THREE_STREAMS[2].copy(videoEncoding = "JPEG", announcesAudio = false),
        )
        val TAPO = FoundCamera(host = "192.0.2.10", model = "Tapo C110", deviceId = "urn:uuid:tapo", rtspPorts = listOf(554), onvif = true)
        val REOLINK = FoundCamera(host = "192.0.2.11", name = "Reolink", rtspPorts = listOf(554))
        val OTHER_DEVICE = FoundCamera(host = "192.0.2.99")
        val STORED = Camera(
            "stored",
            CameraSettings(name = "Test camera", mainUrl = "rtsp://192.0.2.10:554/stream1"),
            Credentials("tester", "secret"),
        )
    }
}

/** The states while [predicate] holds, and the first one after: the search ends with "finished". */
private fun <T> Flow<T>.takeWhileIncluding(predicate: (T) -> Boolean): Flow<T> =
    transformWhile { value ->
        emit(value)
        predicate(value)
    }
