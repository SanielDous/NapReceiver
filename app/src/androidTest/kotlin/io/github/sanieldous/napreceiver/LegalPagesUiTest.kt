package io.github.sanieldous.napreceiver

import android.app.Activity
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.intl.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.ui.SettingsScreen
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * G6, N4: the privacy policy and the legal notice stand on the list of the settings, under the
 * safety note, and go to the browser of the phone in the language of the app; the app loads nothing
 * itself. The intents are caught before a browser opens, the way `SettingsUiTest` catches the share
 * sheet.
 */
@RunWith(AndroidJUnit4::class)
class LegalPagesUiTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theLegalPagesGoToTheBrowserInEnglish() {
        compose.setContent { InLanguage("en") }
        checkRows(
            Words(privacy = "Privacy policy", legal = "Legal notice", opens = "Opens in the browser", action = "Open page in the browser"),
            privacyUrl = "$SITE/privacy.html",
            legalUrl = "$SITE/legal-notice.html",
        )
    }

    @Test
    fun theLegalPagesGoToTheBrowserInGerman() {
        compose.setContent { InLanguage("de") }
        checkRows(
            Words(privacy = "Datenschutzerklärung", legal = "Impressum", opens = "Öffnet im Browser", action = "Seite im Browser öffnen"),
            privacyUrl = "$SITE/de/datenschutz.html",
            legalUrl = "$SITE/de/impressum.html",
        )
    }

    /**
     * Issue #228: the app speaks Spanish, but the legal pages exist in English and German only, so
     * the Spanish rows lead to the English pages.
     */
    @Test
    fun theLegalPagesGoToTheEnglishPagesInSpanish() {
        compose.setContent { InLanguage("es") }
        checkRows(
            Words(privacy = "Política de privacidad", legal = "Aviso legal", opens = "Se abre en el navegador", action = "Abrir la página en el navegador"),
            privacyUrl = "$SITE/privacy.html",
            legalUrl = "$SITE/legal-notice.html",
        )
    }

    /** Issue #228: the same in Dutch, whose rows also lead to the English pages. */
    @Test
    fun theLegalPagesGoToTheEnglishPagesInDutch() {
        compose.setContent { InLanguage("nl") }
        checkRows(
            Words(privacy = "Privacybeleid", legal = "Juridische informatie", opens = "Opent in de browser", action = "Pagina openen in de browser"),
            privacyUrl = "$SITE/privacy.html",
            legalUrl = "$SITE/legal-notice.html",
        )
    }

    /** Issue #228: the same in Polish; the Polish rows lead to the English pages. */
    @Test
    fun theLegalPagesGoToTheEnglishPagesInPolish() {
        compose.setContent { InLanguage("pl") }
        checkRows(
            Words(privacy = "Polityka prywatności", legal = "Nota prawna", opens = "Otwiera się w przeglądarce", action = "Otwórz stronę w przeglądarce"),
            privacyUrl = "$SITE/privacy.html",
            legalUrl = "$SITE/legal-notice.html",
        )
    }

    /**
     * Issue #228: the app speaks Brazilian Portuguese, but the legal pages exist in English and German
     * only, so the Portuguese rows lead to the English pages.
     */
    @Test
    fun theLegalPagesGoToTheEnglishPagesInPortuguese() {
        compose.setContent { InLanguage("pt-BR") }
        checkRows(
            Words(privacy = "Política de privacidade", legal = "Informações legais", opens = "Abre no navegador", action = "Abrir página no navegador"),
            privacyUrl = "$SITE/privacy.html",
            legalUrl = "$SITE/legal-notice.html",
        )
    }

    /** The same in French: the French rows lead to the English pages. */
    @Test
    fun theLegalPagesGoToTheEnglishPagesInFrench() {
        compose.setContent { InLanguage("fr") }
        checkRows(
            Words(privacy = "Politique de confidentialité", legal = "Mentions légales", opens = "S’ouvre dans le navigateur", action = "Ouvrir la page dans le navigateur"),
            privacyUrl = "$SITE/privacy.html",
            legalUrl = "$SITE/legal-notice.html",
        )
    }

    /**
     * Issue #228: the app speaks Italian, but the legal pages exist in English and German only, so
     * the Italian rows lead to the English pages.
     */
    @Test
    fun theLegalPagesGoToTheEnglishPagesInItalian() {
        compose.setContent { InLanguage("it") }
        checkRows(
            Words(privacy = "Informativa sulla privacy", legal = "Note legali", opens = "Si apre nel browser", action = "Apri la pagina nel browser"),
            privacyUrl = "$SITE/privacy.html",
            legalUrl = "$SITE/legal-notice.html",
        )
    }

    /** Without an app for web pages, the address stands under the row as text, and nothing else happens. */
    @Test
    fun withoutABrowserTheAddressIsShownAsText() {
        compose.setContent { InLanguage("en") }
        val note = "settings_privacy_policy_note"
        assertTrue(compose.onAllNodesWithTag(note).fetchSemanticsNodes().isEmpty())
        val started = startedBy(failure = { ActivityNotFoundException("No Activity found to handle $it") }) {
            compose.onNodeWithTag("settings_privacy_policy").performScrollTo().performClick()
            compose.waitForIdle()
        }
        assertEquals("the browser was asked once", 1, started.size)
        compose.onNodeWithTag(note)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("No browser could be opened on this phone. The address: $SITE/privacy.html")
        compose.onNodeWithTag(note).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        // The other row is untouched.
        assertTrue(compose.onAllNodesWithTag("settings_legal_notice_note").fetchSemanticsNodes().isEmpty())
    }

    /**
     * The same in German, with a browser Android does not let the app start (a handler that is not
     * exported, a policy of the device): the app goes on, and the address is shown the same way.
     */
    @Test
    fun aBrowserThatMayNotBeStartedShowsTheAddressInGerman() {
        compose.setContent { InLanguage("de") }
        val started = startedBy(failure = { SecurityException("Permission Denial: starting $it") }) {
            compose.onNodeWithTag("settings_legal_notice").performScrollTo().performClick()
            compose.waitForIdle()
        }
        assertEquals("the browser was asked once", 1, started.size)
        compose.onNodeWithTag("settings_legal_notice_note")
            .performScrollTo()
            .assertTextEquals("Auf diesem Handy ließ sich kein Browser öffnen. Die Adresse: $SITE/de/impressum.html")
        // Still working: the other row opens its page.
        val next = startedBy { compose.onNodeWithTag("settings_privacy_policy").performScrollTo().performClick() }
        assertEquals("$SITE/de/datenschutz.html", next.single().dataString)
    }

    /** Without an app for web pages, in German. */
    @Test
    fun withoutABrowserTheAddressIsShownAsTextInGerman() {
        compose.setContent { InLanguage("de") }
        startedBy(failure = { ActivityNotFoundException("No Activity found to handle $it") }) {
            compose.onNodeWithTag("settings_privacy_policy").performScrollTo().performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithTag("settings_privacy_policy_note")
            .performScrollTo()
            .assertTextEquals("Auf diesem Handy ließ sich kein Browser öffnen. Die Adresse: $SITE/de/datenschutz.html")
    }

    /** The search of the settings finds both rows by the words they show, and leads back to the list. */
    @Test
    fun theSearchFindsThePages() {
        compose.setContent { InLanguage("en") }
        compose.onNodeWithTag("settings_search").performClick()
        compose.onNodeWithTag("settings_search_field").performTextInput("privacy")
        compose.onNodeWithTag("settings_search_result_privacy_policy").assertTextContains("Privacy policy")
        compose.onNodeWithTag("settings_search_field").performTextReplacement("legal")
        compose.onNodeWithTag("settings_search_result_legal_notice").performClick()
        compose.onNodeWithTag("settings_legal_notice").assertIsDisplayed()
        compose.onNodeWithTag("settings_back").assertExists()
    }

    @Test
    fun theSearchFindsThePagesInGerman() {
        compose.setContent { InLanguage("de") }
        compose.onNodeWithTag("settings_search").performClick()
        compose.onNodeWithTag("settings_search_field").performTextInput("Impressum")
        compose.onNodeWithTag("settings_search_result_legal_notice").assertExists()
        compose.onNodeWithTag("settings_search_field").performTextReplacement("Datenschutz")
        compose.onNodeWithTag("settings_search_result_privacy_policy").performClick()
        compose.onNodeWithTag("settings_privacy_policy").assertIsDisplayed()
    }

    /** N4: the end of the list names the version as the start line of the log does. */
    @Test
    fun theListNamesTheVersion() {
        compose.setContent { InLanguage("en") }
        compose.onNodeWithTag("settings_version")
            .performScrollTo()
            .assertTextEquals("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR}, ${BuildConfig.VERSION_CODE}, commit ${BuildConfig.GIT_COMMIT})")
        assertTrue(
            "the version comes last",
            compose.onNodeWithTag("settings_version").getUnclippedBoundsInRoot().top >=
                compose.onNodeWithTag("settings_legal_notice").getUnclippedBoundsInRoot().bottom,
        )
    }

    /**
     * The privacy policy names every permission the app asks for. `.github/site/check_facts.py`
     * compares its table, the README and this list with the manifest of the app; this test compares
     * the list with what Android reports for the built app, so a permission that a library merges
     * into the app fails here. The only others allowed are the app's own signature permissions
     * (androidx.core declares one to keep its receivers to the app).
     */
    @Test
    fun theAppAsksForThePermissionsOfThePrivacyPolicyAndNoOthers() {
        val context = instrumentation.targetContext
        val manager = context.packageManager
        val requested = manager
            .getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
            .requestedPermissions.orEmpty().toSet()
        val own = requested.filter { it.startsWith("${context.packageName}.") }
        assertEquals(PERMISSIONS_OF_THE_PRIVACY_POLICY, requested - own.toSet())
        own.forEach { name ->
            val info = manager.getPermissionInfo(name, 0)
            assertEquals("$name is declared by the app", context.packageName, info.packageName)
            assertEquals("$name is a signature permission", PermissionInfo.PROTECTION_SIGNATURE, info.protection)
        }
    }

    private data class Words(val privacy: String, val legal: String, val opens: String, val action: String)

    /**
     * Both rows: below the safety note, with their words; a button for TalkBack that says it opens
     * the browser; a tap hands the page to the browser, and nothing else.
     */
    private fun checkRows(words: Words, privacyUrl: String, legalUrl: String) {
        // Measured at one place of the list: scrolling between them would move the rows.
        compose.onNodeWithTag("settings_legal_notice").performScrollTo()
        val safety = compose.onNodeWithTag("settings_safety_note").getUnclippedBoundsInRoot()
        val privacy = compose.onNodeWithTag("settings_privacy_policy").getUnclippedBoundsInRoot()
        val legal = compose.onNodeWithTag("settings_legal_notice").getUnclippedBoundsInRoot()
        assertTrue("below the safety note", privacy.top >= safety.bottom && legal.top >= privacy.bottom)

        for ((tag, title, url) in listOf(
            Triple("settings_privacy_policy", words.privacy, privacyUrl),
            Triple("settings_legal_notice", words.legal, legalUrl),
        )) {
            val row = compose.onNodeWithTag(tag).performScrollTo()
            row.assertTextContains(title).assertTextContains(words.opens)
            row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            val label = row.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label
            assertEquals("TalkBack hears where the tap goes", words.action, label)

            val started = startedBy { row.performClick() }
            assertEquals("one activity for $tag", 1, started.size)
            val view = started.single()
            assertEquals(Intent.ACTION_VIEW, view.action)
            assertEquals(url, view.dataString)
            assertTrue("a page for a browser", view.hasCategory(Intent.CATEGORY_BROWSABLE))
            assertTrue("the browser in a task of its own", (view.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
            assertTrue("no note without a reason", compose.onAllNodesWithTag(tag + "_note").fetchSemanticsNodes().isEmpty())
        }
    }

    /**
     * The activities [block] starts, caught before they open. With [failure], Android answers with
     * that exception, as on a phone without an app for web pages or with one the app may not start.
     */
    private fun startedBy(failure: ((Intent) -> RuntimeException)? = null, block: () -> Unit): List<Intent> {
        val started = CopyOnWriteArrayList<Intent>()
        val catcher = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                started.add(Intent(intent))
                failure?.let { throw it(intent) }
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(catcher)
        try {
            block()
            compose.waitForIdle()
        } finally {
            instrumentation.removeMonitor(catcher)
        }
        return started
    }

    @Composable
    private fun InLanguage(language: String) {
        DeviceConfigurationOverride(DeviceConfigurationOverride.Locales(LocaleList(language))) {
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
            )
        }
    }

    private companion object {
        const val SITE = "https://sanieldous.github.io/NapReceiver"

        /** The table of the privacy policy and of the README; `check_facts.py` compares it with the manifest. */
        val PERMISSIONS_OF_THE_PRIVACY_POLICY = setOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_LOCAL_NETWORK",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE",
            "android.permission.CHANGE_WIFI_MULTICAST_STATE",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.WAKE_LOCK",
            "android.permission.VIBRATE",
            "android.permission.USE_FULL_SCREEN_INTENT",
            "android.permission.RECEIVE_BOOT_COMPLETED",
        )
    }
}
