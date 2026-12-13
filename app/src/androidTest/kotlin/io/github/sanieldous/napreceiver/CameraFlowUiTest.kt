package io.github.sanieldous.napreceiver

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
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
import io.github.sanieldous.napreceiver.playback.LiveCheck
import io.github.sanieldous.napreceiver.ui.CameraScreen
import io.github.sanieldous.napreceiver.ui.FilledButton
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
    private var check: (String) -> LiveCheck = { LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) }
    private var streams: StreamsResult = StreamsResult.NoAnswer
    private var saved: Camera? = null
    private var passed: LastCheck? = null
    private var allowed = 0
    private var sounding by mutableStateOf(false)

    private fun screen(camera: Camera? = null) {
        compose.setContent {
            CameraScreen(
                camera = camera,
                newId = { "new" },
                credentialsLost = false,
                monitoring = false,
                busy = false,
                saveFailed = false,
                onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onTestAudioOnly = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                onAllowLocalNetwork = { allowed++ },
                // Ends with the first state that says so, like the real search.
                onSearch = { search.takeWhileIncluding { !it.finished } },
                onFindStreams = { _, _, _, _, _ -> streams },
                onSave = { saved = it },
                onDelete = { },
                onBack = { },
                alarmSounding = sounding,
                onAcknowledge = { sounding = false },
                onCheck = { url ->
                    checked += url
                    check(url)
                },
                onCheckPassed = { passed = it },
            )
        }
    }

    /** Owner, 13.12.2026: "Enter by hand" during the search, with results, and without. */
    @Test
    fun enteringByHandIsAlwaysOffered() {
        screen()
        compose.onNodeWithTag("camera_find_radar").assertExists()
        compose.onNodeWithTag("camera_by_hand").performScrollTo().assertIsDisplayed()
        // a: what is found shows while the search goes on.
        search.value = SearchState(cameras = listOf(TAPO))
        compose.onNodeWithTag("camera_search_result_192.0.2.10").assertExists()
        compose.onNodeWithTag("camera_by_hand").performScrollTo().assertIsDisplayed()
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        compose.onNodeWithTag("camera_find_title").assertTextEquals(context.resources.getQuantityString(R.plurals.camera_find_found, 1, 1))
        compose.onNodeWithTag("camera_by_hand").performScrollTo().assertIsDisplayed()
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
        compose.onNodeWithTag("camera_find_next").assertIsEnabled().performScrollTo().performClick()
        compose.onNodeWithTag("camera_name").assert(hasEditableText("Reolink"))
        compose.onNodeWithTag("camera_signin_found").assertExists()
    }

    /** d: nothing found says what to check; N5a: a missing permission is offered. */
    @Test
    fun withNothingFoundThePageSaysWhatToCheck() {
        search.value = SearchState(finished = true)
        screen()
        compose.onNodeWithTag("camera_find_none").assertIsDisplayed()
        compose.onNodeWithTag("camera_find_again").assert(SemanticsMatcher.expectValue(FilledButton, true))
        compose.onNodeWithTag("camera_by_hand").performScrollTo().assertIsDisplayed()

        search.value = SearchState(finished = true, problem = SearchProblem.PERMISSION_MISSING)
        compose.onNodeWithTag("camera_find_again").performScrollTo().performClick()
        compose.onNodeWithTag("camera_find_allow").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, allowed) }
        compose.onNodeWithTag("camera_by_hand").performScrollTo().assertIsDisplayed()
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
        compose.onNodeWithTag("camera_find_next").performScrollTo().performClick()
        compose.onNodeWithTag("camera_name").assert(hasEditableText("Tapo C110"))
        compose.onNodeWithTag("camera_account_hint").assertExists()
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        compose.onNodeWithTag("camera_signin_next").performScrollTo().performClick()

        compose.waitUntil(5_000) { has("camera_check_passed") }
        for (row in listOf("reachable", "signed_in", "streams", "picture", "sound")) compose.onNodeWithTag("camera_check_row_$row").assertExists()
        compose.onNodeWithTag("camera_check_row_streams").assertTextContains(
            context.resources.getQuantityString(R.plurals.camera_row_streams, 2, 2),
        )
        // The background stream first, then the main stream, which keeps playing for the page.
        compose.runOnIdle {
            assertEquals(listOf("rtsp://tester:secret@192.0.2.10:554/stream2", "rtsp://tester:secret@192.0.2.10:554/stream1"), checked)
        }
        compose.onNodeWithTag("camera_save").performScrollTo().performClick()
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
        compose.onNodeWithTag("camera_signin_next").performScrollTo().performClick()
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
        compose.onNodeWithTag("camera_check_again").performScrollTo().performClick()
        compose.waitUntil(5_000) { has("camera_check_no_sound") }
        compose.runOnIdle { assertEquals(2, checked.size) }
    }

    /** f3: sound without a picture can be saved, and the page says so clearly. */
    @Test
    fun soundWithoutAPictureCanBeSaved() {
        check = { LiveCheck(ConnectionTestResult.Reachable(listOf(AUDIO)), soundArrived = true, preview = null) }
        enterByHand()
        compose.waitUntil(5_000) { has("camera_check_no_picture") }
        compose.onNodeWithTag("camera_save").assertTextEquals(context.getString(R.string.action_save_anyway)).performScrollTo().performClick()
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
        compose.onNodeWithTag("camera_test_failure").assertTextEquals(context.getString(R.string.camera_test_no_answer))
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
        compose.onNodeWithTag("camera_by_hand").performScrollTo().performClick()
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
                val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                    listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text) +
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                    listOfNotNull(node.config.getOrNull(SemanticsProperties.TestTag))
                assertTrue("no password in $texts", texts.none { PASSWORD in it })
            }
        }
        compose.onNode(isRoot()).assertExists()
    }

    /** An alarm on every page: the button is there at once, and what was typed stays. */
    @Test
    fun anAlarmOnEveryPageShowsTheButtonAtOnce() {
        screen()
        for (page in listOf("camera_find", "camera_sign_in", "camera_check")) {
            when (page) {
                "camera_sign_in" -> {
                    compose.onNodeWithTag("camera_by_hand").performScrollTo().performClick()
                    compose.onNodeWithTag("camera_paste_url").performScrollTo().performClick()
                    compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Test camera")
                    compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream1")
                    compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement(PASSWORD)
                }

                "camera_check" -> {
                    compose.onNodeWithTag("camera_signin_next").performScrollTo().performClick()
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
        compose.onNodeWithTag("camera_by_hand").performScrollTo()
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
        compose.onNodeWithTag("camera_save").performScrollTo().performClick()
        compose.waitUntil(5_000) { has("camera_save_no_sound") }
        compose.runOnIdle { assertNull("not saved without sound", saved) }

        // Not reached: saving without the check is offered, with the notice.
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null) }
        compose.onNodeWithTag("camera_save").performScrollTo().performClick()
        compose.waitUntil(5_000) { has("camera_save_check_failed") }
        compose.onNodeWithTag("camera_save_unchecked").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(Credentials("tester", "secret2"), saved?.credentials) }

        // It passes: saved, and the check is kept.
        saved = null
        check = { LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) }
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret3")
        compose.onNodeWithTag("camera_save").performScrollTo().performClick()
        compose.waitUntil(5_000) { saved != null }
        compose.runOnIdle { assertEquals("rtsp://192.0.2.10:554/stream1", passed?.mainUrl) }
    }

    @Test
    fun aStoredCameraWithAChangedNameIsSavedWithoutACheck() {
        screen(STORED)
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Nursery")
        compose.onNodeWithTag("camera_save").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("Nursery", saved?.settings?.name)
            assertTrue("nothing checked", checked.isEmpty())
        }
    }

    /** By hand to the check of the test values: name, address with path, user and password. */
    private fun enterByHand() {
        search.value = SearchState(finished = true)
        screen()
        compose.enterCameraByHand()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Test camera")
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream1")
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement(PASSWORD)
        compose.onNodeWithTag("camera_signin_next").performScrollTo().performClick()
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
        const val PASSWORD = "secret"
        val VIDEO = StreamTrack(TrackKind.VIDEO, "H.264", "1920x1080")
        val AUDIO = StreamTrack(TrackKind.AUDIO, "G.711 A-law", "8000 Hz")
        val PICTURE_AND_SOUND = ConnectionTestResult.Reachable(listOf(VIDEO, AUDIO))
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
