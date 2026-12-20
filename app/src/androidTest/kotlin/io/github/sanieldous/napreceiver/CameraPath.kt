package io.github.sanieldous.napreceiver

import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement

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
 */
internal fun ComposeTestRule.tapAfterTyping(tag: String, tryMs: Long = TAP_TRY_MS, done: () -> Boolean) {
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

internal const val CAMERA_WAIT_MS = 10_000L
private const val TAP_TRIES = 4
private const val LOG_TAG = "CameraPath"
private const val TAP_TRY_MS = 2_000L

/** A check plays the stream and waits for its sound: longer than a test of the connection. */
internal const val CHECK_WAIT_MS = 40_000L
