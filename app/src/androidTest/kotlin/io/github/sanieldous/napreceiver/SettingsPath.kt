package io.github.sanieldous.napreceiver

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.SettingsItem
import io.github.sanieldous.napreceiver.ui.tag
import io.github.sanieldous.napreceiver.ui.title

/**
 * Issue #114, settings A: the way to a row of the settings, from the home screen or from anywhere
 * in the settings: through the list to the page of its category, with "Advanced" opened if it
 * stands there. The row is scrolled into view.
 *
 * [tag] is the tag of the row or of a part of it: `settings_ramp_seconds` belongs to `settings_ramp`.
 */
internal fun ComposeTestRule.openSetting(tag: String): SemanticsNodeInteraction {
    val item = checkNotNull(settingsItemOf(tag)) { "no row of the settings holds $tag" }
    waitUntil(PATH_WAIT_MS) { has("home_settings") || inSettings() }
    if (!inSettings()) {
        onNodeWithTag("home_settings").performClick()
        waitUntil(PATH_WAIT_MS) { has("settings_back") }
    }
    waitForIdle()
    if (!has(tag)) {
        val category = item.category
        val onItsPage = category != null && has("settings_page_back") && titleIs(category.title)
        if (!onItsPage) {
            // Back to the list: from a page, from the search, or from a page opened by the search.
            repeat(2) {
                when {
                    has("settings_page_back") -> onNodeWithTag("settings_page_back").performClick()
                    has("settings_search_back") -> onNodeWithTag("settings_search_back").performClick()
                }
                waitForIdle()
            }
            waitUntil(PATH_WAIT_MS) { has("settings_back") }
            if (category != null) {
                onNodeWithTag(category.tag).performScrollTo().performClick()
                waitUntil(PATH_WAIT_MS) { has("settings_page_back") }
                waitForIdle()
            }
        }
        if (!has(tag) && item.advanced && category != null) {
            onNodeWithTag("settings_advanced_" + category.name.lowercase()).performScrollTo().performClick()
            waitForIdle()
        }
        waitUntil(PATH_WAIT_MS) { has(tag) }
    }
    return onNodeWithTag(tag).performScrollTo()
}

/** The row of the settings that [tag] belongs to: the one with the longest tag it begins with. */
internal fun settingsItemOf(tag: String): SettingsItem? =
    SettingsItem.entries.filter { tag == it.tag || tag.startsWith(it.tag + "_") }.maxByOrNull { it.tag.length }

private fun ComposeTestRule.inSettings(): Boolean =
    has("settings_back") || has("settings_page_back") || has("settings_search_back")

private fun ComposeTestRule.has(tag: String): Boolean =
    runCatching { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

private fun ComposeTestRule.titleIs(title: Int): Boolean {
    val text = InstrumentationRegistry.getInstrumentation().targetContext.getString(title)
    return runCatching {
        onAllNodesWithTag("screen_title").fetchSemanticsNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } == text
        }
    }.getOrDefault(false)
}

private const val PATH_WAIT_MS = 10_000L
