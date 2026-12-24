package io.github.sanieldous.napreceiver

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule

/**
 * How many nodes [matcher] finds, or null while there is no Compose screen to look at.
 *
 * The rule of the test counts only the screens of a resumed activity. An intent to the activity in
 * front (what a tap on a notification sends), a recreate or a system window pauses it for a
 * moment, and a look in that moment throws "No compose hierarchies found" even though the screen
 * comes straight back (RestartNoticeTest in run 51563118628: paused for 3 ms after the tap). That
 * is "not yet", not an answer. Every other failure still throws.
 */
internal fun ComposeTestRule.countOnScreen(matcher: SemanticsMatcher): Int? =
    try {
        onAllNodes(matcher).fetchSemanticsNodes().size
    } catch (failure: IllegalStateException) {
        if (failure.message?.startsWith(NO_SCREEN) == true) null else throw failure
    }

/** Waits until [matcher] finds a node; a moment without a screen counts as "not yet". */
internal fun ComposeTestRule.waitUntilShown(what: String, matcher: SemanticsMatcher, timeoutMs: Long) {
    waitUntil("$what is on screen", timeoutMs) { (countOnScreen(matcher) ?: 0) > 0 }
}

/**
 * Waits until [matcher] finds nothing on a screen that is there: a moment without a screen does
 * not count as "gone".
 */
internal fun ComposeTestRule.waitUntilNotShown(what: String, matcher: SemanticsMatcher, timeoutMs: Long) {
    waitUntil("$what is gone from a screen that is there", timeoutMs) { countOnScreen(matcher) == 0 }
}

/** The start of the message of Compose's test rule when no activity with a Compose screen is resumed. */
private const val NO_SCREEN = "No compose hierarchies found"
