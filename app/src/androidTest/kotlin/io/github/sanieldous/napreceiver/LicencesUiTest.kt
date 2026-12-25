package io.github.sanieldous.napreceiver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.ui.Licences
import io.github.sanieldous.napreceiver.ui.LicencesScreen
import io.github.sanieldous.napreceiver.ui.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * O2b, issue #262 (question 4): the row "Licences" on the list of the settings opens a page in the
 * app with the app's own licence and every library of assets/licences/libraries.txt, each with the
 * full text of its licence. Nothing on the page names an address of the project or links anywhere
 * (N4). The way back and the alarm are checked with the whole app in `NavigationUiTest` and
 * `AlarmLeavesScreensTest`; that the list matches the release build, by the task checkLicences.
 */
@RunWith(AndroidJUnit4::class)
class LicencesUiTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val density = context.resources.displayMetrics.density

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createComposeRule()

    /**
     * The data file: every line has its three parts, no module twice, every licence has its text,
     * and the libraries the app is built on are there.
     */
    @Test
    fun theListOfTheLibrariesIsCompleteAndEveryLicenceHasItsText() {
        val lines = context.assets.open(Licences.LIST).bufferedReader().use { it.readLines() }
            .map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        assertTrue("libraries listed", lines.size > 10)
        val modules = mutableListOf<String>()
        for (line in lines) {
            val parts = line.split("|").map(String::trim)
            assertEquals("three parts: $line", 3, parts.size)
            assertTrue("nothing empty: $line", parts.none(String::isEmpty))
            modules += parts[0]
            val text = Licences.text(context.assets, parts[2])
            assertTrue("a text for ${parts[2]}", text.length > 1_000)
        }
        assertEquals("no module twice", modules.size, modules.toSet().size)
        for (module in BUILT_ON) assertTrue("$module is listed", module in modules)

        val libraries = Licences.read(context.assets)
        assertTrue(libraries.isNotEmpty())
        assertEquals("every library once", libraries.size, libraries.map { it.name }.toSet().size)
        for (library in libraries) assertTrue("${library.name} has a licence", library.licences.isNotEmpty())
        assertEquals(
            "every module belongs to a library",
            modules.filter { !it.startsWith("bundled/") }.toSet(),
            libraries.flatMap { it.modules }.toSet(),
        )
    }

    /**
     * The row, the page, the app's licence, every library with its licence and modules, and one
     * licence text opened and closed again. No address anywhere.
     */
    @Test
    fun theRowOpensThePageWithEveryLibraryInEnglish() {
        compose.setContent { Host("en") }
        compose.onNodeWithTag("settings_licences")
            .performScrollTo()
            .assertTextContains("Licences")
            .assertTextContains("Libraries in the app and their licences")
            .performClick()
        compose.onNodeWithTag("licences_screen").assertExists()
        compose.onNodeWithTag("screen_title").assertTextEquals("Licences")
        compose.onNodeWithTag("licences_back")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_back))))

        // The app's own licence, by its id and in words.
        for (text in listOf("NapReceiver", "GPL-3.0-or-later", "GNU General Public License, version 3 or later", context.getString(R.string.licences_app_text))) {
            compose.onNode(hasText(text) and hasAnyAncestor(hasTestTag("licences_app")), useUnmergedTree = true).assertExists()
        }
        // Its text: closed at first, below the line on the warranty; opened, the GPL verbatim as in
        // the repository's LICENSE, whose own addresses (gnu.org, fsf.org) stand as plain text.
        compose.onNodeWithTag("licences_app_warranty", useUnmergedTree = true)
            .assertTextEquals("There is no warranty for NapReceiver, to the extent permitted by law.")
        assertTrue("no text open", openTexts().isEmpty())
        val appRow = compose.onNodeWithTag("licences_app_toggle").performScrollTo()
        assertEquals("Show licence text", appRow.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label)
        appRow.performClick()
        val gpl = Licences.text(context.assets, Licences.APP_LICENCE)
        assertTrue("the GPL from its first line", gpl.trimStart().startsWith("GNU GENERAL PUBLIC LICENSE"))
        assertTrue("the GPL whole", gpl.contains("END OF TERMS AND CONDITIONS") && gpl.length > 30_000)
        compose.onNodeWithTag(TEXT_PREFIX + "app")
            .performScrollTo()
            .assertTextContains("GNU GENERAL PUBLIC LICENSE", substring = true)
            .assertTextContains("15. Disclaimer of Warranty.", substring = true)
        assertNoAddress(allowedIn = setOf(TEXT_PREFIX + "app"))
        compose.onNodeWithTag("licences_app_toggle").performScrollTo().performClick()
        assertTrue("closed again", openTexts().isEmpty())

        // The headings are headings for TalkBack.
        compose.onNode(hasText("NapReceiver") and hasAnyAncestor(hasTestTag("licences_app")), useUnmergedTree = true)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNode(hasText("Libraries"), useUnmergedTree = true).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        // Every library of the file, with its licence and its modules; closed at first.
        val libraries = Licences.read(context.assets)
        for (library in libraries) {
            val row = compose.onNodeWithTag("licences_library_" + library.name).performScrollTo()
            row.assertTextContains(library.name)
            for (licence in library.licences) row.assertTextContains(Licences.nameOf(licence))
            for (module in library.modules) row.assertTextContains(module, substring = true)
            row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.settings_collapsed)))
            assertEquals("TalkBack hears what a tap does", "Show licence text", row.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label)
            assertTrue("48 dp to tap: ${library.name}", row.fetchSemanticsNode().size.height >= 48 * density - 1f)
        }
        assertTrue("no text open", openTexts().isEmpty())
        assertNoAddress(allowedIn = emptySet())

        // One text opened: the full licence as it came with the library, English, from its first line.
        val library = libraries.first { it.name == "AndroidX Media3" }
        val licence = Licences.text(context.assets, library.licences.single())
        val firstLine = licence.lines().first { it.isNotBlank() }.trim()
        assertEquals("Apache License", firstLine)
        val row = compose.onNodeWithTag("licences_library_" + library.name).performScrollTo().performClick()
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.settings_expanded)))
        assertEquals("Hide licence text", row.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label)
        compose.onNodeWithTag(TEXT_PREFIX + library.name)
            .performScrollTo()
            .assertTextContains(firstLine, substring = true)
            .assertTextContains("END OF TERMS AND CONDITIONS", substring = true)
        assertEquals("one text open", 1, openTexts().size)
        // The licence text is quoted as it came; it is plain text, nothing in it can be tapped.
        assertNoAddress(allowedIn = setOf(TEXT_PREFIX + library.name))

        // Another library: its text opens, the first one closes.
        val other = libraries.first { it.name == "Kotlin Standard Library" }
        compose.onNodeWithTag("licences_library_" + other.name).performScrollTo().performClick()
        compose.onNodeWithTag(TEXT_PREFIX + other.name).assertExists()
        assertTrue(compose.onAllNodesWithTag(TEXT_PREFIX + library.name).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("licences_library_" + other.name).performScrollTo().performClick()
        assertTrue("closed again", openTexts().isEmpty())

        // The arrow leads back to the settings.
        compose.onNodeWithTag("licences_back").performClick()
        compose.onNodeWithTag("settings_licences").assertExists()
    }

    /** In German the row and the page speak German; the names and texts of the licences stay English. */
    @Test
    fun theRowAndThePageInGerman() {
        compose.setContent { Host("de") }
        compose.onNodeWithTag("settings_licences")
            .performScrollTo()
            .assertTextContains("Lizenzen")
            .assertTextContains("Bibliotheken in der App und ihre Lizenzen")
            .performClick()
        compose.onNodeWithTag("screen_title").assertTextEquals("Lizenzen")
        compose.onNode(hasText("Bibliotheken"), useUnmergedTree = true).assertExists()
        compose.onNode(
            hasText("NapReceiver ist freie Software. Du darfst die App unter den Bedingungen dieser Lizenz weitergeben und verändern."),
            useUnmergedTree = true,
        ).assertExists()
        compose.onNode(hasText("GNU General Public License, version 3 or later"), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("licences_app_warranty", useUnmergedTree = true)
            .assertTextEquals("Für NapReceiver gibt es keine Gewährleistung, soweit das Gesetz das zulässt.")
        val row = compose.onNodeWithTag("licences_library_Guava").performScrollTo()
        row.assertTextContains("Apache License 2.0 (Apache-2.0)")
        assertEquals("Lizenztext zeigen", row.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label)
        row.performClick()
        compose.onNodeWithTag(TEXT_PREFIX + "Guava").performScrollTo().assertTextContains("Apache License", substring = true)
        assertNoAddress(allowedIn = setOf(TEXT_PREFIX + "Guava"))
    }

    /** The search of the settings finds the row by the words it shows, and leads to it on the list. */
    @Test
    fun theSearchFindsTheLicences() {
        compose.setContent { Host("en") }
        compose.onNodeWithTag("settings_search").performClick()
        compose.onNodeWithTag("settings_search_field").performTextInput("licence")
        compose.onNodeWithTag("settings_search_result_licences").assertTextContains("Licences")
        compose.tapWhenAtRest("settings_search_result_licences")
        compose.onNodeWithTag("settings_licences").assertIsDisplayed()
    }

    @Test
    fun theSearchFindsTheLicencesInGerman() {
        compose.setContent { Host("de") }
        compose.onNodeWithTag("settings_search").performClick()
        compose.onNodeWithTag("settings_search_field").performTextInput("Bibliotheken")
        compose.onNodeWithTag("settings_search_result_licences").assertTextContains("Lizenzen")
    }

    /**
     * With twice the font size in a small window the page scrolls to its last library and the open
     * text, and the rows stay 48 dp to tap.
     */
    @Test
    fun aLargeFontInASmallWindowScrolls() {
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 480.dp)) then DeviceConfigurationOverride.FontScale(2f)) {
                LicencesScreen(onBack = { })
            }
        }
        val last = Licences.read(context.assets).last()
        val row = compose.onNodeWithTag("licences_library_" + last.name).performScrollTo()
        row.assertIsDisplayed()
        assertTrue(row.fetchSemanticsNode().size.height >= 48 * density - 1f)
        row.performClick()
        compose.onNodeWithTag(TEXT_PREFIX + last.name).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("licences_back").assertIsDisplayed()
    }

    /**
     * Spec 14.1, review of PR 282: during a test alarm the page shows the bar of the test alarm
     * like every page of the settings, and its button ends it; without one, no bar.
     */
    @Test
    fun duringATestAlarmThePageShowsTheWayToEndIt() {
        var sounding by mutableStateOf(true)
        var acknowledged = 0
        compose.setContent { LicencesScreen(onBack = { }, testAlarmSounding = sounding, onAcknowledgeTestAlarm = { acknowledged++; sounding = false }) }
        compose.onNodeWithTag("settings_test_alarm_bar").assertIsDisplayed()
        compose.onNodeWithTag("settings_test_alarm_bar_acknowledge").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, acknowledged) }
        assertTrue("the bar is gone", compose.onAllNodesWithTag("settings_test_alarm_bar").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("licences_back").assertIsDisplayed()
    }

    /** The licence texts that are open. */
    private fun openTexts(): List<SemanticsNode> =
        compose.onAllNodes(SemanticsMatcher("an open licence text") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(TEXT_PREFIX) == true })
            .fetchSemanticsNodes()

    /**
     * No text of the page names an address, a link or the project's repository; only the nodes
     * tagged [allowedIn], the licence texts quoted as they came, may hold the address in their own
     * first lines ("http://www.apache.org/licenses/"), and never as a link.
     */
    private fun assertNoAddress(allowedIn: Set<String>) {
        val found = mutableListOf<String>()
        fun collect(node: SemanticsNode) {
            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty()
            for (text in texts) {
                assertTrue("a link in ${tag ?: text.text.take(40)}", text.getLinkAnnotations(0, text.length).isEmpty())
            }
            val words = texts.map { it.text } +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                listOfNotNull(
                    node.config.getOrNull(SemanticsProperties.StateDescription),
                    node.config.getOrNull(SemanticsActions.OnClick)?.label,
                )
            for (word in words) {
                if (PROJECT.containsMatchIn(word)) found += "$tag: $word"
                if (tag !in allowedIn && ADDRESS.containsMatchIn(word)) found += "$tag: $word"
            }
            node.children.forEach(::collect)
        }
        compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach(::collect)
        assertTrue("addresses on the page: $found", found.isEmpty())
    }

    /** The settings, and the licences in their place once the row was tapped, as the app has them. */
    @Composable
    private fun Host(language: String) {
        var licences by remember { mutableStateOf(false) }
        DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList(language))) {
            if (licences) {
                LicencesScreen(onBack = { licences = false })
            } else {
                SettingsScreen(
                    settings = AppSettings(),
                    monitoring = false,
                    onChange = { },
                    fileNote = null,
                    fileNoteNames = "",
                    onExport = { },
                    onImport = { },
                    onShowSetup = { },
                    onBack = { },
                    onOpenLicences = { licences = true },
                )
            }
        }
    }

    private companion object {
        const val TEXT_PREFIX = "licences_text_"

        /** An address of any kind. */
        val ADDRESS = Regex("""https?:|www\.|\.html\b|\.io\b|\.org\b|\.com\b""", RegexOption.IGNORE_CASE)

        /** The project's own addresses, which the page never names (issue #262, question 4). */
        val PROJECT = Regex("""github|sanieldous""", RegexOption.IGNORE_CASE)

        /** Modules the app is built on (app/build.gradle.kts); the list must hold them. */
        val BUILT_ON = listOf(
            "androidx.core:core-ktx",
            "androidx.activity:activity-compose",
            "androidx.compose.ui:ui",
            "androidx.compose.material3:material3",
            "androidx.media3:media3-exoplayer",
            "androidx.media3:media3-exoplayer-rtsp",
            "androidx.media3:media3-session",
            "androidx.media3:media3-ui",
            "org.jetbrains.kotlin:kotlin-stdlib",
            "org.jetbrains.kotlinx:kotlinx-coroutines-core",
            "com.google.guava:guava",
        )
    }
}
