package io.github.sanieldous.napreceiver

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
import io.github.sanieldous.napreceiver.ui.NapTheme
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transformWhile
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #114, camera variant A: every page and state of the camera screen in German, with made-up
 * cameras, saved as pictures with the results (camera-*.png). The owner sees them there without a
 * phone. Each walk checks that its pages are there, and each picture gets the checks of every
 * screen ([ScreenChecks], issue #264): no text cut off or overlapped, "Acknowledge alarm" of the
 * test alarm in view, touch targets of 48 dp, a label on whatever can be tapped. A picture that
 * cannot be saved fails nothing.
 */
@RunWith(AndroidJUnit4::class)
class CameraPicturesTest {

    @get:Rule
    val compose = createComposeRule()

    private val search = MutableStateFlow(SearchState())
    private var check: suspend (String) -> LiveCheck = { LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) }
    private var streams: StreamsResult = StreamsResult.NoAnswer
    private var saveTest: suspend (String) -> ConnectionTestResult = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) }
    private var monitoring by mutableStateOf(false)
    private var testAlarm by mutableStateOf(false)

    /** The view the screen is shown in, for the keyboard's insets. */
    @Volatile
    private var rootView: View? = null

    /** Issue #264: what the checks of each picture found; the test fails once with all of them. */
    private val checks = ScreenChecks(compose)
    private val findings = ScreenFindings()

    @After
    fun screensChecked() {
        findings.assertNone("the pictures of the camera screen")
    }

    private fun screen(camera: Camera? = null, size: DpSize? = null, fontScale: Float = 1f) {
        compose.setContent {
            rootView = LocalView.current
            val locale = DeviceConfigurationOverride.Locales(LocaleList("de")) then DeviceConfigurationOverride.FontScale(fontScale)
            DeviceConfigurationOverride(if (size != null) locale then DeviceConfigurationOverride.ForcedSize(size) else locale) {
                NapTheme {
                    Box(Modifier.fillMaxSize().testTag(SCREEN_TAG)) {
                        CameraScreen(
                            camera = camera,
                            newId = { "new" },
                            credentialsLost = false,
                            monitoring = monitoring,
                            busy = false,
                            saveFailed = false,
                            onTest = { saveTest(it) },
                            onTestAudioOnly = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                            onAllowLocalNetwork = { },
                            onSearch = {
                                search.transformWhile { state ->
                                    emit(state)
                                    !state.finished
                                }
                            },
                            onFindStreams = { _, _, _, _, _ -> streams },
                            onSave = { },
                            onDelete = { },
                            onBack = { },
                            onCheck = { check(it) },
                            lastCheck = LastCheck(LAST_CHECK_AT, STORED.settings.mainUrl, picture = true).takeIf { camera != null },
                            testAlarmSounding = testAlarm,
                        )
                    }
                }
            }
        }
    }

    /** a, c, d and the missing permission: the page "find". */
    @Test
    fun theFindPage() {
        screen()
        waitFor("camera_find")
        save("camera-find-searching")
        search.value = SearchState(cameras = listOf(TAPO))
        waitFor("camera_search_result_192.0.2.10")
        save("camera-find-found-so-far")
        search.value = SearchState(cameras = listOf(TAPO, REOLINK, OTHER_DEVICE), finished = true)
        waitFor("camera_find_again")
        save("camera-find-several")

        search.value = SearchState(finished = true)
        compose.onNodeWithTag("camera_find_again").inReach().performClick()
        waitFor("camera_find_none")
        save("camera-find-none")

        search.value = SearchState(finished = true, problem = SearchProblem.PERMISSION_MISSING)
        compose.onNodeWithTag("camera_find_again").inReach().performClick()
        waitFor("camera_find_allow")
        save("camera-find-permission")
    }

    /** b1, b2, b3, f1 and a camera that names no stream, from a camera found. */
    @Test
    fun aFoundCamera() {
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        streams = StreamsResult.Found(
            listOf(
                FoundStream("Mainstream", 1920, 1080, "rtsp://192.0.2.10:554/stream1"),
                FoundStream("Substream", 640, 360, "rtsp://192.0.2.10:554/stream2"),
            ),
        )
        screen()
        waitFor("camera_find_next")
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        waitFor("camera_signin_found")
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        save("camera-signin")

        // b2: the rows as they tick, with the check still running.
        check = { awaitCancellation() }
        next()
        waitFor("camera_check_row_streams")
        save("camera-check-running")

        check = { LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null) }
        back()
        next()
        waitFor("camera_check_passed")
        save("camera-check-passed")

        // F15: monitoring started during the check; it stops, and the page says so.
        check = { awaitCancellation() }
        back()
        next()
        // The streams are known by now; the check goes straight to picture and sound.
        waitFor("camera_check_cancel")
        monitoring = true
        waitFor("camera_check_interrupted")
        monitoring = false
        waitFor("camera_check_interrupted")
        save("camera-check-interrupted")

        // f1
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.AUTHENTICATION_FAILED, "401 Unauthorized"), false, null) }
        back()
        next()
        waitFor("camera_sign_in_refused")
        save("camera-signin-refused")
    }

    /**
     * Issue #132: a camera that names three streams, one of which does not answer: the check plays
     * them one after the other, skips that one and names it; and the page where none answers.
     */
    @Test
    fun aCameraWithAStreamThatDoesNotAnswer() {
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        streams = StreamsResult.Found(
            listOf(
                FoundStream("mainStream", 2304, 1296, "rtsp://192.0.2.10:554/stream1"),
                FoundStream("minorStream", 1280, 720, "rtsp://192.0.2.10:554/stream2"),
                FoundStream("jpegStream", 640, 360, "rtsp://192.0.2.10:554/stream8"),
            ),
        )
        val gate = CompletableDeferred<Unit>()
        check = { url ->
            if (url.endsWith("/stream8")) {
                gate.await()
                LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null)
            } else {
                LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null)
            }
        }
        screen()
        waitFor("camera_find_next")
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        waitFor("camera_signin_found")
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        next()
        waitFor("camera_check_progress")
        save("camera-check-stream-progress")
        gate.complete(Unit)
        waitFor("camera_check_passed")
        compose.onNodeWithTag("camera_check_skipped").performScrollTo()
        save("camera-check-stream-skipped")
    }

    /** Issue #132: none of the streams answers, though the camera listed them: the stream is named. */
    @Test
    fun aCameraWhoseStreamsDoNotAnswer() {
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        streams = StreamsResult.Found(
            listOf(
                FoundStream("mainStream", 2304, 1296, "rtsp://192.0.2.10:554/stream1"),
                FoundStream("minorStream", 1280, 720, "rtsp://192.0.2.10:554/stream2"),
            ),
        )
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null) }
        screen()
        waitFor("camera_find_next")
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        waitFor("camera_signin_found")
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        next()
        waitFor("camera_check_failed")
        save("camera-check-stream-no-answer")
    }

    /** A camera found that names no stream (no ONVIF, none of the usual paths): on by hand. */
    @Test
    fun aFoundCameraWithoutStreams() {
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        screen()
        waitFor("camera_find_next")
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        waitFor("camera_signin_found")
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        next()
        waitFor("camera_check_no_streams")
        save("camera-check-no-streams")
    }

    /** e, f2, f3 and a camera that does not answer, entered by hand. */
    @Test
    fun aCameraByHand() {
        search.value = SearchState(finished = true)
        screen()
        compose.enterCameraByHand(whole = false)
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Kinderzimmer")
        compose.onNodeWithTag("camera_host").performScrollTo().performTextReplacement("192.0.2.10")
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        compose.onNodeWithTag("camera_name").performScrollTo()
        save("camera-byhand")
        compose.onNodeWithTag("camera_paste_url").performScrollTo().performClick()
        waitFor("camera_main_url")
        save("camera-byhand-whole")

        check = { LiveCheck(PICTURE_AND_SOUND, soundArrived = false, preview = null) }
        next()
        waitFor("camera_check_no_sound")
        save("camera-check-no-sound")

        check = { LiveCheck(ConnectionTestResult.Reachable(listOf(AUDIO)), soundArrived = true, preview = null) }
        back()
        next()
        waitFor("camera_check_no_picture")
        save("camera-check-no-picture")

        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null) }
        back()
        next()
        waitFor("camera_check_failed")
        save("camera-check-not-reached")
    }

    /** g: the page of a stored camera, its bottom, and a check before saving that did not get through. */
    @Test
    fun thePageOfAStoredCamera() {
        screen(camera = STORED)
        waitFor("camera_last_check")
        save("camera-edit")
        compose.onNodeWithTag("camera_delete").performScrollTo()
        save("camera-edit-bottom")
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null) }
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret2")
        saveAfterTyping(until = "camera_save_check_failed")
        compose.onNodeWithTag("camera_save_unchecked").performScrollTo()
        save("camera-edit-check-failed")
    }

    /**
     * Issue #183: once the keyboard has settled, one tap on "Save" is enough, as for a user. The
     * other tests tap again when a tap is lost while the keyboard slides in ([saveAfterTyping]);
     * this one makes sure a button that needs two taps cannot hide behind that.
     */
    @Test
    fun saveTakesOneTapOnceTheKeyboardHasSettled() {
        screen(camera = STORED)
        waitFor("camera_last_check")
        check = { LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null) }
        compose.onNodeWithTag("camera_password").performScrollTo().performClick()
        compose.onNodeWithTag("camera_password").performTextReplacement("secret2")
        val settled = keyboardSettled()
        compose.onNodeWithTag("camera_save").inReach().performClick()
        explained("one tap on camera_save brought no result ($settled)") {
            compose.waitUntil(UI_WAIT_MS) { compose.hasCameraTag("camera_save_check_failed") }
        }
    }

    /**
     * Waits until the keyboard is shown (an emulator without one shows none) and has stopped
     * moving: its height and the place of "Save" stay the same over several frames. Says what it
     * saw, for the message of a failure.
     */
    private fun keyboardSettled(): String {
        val shownBy = SystemClock.elapsedRealtime() + KEYBOARD_WAIT_MS
        while (SystemClock.elapsedRealtime() < shownBy && keyboardHeight() == 0) SystemClock.sleep(POLL_MS)
        var last = ""
        var same = 0
        val settledBy = SystemClock.elapsedRealtime() + UI_WAIT_MS
        while (SystemClock.elapsedRealtime() < settledBy && same < STABLE_READS) {
            compose.waitForIdle()
            val now = "keyboard ${keyboardHeight()} px, save at ${compose.onNodeWithTag("camera_save").fetchSemanticsNode().boundsInRoot}"
            same = if (now == last) same + 1 else 0
            last = now
            SystemClock.sleep(POLL_MS)
        }
        return "$last, settled ${same >= STABLE_READS}"
    }

    /** The height of the keyboard over the screen; 0 while none is shown. */
    private fun keyboardHeight(): Int {
        var height = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val insets = rootView?.let(ViewCompat::getRootWindowInsets)
            height = if (insets?.isVisible(WindowInsetsCompat.Type.ime()) == true) insets.getInsets(WindowInsetsCompat.Type.ime()).bottom else 0
        }
        return height
    }

    /**
     * F1, F18b: the background stream of a stored camera does not answer, the main stream passed:
     * the page says so, with one filled action and, at its end, what saving unchecked means.
     */
    @Test
    fun aStoredCameraWhoseBackgroundStreamDoesNotAnswer() {
        screen(camera = STORED.copy(settings = STORED.settings.copy(backgroundUrl = "rtsp://192.0.2.10:554/stream8")))
        waitFor("camera_last_check")
        check = { url ->
            if (url.endsWith("/stream8")) {
                LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null)
            } else {
                LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null)
            }
        }
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret2")
        saveAfterTyping(until = "camera_save_background_failed")
        // The keyboard of the password field may still take the lower half: the lines and the
        // buttons below them, scrolled up to its edge.
        compose.onNodeWithTag("camera_check_again").performScrollTo()
        save("camera-edit-background-failed")
        compose.onNodeWithTag("camera_save_unchecked_note").performScrollTo()
        save("camera-edit-background-failed-bottom")
    }

    /** The same in the assistant: a background stream chosen from the list does not answer. */
    @Test
    fun aChosenBackgroundStreamThatDoesNotAnswer() {
        search.value = SearchState(cameras = listOf(TAPO), finished = true)
        streams = StreamsResult.Found(
            listOf(
                FoundStream("mainStream", 2304, 1296, "rtsp://192.0.2.10:554/stream1"),
                FoundStream("minorStream", 1280, 720, "rtsp://192.0.2.10:554/stream2"),
                FoundStream("jpegStream", 640, 360, "rtsp://192.0.2.10:554/stream8"),
            ),
        )
        check = { url ->
            if (url.endsWith("/stream8")) {
                LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), false, null)
            } else {
                LiveCheck(PICTURE_AND_SOUND, soundArrived = true, preview = null)
            }
        }
        screen()
        waitFor("camera_find_next")
        compose.onNodeWithTag("camera_find_next").inReach().performClick()
        waitFor("camera_signin_found")
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        next()
        waitFor("camera_check_passed")
        compose.tapWhenAtRest("camera_check_streams")
        waitFor("camera_streams_apply")
        compose.onNodeWithTag("camera_streams_background_rtsp://192.0.2.10:554/stream8").performScrollTo().performClick()
        compose.onNodeWithTag("camera_streams_apply").performClick()
        waitFor("camera_check_background_failed")
        compose.onNodeWithTag("camera_check_main_stream").performScrollTo()
        save("camera-check-background-failed")
        compose.onNodeWithTag("camera_save_unchecked_note").performScrollTo()
        save("camera-check-background-failed-bottom")
    }

    /** Landscape, a phone on its side. */
    @Test
    fun inLandscape() {
        search.value = SearchState(cameras = listOf(TAPO, REOLINK), finished = true)
        screen(size = DpSize(LANDSCAPE_WIDTH_DP.dp, LANDSCAPE_HEIGHT_DP.dp))
        waitFor("camera_find_again")
        save("camera-landscape-find")
        compose.onNodeWithTag("camera_by_hand").inReach().performClick()
        waitFor("camera_name")
        save("camera-landscape-byhand")
        compose.onNodeWithTag("camera_paste_url").performScrollTo().performClick()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Kinderzimmer")
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream1")
        next()
        waitFor("camera_check_passed")
        save("camera-landscape-check")
    }

    /** Twice the font size on a narrow phone of 320 dp. */
    @Test
    fun withALargeFont() {
        search.value = SearchState(finished = true)
        screen(size = DpSize(NARROW_WIDTH_DP.dp, NARROW_HEIGHT_DP.dp), fontScale = 2f)
        waitFor("camera_find_none")
        save("camera-large-find")
        compose.onNodeWithTag("camera_by_hand").inReach().performClick()
        waitFor("camera_name")
        save("camera-large-byhand")
        compose.onNodeWithTag("camera_paste_url").performScrollTo().performClick()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Kinderzimmer")
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream1")
        next()
        waitFor("camera_check_passed")
        save("camera-large-check")
        // The end of the page, scrolled there: the action stays pinned below it.
        compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("camera_check")))
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, SCROLL_TO_END_PX) }
        save("camera-large-check-bottom")
    }

    /** Landscape in a window high enough for the main action to stay pinned at the bottom. */
    @Test
    fun inAHighLandscapeWindow() {
        search.value = SearchState(finished = true)
        screen(size = DpSize(WIDE_LANDSCAPE_WIDTH_DP.dp, WIDE_LANDSCAPE_HEIGHT_DP.dp))
        waitFor("camera_find_none")
        compose.onNodeWithTag("camera_by_hand").inReach().performClick()
        waitFor("camera_name")
        compose.onNodeWithTag("camera_paste_url").performScrollTo().performClick()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Kinderzimmer")
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream1")
        next()
        waitFor("camera_check_passed")
        waitFor("camera_pinned")
        save("camera-landscape-pinned")
    }

    /** O8: a test alarm from the setup still sounds; the camera screen ends it with the bar of the settings. */
    @Test
    fun theTestAlarmBar() {
        testAlarm = true
        search.value = SearchState(cameras = listOf(TAPO, REOLINK), finished = true)
        screen()
        waitFor("camera_test_alarm_bar")
        save("camera-test-alarm-bar")
    }

    /**
     * By its action, not by a tap: an open keyboard may cover the button on a small screen. Once the
     * page is at rest: the keyboard of the password is taller on Android 17, "Continue" then leaves
     * its pinned place for one in the content, and the node found before is gone when its action runs
     * (big run 52679193450, API 37.2: "the Modifier node is not currently attached").
     */
    private fun next() {
        compose.waitUntilAtRest("camera_signin_next")
        compose.onNodeWithTag("camera_signin_next").inReach().performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun back() {
        compose.onNodeWithTag("camera_back").performClick()
        waitFor("camera_signin_next")
    }

    private fun waitFor(tag: String) {
        explained("$tag did not appear within $UI_WAIT_MS ms") {
            compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        }
        compose.waitForIdle()
    }

    /**
     * "Save" on the page of a stored camera, right after typing into it, until [until] shows. Typing
     * opens the keyboard, and the page makes room for it while it slides in: the button pinned at
     * the bottom moves up, and a tap aimed at where it stood a moment before hits nothing. That is
     * the cause of the two timeouts of this class in the pipeline (issue #183): in both, the log of
     * the device shows the keyboard sliding in at the moment of the tap, and then nothing for ten
     * seconds. [tapAfterTyping] taps again only when no result came, so the check before saving
     * still has to reach [until] by itself.
     */
    private fun saveAfterTyping(until: String) {
        explained("$until did not appear after tapping camera_save") {
            compose.tapAfterTyping("camera_save") { compose.hasCameraTag(until) }
        }
        compose.waitForIdle()
    }

    /**
     * Runs [wait]; if it times out, the failure says [what] and which tags the screen showed then,
     * so that a lost tap (the page unchanged, "camera_save" still there and nothing checking) can
     * be told from a check that never ended or a page that went elsewhere.
     */
    private fun explained(what: String, wait: () -> Unit) {
        try {
            wait()
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("$what. Tags on the screen: ${tagsOnScreen()}", e)
        }
    }

    private fun tagsOnScreen(): String = runCatching {
        val tags = mutableListOf<String>()
        fun collect(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.TestTag)?.let(tags::add)
            node.children.forEach(::collect)
        }
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach(::collect)
        tags.joinToString()
    }.getOrElse { "not readable (${it.javaClass.simpleName})" }

    /**
     * Saves what the screen shows as a PNG where the test runner collects extra output, as the
     * pictures of the settings do. Nothing fails if that is not possible. Then the page gets the
     * checks of every screen ([ScreenChecks], issue #264), once the keyboard has stopped moving.
     */
    private fun save(name: String) {
        picture(name)
        keyboardStill()
        val musts = if (testAlarm) listOf(Must.tag("acknowledge test alarm", "camera_test_alarm_bar", Room.WHOLE_AT_REST)) else emptyList()
        findings += checks.check("$name (de)", ScreenRules(frameTag = SCREEN_TAG, musts = musts))
    }

    /**
     * Typing opens the keyboard, and the page makes room for it while it slides in: the checks look
     * once its height stayed the same for [STILL_READS] reads in a row, at most [KEYBOARD_WAIT_MS].
     */
    private fun keyboardStill() {
        var last = -1
        var same = 0
        val until = SystemClock.elapsedRealtime() + KEYBOARD_WAIT_MS
        while (SystemClock.elapsedRealtime() < until && same < STILL_READS) {
            val now = keyboardHeight()
            same = if (now == last) same + 1 else 0
            last = now
            SystemClock.sleep(POLL_MS)
        }
        compose.waitForIdle()
    }

    private fun picture(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        runCatching {
            compose.waitForIdle()
            val image = compose.onNodeWithTag(SCREEN_TAG).captureToImage().asAndroidBitmap()
            val file = File(dir, "$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        }.onFailure { Log.w(LOG_TAG, "picture $name not saved: ${it.javaClass.simpleName}") }
    }

    private companion object {
        const val SCREEN_TAG = "test_screen"
        const val LOG_TAG = "CameraPicturesTest"
        const val UI_WAIT_MS = 10_000L
        const val KEYBOARD_WAIT_MS = 3_000L
        const val POLL_MS = 100L

        /** Reads in a row, [POLL_MS] apart, in which neither the keyboard nor "Save" moved. */
        const val STABLE_READS = 3

        /** Reads in a row, [POLL_MS] apart, in which the keyboard did not move, before the checks. */
        const val STILL_READS = 5
        const val PNG_QUALITY = 100
        const val LANDSCAPE_WIDTH_DP = 640
        const val LANDSCAPE_HEIGHT_DP = 360
        const val NARROW_WIDTH_DP = 320
        const val NARROW_HEIGHT_DP = 640
        const val WIDE_LANDSCAPE_WIDTH_DP = 1280
        const val WIDE_LANDSCAPE_HEIGHT_DP = 720
        const val SCROLL_TO_END_PX = 100_000f

        /** 12 December 2026, 21:40 UTC: a made-up time of the last check. */
        const val LAST_CHECK_AT = 1_797_111_600_000L
        val VIDEO = StreamTrack(TrackKind.VIDEO, "H.264", "1920x1080")
        val AUDIO = StreamTrack(TrackKind.AUDIO, "AAC", "16000 Hz")
        val PICTURE_AND_SOUND = ConnectionTestResult.Reachable(listOf(VIDEO, AUDIO))
        val TAPO = FoundCamera(host = "192.0.2.10", model = "Tapo C110", deviceId = "urn:uuid:tapo", rtspPorts = listOf(554), onvif = true)
        val REOLINK = FoundCamera(host = "192.0.2.11", name = "Reolink E1", rtspPorts = listOf(554))
        val OTHER_DEVICE = FoundCamera(host = "192.0.2.99")
        val STORED = Camera(
            "stored",
            CameraSettings(name = "Kinderzimmer", mainUrl = "rtsp://192.0.2.10:554/stream1", backgroundUrl = "rtsp://192.0.2.10:554/stream2"),
            Credentials("tester", "secret"),
        )
    }
}
