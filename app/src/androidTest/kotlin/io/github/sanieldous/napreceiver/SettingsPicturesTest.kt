package io.github.sanieldous.napreceiver

import io.github.sanieldous.napreceiver.core.view.StateWords
import android.Manifest
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.theme.NapPalette
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.ui.AppScreen
import io.github.sanieldous.napreceiver.ui.ThemeChoice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Issue #114, settings A and navigation B: walks the settings and the way to them as the app shows
 * them, in German, with a made-up camera, and saves what it sees as pictures with the results (see
 * [save]). The owner sees the screens there without a phone. The walk checks that each screen is
 * there; a picture that cannot be saved fails nothing.
 */
@RunWith(AndroidJUnit4::class)
class SettingsPicturesTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<ComponentActivity>? = null

    /** Android's dark mode before a test changed it, to be put back. */
    private var nightBefore: String? = null

    @Before
    fun setUp() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        instrumentation.runOnMainSync { ThemeChoice.followSystem = false }
        clear()
        SetupMarker(context).finished = true
        DeviceChecks.fixedForTests = READY
        val cameras = CameraStore(context)
        cameras.save(camera)
        cameras.selectedId = camera.id
    }

    @After
    fun tearDown() {
        try {
            instrumentation.runOnMainSync {
                MonitorMode.alarm = false
                MonitorMode.alarmSounding = false
                MonitorMode.testAlarmSounding = false
                MonitorMode.state = WatchdogState.OFF
                MonitorMode.stateWords = StateWords.NONE
            }
            // Closed first: the app would set the theme of its settings again as it recomposes.
            scenario?.close()
        } finally {
            nightBefore?.let { shell("cmd uimode night $it") }
            clear()
            instrumentation.runOnMainSync { ThemeChoice.followSystem = false }
            DeviceChecks.fixedForTests = null
        }
    }

    /** The top bar of the home screen, the list, the pages, "Advanced", the page "Diagnostics" and the log. */
    @Test
    fun theListThePagesAndTheDebugScreen() {
        app()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_camera").assertIsDisplayed()
        compose.onNodeWithTag("home_settings").assertIsDisplayed().assertIsEnabled()
        save("nav-home")

        compose.onNodeWithTag("home_settings").performClick()
        waitForList()
        save("settings-list-dark")

        openPage("settings_group_alarm")
        save("settings-alarm")
        compose.onNodeWithTag("settings_advanced_alarm").performScrollTo().performClick()
        waitForTag("settings_reconnect_delay")
        // "Advanced" at the top of the page, a little below its bar, with what it opened below it.
        val advanced = compose.onNodeWithTag("settings_advanced_alarm").fetchSemanticsNode().boundsInRoot
        val bar = compose.onNodeWithTag("screen_title").fetchSemanticsNode().boundsInRoot
        val margin = with(compose.density) { ADVANCED_MARGIN_DP.dp.toPx() }
        compose.onAllNodes(hasScrollAction()).onFirst().performSemanticsAction(SemanticsActions.ScrollBy) {
            it(0f, advanced.top - bar.bottom - margin)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("settings_advanced_alarm").assertIsDisplayed()
        save("settings-alarm-advanced")
        backToList()

        openPage("settings_group_warnings")
        save("settings-warnings")
        backToList()
        openPage("settings_group_display")
        save("settings-display")
        backToList()
        openPage("settings_group_file")
        save("settings-file")
        backToList()

        // Issue #142: the page of the log, and the log itself.
        DiagnosticLog.add("Monitor", "start monitoring, a line for the picture", start = true)
        openPage("settings_group_diagnostics")
        save("settings-diagnostics")
        compose.onNodeWithTag("settings_log_view").performScrollTo().performClick()
        waitForTag("log_screen")
        settle()
        save("settings-log")
    }

    /**
     * N4a, issue #131: the way through a VPN app over mobile data switched on: its line on the list,
     * and its page with the warning below the switch.
     */
    @Test
    fun theConnectionPageWithTheVpnOn() {
        SettingsStore(context).save(AppSettings(vpnOverMobileData = true))
        app()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForList()
        compose.onNodeWithTag("settings_group_connection").performScrollTo()
        save("settings-list-vpn-on")
        openPage("settings_group_connection")
        compose.onNodeWithTag("settings_vpn_mobile").assertIsOn()
        save("settings-connection-vpn-on")
    }

    /** The list in the light theme, with "follow the phone" on a phone in light mode. */
    @Test
    fun theListInTheLightTheme() {
        SettingsStore(context).save(AppSettings(theme = Theme.FOLLOW_SYSTEM))
        // The emulator of the pipeline may be in dark mode; the activity starts in light mode.
        nightBefore = Regex("Night mode: (\\w+)").find(shell("cmd uimode night"))?.groupValues?.get(1) ?: "no"
        shell("cmd uimode night no")
        app()
        waitForTag("home_settings")
        compose.waitUntil(UI_WAIT_MS) { ThemeChoice.followSystem }
        compose.onNodeWithTag("home_settings").performClick()
        waitForList()
        save("settings-list-light")
    }

    /** The search in German with several results, and the page a result opens with its row lit. */
    @Test
    fun theSearchInGermanAndAPageItOpens() {
        app()
        search("Lautstärke")
        save("settings-search-de")

        // A row under "Advanced" far down its page, so that the page scrolls to it.
        val result = RAMP_RESULT.takeIf { count(it) > 0 } ?: results().first()
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag(result).performClick()
            var frames = 0
            while (frames++ < MAX_FRAMES && !(count("settings_page_back") == 1 && count("screen_area") == 1)) {
                compose.mainClock.advanceTimeByFrame()
            }
            // The page has come and scrolls to the row, which is lit and fades.
            compose.mainClock.advanceTimeBy(LIT_AFTER_MS)
            compose.onNodeWithTag("settings_page_back").assertIsDisplayed()
            save("settings-search-hit")
        } finally {
            compose.mainClock.autoAdvance = true
        }
        waitUntilCount("screen_area", 1)
        compose.onNodeWithTag("settings_page_back").assertIsDisplayed()
    }

    /** The search in English, once, with several results. */
    @Test
    fun theSearchInEnglish() {
        app(locale = Locale.ENGLISH)
        search("warn")
        save("settings-search-en")
    }

    /**
     * The bar of the test alarm on the list, while it sounds; the service is not asked for a sound.
     * Issue #114: the bar is amber, the colour of a warning; red belongs to a real alarm.
     */
    @Test
    fun theBarOfTheTestAlarmOnTheList() {
        app()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForList()
        instrumentation.runOnMainSync { MonitorMode.testAlarmSounding = true }
        waitForTag("settings_test_alarm_bar")
        compose.onNodeWithTag("settings_test_alarm_bar_acknowledge").assertIsDisplayed()
        val bar = compose.onNodeWithTag("settings_test_alarm_bar").captureToImage().toPixelMap()
        // The tag stands inside the padding of the bar: halfway down at the left is the first
        // letter of "Test alarm sounding", the top left corner is the bar itself.
        val pixel = bar[1, 1]
        // The amber of the theme shown, chosen the way NapTheme chooses it.
        var nightMode = true
        checkNotNull(scenario).onActivity { nightMode = it.resources.configuration.isNightModeActive }
        val dark = !ThemeChoice.followSystem || nightMode
        Log.i(LOG_TAG, "test alarm bar: follow the phone ${ThemeChoice.followSystem}, night mode $nightMode")
        val amber = Color((if (dark) NapPalette.dark else NapPalette.light).warningContainer)
        assertTrue(
            "the bar is the warning container, not $pixel",
            abs(pixel.red - amber.red) < COLOR_TOLERANCE &&
                abs(pixel.green - amber.green) < COLOR_TOLERANCE &&
                abs(pixel.blue - amber.blue) < COLOR_TOLERANCE,
        )
        save("settings-test-alarm-bar")
    }

    /** The list at twice the font size on a phone 320 dp wide, in German. */
    @Test
    fun theListWithALargeFontOnANarrowPhone() {
        app(widthDp = SMALL_WIDTH_DP, heightDp = SMALL_HEIGHT_DP, fontScale = 2f)
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForList()
        save("settings-list-font2-320")
    }

    /**
     * G6: the end of the list with the privacy policy, the legal notice and the version, in German
     * and in English, and the address shown as text on a phone without a browser.
     */
    @Test
    fun theLegalPagesAtTheEndOfTheList() {
        app()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForList()
        compose.onNodeWithTag("settings_version").performScrollTo()
        compose.waitForIdle()
        save("settings-list-legal-de")

        // Android answers as on a phone without an app for web pages.
        val noBrowser = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult =
                throw ActivityNotFoundException("no browser in this test")
        }
        instrumentation.addMonitor(noBrowser)
        try {
            compose.onNodeWithTag("settings_privacy_policy").performScrollTo().performClick()
            waitForTag("settings_privacy_policy_note")
        } finally {
            instrumentation.removeMonitor(noBrowser)
        }
        compose.onNodeWithTag("settings_privacy_policy_note").performScrollTo()
        compose.waitForIdle()
        save("settings-legal-no-browser-de")
        scenario?.close()

        app(locale = Locale.ENGLISH)
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForList()
        // Issue #230: the top of the list in English, with the summaries of the default settings.
        save("settings-list-en")
        compose.onNodeWithTag("settings_version").performScrollTo()
        compose.waitForIdle()
        save("settings-list-legal-en")
    }

    /**
     * G6: the German rows of the privacy policy and the legal notice at twice the font size on a
     * phone 320 dp wide. "Datenschutzerklärung" may break, but nothing of it is cut off.
     */
    @Test
    fun theLegalPagesWithALargeFontOnANarrowPhone() {
        app(widthDp = SMALL_WIDTH_DP, heightDp = SMALL_HEIGHT_DP, fontScale = 2f)
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForList()
        compose.onNodeWithTag("settings_legal_notice").performScrollTo()
        compose.onNodeWithTag("settings_privacy_policy").performScrollTo()
        compose.waitForIdle()
        save("settings-legal-font2-320-de")

        val screen = compose.onNodeWithTag(SCREEN_TAG).fetchSemanticsNode().boundsInRoot
        val german = resources(Locale.GERMAN)
        for (title in listOf(R.string.action_privacy_policy, R.string.action_legal_notice).map { german.getString(it) }) {
            val node = compose.onAllNodesWithText(title, useUnmergedTree = true).onFirst()
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            val last = layout.lineCount - 1
            // Every letter is laid out, no line reaches past the text's width, and the last line
            // lies within its height: it may break, but nothing of it is cut off.
            assertEquals("$title: every letter laid out", title.length, layout.getLineEnd(last))
            for (line in 0..last) {
                assertTrue("$title: line $line within the width", layout.getLineRight(line) <= layout.size.width + 1f)
            }
            assertTrue("$title: all ${layout.lineCount} lines within the height", layout.getLineBottom(last) <= layout.size.height + 1f)
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue("$title within the screen: $bounds", bounds.right <= screen.right + 1f)
        }
    }

    /** During an alarm the symbol of the settings on the home screen is locked. */
    @Test
    fun theSettingsSymbolIsLockedDuringAnAlarm() {
        app()
        waitForTag("home_settings")
        val german = resources(Locale.GERMAN)
        instrumentation.runOnMainSync {
            MonitorMode.state = WatchdogState.ALARM
            val cause = german.getString(R.string.cause_no_data)
            MonitorMode.stateWords = StateWords(german.getString(R.string.card_alarm), cause, german.getString(R.string.watchdog_alarm, cause))
            MonitorMode.alarm = true
            MonitorMode.alarmSounding = true
        }
        waitForTag("home_acknowledge")
        compose.waitUntil(UI_WAIT_MS) {
            runCatching { compose.onNodeWithTag("home_settings").assertIsNotEnabled() }.isSuccess
        }
        save("nav-home-alarm")
    }

    private fun search(query: String) {
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForList()
        compose.onNodeWithTag("settings_search").performClick()
        waitForTag("settings_search_field")
        compose.onNodeWithTag("settings_search_field").performTextInput(query)
        compose.waitUntil(UI_WAIT_MS) { results().size >= 2 }
        // The keyboard goes, so that the picture shows the results it would cover.
        runCatching { compose.onNodeWithTag("settings_search_field").performImeAction() }
        settle()
    }

    /** The tags of the results of the search, in their order. */
    private fun results(): List<String> =
        runCatching {
            compose.onAllNodes(isResult).fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
        }.getOrDefault(emptyList())

    private val isResult = SemanticsMatcher("a result of the search") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(RESULT_PREFIX) == true
    }

    private fun openPage(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        waitForTag("settings_page_back")
        waitUntilCount("screen_area", 1)
        compose.waitForIdle()
    }

    private fun backToList() {
        compose.onNodeWithTag("settings_page_back").performClick()
        waitForList()
    }

    private fun waitForList() {
        waitForTag("settings_back")
        waitUntilCount("settings_page_back", 0)
        waitUntilCount("screen_area", 1)
        compose.waitForIdle()
    }

    /**
     * The app as the activity shows it, in [locale] (German unless said), on a light phone. With a
     * size the screen is that big in dp, at a density that fits it on the emulator, with [fontScale].
     */
    private fun app(locale: Locale = Locale.GERMAN, widthDp: Int? = null, heightDp: Int? = null, fontScale: Float = 1f) {
        val cameras = CameraStore(context)
        val settingsStore = SettingsStore(context)
        val launched = ActivityScenario.launch(ComponentActivity::class.java)
        scenario = launched
        launched.onActivity { activity ->
            Log.i(LOG_TAG, "night mode of the activity: ${activity.resources.configuration.isNightModeActive}")
            activity.setContent { appContent(cameras, settingsStore, locale, widthDp, heightDp, fontScale) }
        }
        compose.waitForIdle()
    }

    /** What [app] shows: the screens of the app in a [locale], a size and a font size of their own. */
    @Composable
    private fun appContent(cameras: CameraStore, settingsStore: SettingsStore, locale: Locale, widthDp: Int?, heightDp: Int?, fontScale: Float) {
        val base = LocalContext.current
        val configuration = LocalConfiguration.current
        val resources = remember(configuration, locale) { resources(locale, configuration) }
        val localized = remember(base, resources) {
            object : ContextWrapper(base) {
                override fun getResources(): Resources = resources
            }
        }
        val metrics = context.resources.displayMetrics
        val density = if (widthDp != null && heightDp != null) {
            minOf(metrics.density, metrics.widthPixels / widthDp.toFloat(), metrics.heightPixels * FIT / heightDp)
        } else {
            metrics.density
        }
        CompositionLocalProvider(
            LocalDensity provides Density(density, fontScale),
            LocalContext provides localized,
            LocalConfiguration provides resources.configuration,
            LocalResources provides resources,
        ) {
            val size = if (widthDp != null && heightDp != null) Modifier.size(widthDp.dp, heightDp.dp) else Modifier.fillMaxSize()
            Box(size.testTag(SCREEN_TAG)) {
                AppScreen(
                    controller = null,
                    cameras = cameras,
                    settingsStore = settingsStore,
                    deviceState = { READY },
                    onFixStartProblem = { },
                    startRequested = false,
                    onStartRequestTaken = { },
                    onStart = { },
                    onStop = { },
                )
            }
        }
    }

    /** The resources of the app in [locale], otherwise as in [base]. */
    private fun resources(locale: Locale, base: Configuration = context.resources.configuration): Resources {
        val config = Configuration(base).apply { setLocale(locale) }
        return context.createConfigurationContext(config).resources
    }

    /**
     * Saves what the screen shows as a PNG where the test runner collects extra output; Gradle
     * copies it next to the results, and the pipeline keeps it with them. The owner sees the
     * screens there without a phone. Nothing fails if that is not possible.
     */
    private fun save(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        runCatching {
            val image = compose.onNodeWithTag(SCREEN_TAG).captureToImage().asAndroidBitmap()
            val file = File(dir, "$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        }.onFailure { Log.w(LOG_TAG, "picture $name not saved: ${it.javaClass.simpleName}") }
    }

    /** Lets time pass while the screens keep working: the keyboard goes, the screen reads the service. */
    private fun settle() {
        runCatching { compose.waitUntil(SETTLE_MS) { false } }
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    private fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun waitUntilCount(tag: String, expected: Int) {
        compose.waitUntil(UI_WAIT_MS) { count(tag) == expected }
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(UI_WAIT_MS) { count(tag) > 0 }
    }

    private fun clear() {
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** A made-up camera at a documentation address, with the credentials of the test camera. */
    private val camera = Camera(
        id = "settings-pictures-test",
        settings = CameraSettings(name = "Kinderzimmer", mainUrl = "rtsp://192.0.2.10:554/stream1"),
        credentials = Credentials("tester", "secret"),
    )

    private companion object {
        const val SCREEN_TAG = "test_screen"
        const val LOG_TAG = "SettingsPicturesTest"
        const val RESULT_PREFIX = "settings_search_result_"
        const val RAMP_RESULT = RESULT_PREFIX + "ramp"
        const val UI_WAIT_MS = 10_000L
        const val SETTLE_MS = 1_000L
        const val SMALL_WIDTH_DP = 320
        const val SMALL_HEIGHT_DP = 640

        /** The share of the emulator's height the screen may take: the window is a little smaller. */
        const val FIT = 0.85f
        const val PNG_QUALITY = 100
        const val COLOR_TOLERANCE = 0.02f

        /** Frames of 16 ms: well beyond the 300 ms of a transition. */
        const val MAX_FRAMES = 60

        /** Room between the bar of a page and "Advanced" scrolled up to it: the bar's own padding and more. */
        const val ADVANCED_MARGIN_DP = 24

        /** After the page has come: the scroll to the row is done, and the row still lit. */
        const val LIT_AFTER_MS = 500L
        val READY = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryPercent = 90,
            batteryOptimized = false,
            charging = true,
            localNetworkAllowed = true,
            notificationsAllowed = true,
        )
    }
}
