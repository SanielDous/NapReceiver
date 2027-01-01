package io.github.sanieldous.napreceiver

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.playback.DiagnosticLog

/**
 * Issue #114, camera variant A: the way through the assistant for a new camera. From its first
 * page ("find", where the search runs at once) by hand to the page "sign in", with the whole RTSP
 * address in one field ([whole]) or in its parts. The fields `camera_name`, `camera_user` and
 * `camera_password` stand there, and `camera_main_url` with [whole].
 */
internal fun ComposeTestRule.enterCameraByHand(whole: Boolean = true) {
    waitUntil(CAMERA_WAIT_MS) { hasCameraTag("camera_by_hand") }
    onNodeWithTag("camera_by_hand").inReach().performClick()
    waitUntil(CAMERA_WAIT_MS) { hasCameraTag("camera_name") }
    if (whole && !hasCameraTag("camera_main_url")) {
        onNodeWithTag("camera_paste_url").performScrollTo().performClick()
        waitUntil(CAMERA_WAIT_MS) { hasCameraTag("camera_main_url") }
    }
}

/** Fills the page "sign in" by hand with [url] and the sign-in, and goes on to the check. */
internal fun ComposeTestRule.enterCamera(name: String, url: String, user: String, password: String) {
    enterCameraByHand()
    onNodeWithTag("camera_name").performScrollTo().performTextReplacement(name)
    onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement(url)
    onNodeWithTag("camera_user").performScrollTo().performTextReplacement(user)
    onNodeWithTag("camera_password").performScrollTo().performTextReplacement(password)
    tapAfterTyping("camera_signin_next") { hasCameraTag("camera_check") }
}

/**
 * Taps [tag] right after typing, until [done]. Typing opens the keyboard, and edge to edge the page
 * makes room for it while it slides in: a button scrolled into view a moment before can stand
 * elsewhere when the tap arrives, and the tap then hits nothing (the cause of the timeouts of
 * `aCameraWithoutOnvifSaysSoAndKeepsTheAddress` and of the connection test before #114). Each
 * try waits [tryMs] for its result, so that a tap that worked is not repeated.
 *
 * The first tap waits, as [tapWhenAtRest] does, until the keyboard and [tag] have come to rest, so
 * that it is aimed where the button stands; a node that does not come to rest (none, or several)
 * is tapped as before, and the log says so.
 */
internal fun ComposeTestRule.tapAfterTyping(tag: String, tryMs: Long = TAP_TRY_MS, done: () -> Boolean) {
    if (done()) return
    runCatching { waitUntilAtRest(tag) }.onFailure { Log.w(LOG_TAG, "tapping $tag without waiting for rest: ${it.message}") }
    repeat(TAP_TRIES) { round ->
        if (done()) return
        // Issue #183: a tap that needed repeating is told, so that a button users must tap twice
        // shows up in the log of a green run as well.
        if (round > 0) Log.w(LOG_TAG, "tapping $tag again (try ${round + 1}): the tap before brought no result within $tryMs ms")
        // A button outside a scrolling page, like the arrow at the top, has nothing to scroll.
        runCatching { onNodeWithTag(tag).performScrollTo() }
        runCatching { onNodeWithTag(tag).performClick() }
        val worked = runCatching { waitUntil(tryMs) { runCatching(done).getOrDefault(false) } }.isSuccess
        if (worked) return
    }
    waitUntil(tryMs) { done() }
}

/**
 * Taps [tag] once, after the keyboard and the page have come to rest (see [waitUntilAtRest]).
 *
 * Typing focuses a field, and Android may then change the keyboard: on the image of Android 17
 * (37.2) the keyboard of a password field has a row of digits and is 24 px taller than the one of
 * the user name. In the window of the emulator the page then becomes so low that "Continue" stops
 * being pinned above the keyboard and runs with the content (spec F1: "nur in sehr niedrigen
 * Fenstern läuft sie mit dem Inhalt"), below the visible part. Compose's idle state does not wait
 * for the keyboard: a tap right after typing was aimed at the pinned button and arrived after it
 * had gone, and the test waited in vain for the next page (big run 51234775766, API 37.2, five
 * tests of CameraFlowUiTest, each in one of three runs). A person sees the button go and taps
 * where it is now; this waits for the same.
 *
 * The first button on the page after "Continue" needs it too: the keyboard still slides away there,
 * and a made-up check has passed by then, while a real one takes seconds (big run 51821537087, API
 * 35: "Streams" tapped within 0.3 s of the keyboard being told to hide, and no page opened).
 */
internal fun ComposeTestRule.tapWhenAtRest(tag: String) {
    waitUntilAtRest(tag)
    onNodeWithTag(tag).inReach().performClick()
}

/**
 * Waits until the keyboard's height and the place of the node [tag] have stayed the same for
 * [AT_REST_MS]. The keyboard changes its height about 0.1 s after a field gets the focus and then
 * slides for a few hundred milliseconds, so a shorter quiet time could fall before the change.
 */
internal fun ComposeTestRule.waitUntilAtRest(tag: String) {
    var seen: Pair<Int, Rect>? = null
    var since = SystemClock.uptimeMillis()
    val deadline = since + AT_REST_WAIT_MS
    while (true) {
        waitForIdle()
        val nodes = onAllNodesWithTag(tag).fetchSemanticsNodes()
        val now = nodes.singleOrNull()?.let { node ->
            var ime = -1
            (node.root as? ViewRootForTest)?.view?.let { view ->
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    ime = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: -1
                }
            }
            ime to node.boundsInWindow
        }
        val clock = SystemClock.uptimeMillis()
        if (now == null || now != seen) {
            seen = now
            since = clock
        } else if (clock - since >= AT_REST_MS) {
            return
        }
        check(clock < deadline) { "$tag did not come to rest within $AT_REST_WAIT_MS ms: ${nodes.size} node(s), last $seen" }
        SystemClock.sleep(AT_REST_POLL_MS)
    }
}

/**
 * Waits for the check to come to an end and saves: after a check that passed with "Save", else
 * without the check, if [unchecked] allows it.
 */
internal fun ComposeTestRule.saveCheckedCamera(unchecked: Boolean = false) {
    waitUntil(CHECK_WAIT_MS) {
        hasCameraTag("camera_save") || (unchecked && hasCameraTag("camera_check_failed"))
    }
    if (hasCameraTag("camera_save")) {
        onNodeWithTag("camera_save").inReach().performClick()
    } else {
        onNodeWithTag("camera_save_unchecked").performScrollTo().performClick()
    }
}

/**
 * Issue #114: brings the node into reach. A button pinned at the bottom of a page is in reach
 * already and has nothing to scroll; one in a scrolling page (a low window) is scrolled to.
 */
internal fun SemanticsNodeInteraction.inReach(): SemanticsNodeInteraction {
    var parent = fetchSemanticsNode().parent
    while (parent != null) {
        if (SemanticsActions.ScrollBy in parent.config) return performScrollTo()
        parent = parent.parent
    }
    return this
}

internal fun ComposeTestRule.hasCameraTag(tag: String): Boolean =
    onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

/**
 * Waits until the check ends and asserts that it passed ("Picture and sound arrive"). A check that
 * ends otherwise fails at once, with the title it ended with and the end of the app's log, instead
 * of a bare timeout after [waitMs]: a check after the search on API 33 (big run 51656579230) said
 * "Camera not reached" after 5 s, and the test only said "Condition still not satisfied after
 * 40000 ms" 35 s later, which read like a search that found nothing.
 */
internal fun ComposeTestRule.waitForCheckPassed(waitMs: Long = CHECK_WAIT_MS) {
    waitUntil(waitMs) { CHECK_ENDS.any { hasCameraTag(it) } }
    if (hasCameraTag("camera_check_passed")) return
    val ended = CHECK_ENDS.filter { hasCameraTag(it) }
    val title = ended.firstOrNull()?.let { tag ->
        runCatching { onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.joinToString() }.getOrNull()
    }
    val log = DiagnosticLog.text().lines().takeLast(CHECK_LOG_LINES).joinToString("\n")
    throw AssertionError("the check did not pass: it ended with $ended, \"$title\"\n$log")
}

internal const val CAMERA_WAIT_MS = 10_000L
private const val TAP_TRIES = 4
private const val LOG_TAG = "CameraPath"
private const val TAP_TRY_MS = 2_000L
private const val AT_REST_MS = 600L
private const val AT_REST_POLL_MS = 50L
private const val AT_REST_WAIT_MS = 10_000L

/** A check plays the stream and waits for its sound: longer than a test of the connection. */
internal const val CHECK_WAIT_MS = 40_000L

/**
 * The titles a check ends with (CameraPages: passed, no picture, no sound, failed or not reached, no
 * streams), and "Check again", the only way on from a check that was stopped.
 */
private val CHECK_ENDS = listOf(
    "camera_check_passed", "camera_check_no_picture", "camera_check_no_sound", "camera_check_failed",
    "camera_check_no_streams", "camera_check_again",
)
private const val CHECK_LOG_LINES = 12
