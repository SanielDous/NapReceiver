package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.LocaleConfig
import android.content.Context
import android.content.res.Resources
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #230, spec O10: Android offers the app under Settings -> Apps -> App languages with every
 * language the app has texts in, and the app follows the language chosen there. The expected list,
 * [BuildConfig.APP_LANGUAGES], is read by the build from the folders values-<language>/ that hold a
 * strings.xml, so a new language is expected as soon as its folder exists. What a change of language
 * does to a running monitoring is in [LanguageChangeE2eTest].
 */
@RunWith(AndroidJUnit4::class)
class AppLanguagesTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        clear()
        SetupMarker(context).finished = true
        DeviceChecks.fixedForTests = READY
        AppLanguage.reset()
    }

    @After
    fun tearDown() {
        try {
            scenario?.close()
        } finally {
            // The other tests run in the language of the emulator; this waits until it is back.
            try {
                AppLanguage.reset()
            } finally {
                clear()
                SetupMarker(context).finished = true
                DeviceChecks.fixedForTests = null
            }
        }
    }

    /** The list Android shows names each language of the app once, and nothing else. */
    @Test
    fun androidOffersExactlyTheLanguagesTheAppHasTextsIn() {
        val config = LocaleConfig(context)
        assertEquals("the app hands Android a list of its languages", LocaleConfig.STATUS_SUCCESS, config.status)
        val offered = checkNotNull(config.supportedLocales) { "the list of languages is empty" }
        val tags = (0 until offered.size()).map { offered[it].toLanguageTag() }.sorted()
        val expected = AppLanguage.all.sorted()
        assertTrue("English and German at least: $expected", expected.containsAll(listOf("en", "de")))
        assertEquals(expected, tags)
    }

    /**
     * A language chosen for the app alone changes its texts at once, on the open home screen and in
     * the names of the notification channels, while the phone keeps its own; taken back, the app
     * speaks the phone's language again. For every language of the app the emulator does not use.
     */
    @Test
    fun theAppFollowsTheLanguageChosenForIt() {
        val system = AppLanguage.system
        val others = AppLanguage.others()
        assertTrue("a language of the app that the emulator does not use", others.isNotEmpty())
        val systemWords = AppLanguage.words(system)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(UI_WAIT_MS) { compose.onAllNodesWithTag("home_state").fetchSemanticsNodes().isNotEmpty() }
        homeSpeaks(systemWords)
        for (language in others) {
            val words = AppLanguage.words(language)
            assertNotEquals(
                "the home screen reads differently in $language, so the check below proves something",
                systemWords.getString(R.string.home_monitoring_off),
                words.getString(R.string.home_monitoring_off),
            )
            AppLanguage.use(language)
            homeSpeaks(words)
            assertEquals("the phone keeps its language", system, AppLanguage.system)

            AppLanguage.reset()
            homeSpeaks(systemWords)
        }
    }

    /**
     * F40, F38, review of the public texts: the set-up's words on the devices in the home network
     * name every way the app asks them, in each language with the names of the buttons as the app
     * shows them: "Set up camera" opening, "Search again", and "Search for the camera again" on the
     * page of a camera.
     */
    @Test
    fun theSetUpNamesEveryButtonThatStartsTheCameraSearch() {
        for (language in AppLanguage.all) {
            val words = AppLanguage.words(Locale.forLanguageTag(language))
            val detail = words.getString(R.string.setup_network_detail)
            for (button in listOf(R.string.camera_title_new, R.string.action_search_again, R.string.camera_research_title)) {
                val name = words.getString(button)
                assertTrue("$language: \"$detail\" names \"$name\"", name in detail)
            }
        }
    }

    /** The open home screen, and the channels in Android's settings, use [words]. */
    private fun homeSpeaks(words: Resources) {
        compose.waitUntil(UI_WAIT_MS) {
            runCatching {
                compose.onNodeWithTag("home_state").assertTextEquals(words.getString(R.string.home_monitoring_off))
            }.isSuccess
        }
        compose.onNodeWithTag("home_settings").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(words.getString(R.string.action_settings))),
        )
        val alarmChannel = words.getString(R.string.channel_alarm)
        compose.waitUntil(UI_WAIT_MS) { AppLanguage.channelName(NotificationChannels.ALARM) == alarmChannel }
        assertEquals(words.getString(R.string.channel_resumed), AppLanguage.channelName(NotificationChannels.RESUMED))
    }

    private fun clear() {
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        instrumentation.runOnMainSync {
            MonitorMode.alarmSounding = false
            MonitorMode.testAlarmSounding = false
            MonitorMode.state = WatchdogState.OFF
        }
    }

    private companion object {
        const val UI_WAIT_MS = 10_000L
        val READY = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = false,
            batteryPercent = 90,
            charging = true,
            localNetworkAllowed = true,
            notificationsAllowed = true,
        )
    }
}
