package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.device.BatteryNow
import io.github.sanieldous.napreceiver.ui.HomeChipWarning
import io.github.sanieldous.napreceiver.ui.HomeScreen
import io.github.sanieldous.napreceiver.ui.HomeStateTone
import io.github.sanieldous.napreceiver.ui.MonitorUi
import io.github.sanieldous.napreceiver.ui.NapTheme
import io.github.sanieldous.napreceiver.ui.StateTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Issue #114, home screen A, on single screens with made-up values: the state card in every kind
 * of state, the chips, two columns in landscape, a large font on a small phone, and the alarm.
 * The tests save what they see as pictures with the results (see [save]).
 */
@RunWith(AndroidJUnit4::class)
class HomeLayoutUiTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createComposeRule()

    /** Each kind of state has its tone, its symbol and its words, and a picture says why it is missing. */
    @Test
    fun eachStateHasItsCardSymbolAndWords() {
        var ui by mutableStateOf(MonitorUi())
        screen(PHONE_WIDTH_DP, PHONE_HEIGHT_DP) { ui }
        val cause = context.getString(R.string.cause_no_data)
        val cases = listOf(
            Case("off", MonitorUi(), StateTone.OFF, R.string.home_icon_off, context.getString(R.string.home_monitoring_off), R.string.home_no_picture_off),
            Case(
                "connecting",
                MonitorUi(
                    state = WatchdogState.INTERRUPTED,
                    starting = true,
                    stateText = context.getString(R.string.watchdog_connecting_cause, cause),
                    battery = BatteryNow(64, onCharger = false),
                ),
                StateTone.CALM,
                R.string.home_icon_connecting,
                context.getString(R.string.watchdog_connecting),
                R.string.home_no_picture_yet,
            ),
            Case("connected", connected, StateTone.CALM, R.string.home_icon_connected, context.getString(R.string.watchdog_connected), null),
            Case(
                "muted",
                connected.copy(silent = true, hearingInState = true, stateText = context.getString(R.string.watchdog_connected_muted)),
                StateTone.WARNING,
                R.string.home_icon_not_heard,
                context.getString(R.string.watchdog_connected_muted),
                null,
            ),
            Case(
                "interrupted",
                MonitorUi(
                    state = WatchdogState.INTERRUPTED,
                    stateText = context.getString(R.string.watchdog_interrupted, cause),
                    battery = BatteryNow(64, onCharger = false),
                ),
                StateTone.WARNING,
                R.string.home_icon_interrupted,
                context.getString(R.string.watchdog_interrupted, cause),
                R.string.home_no_picture_lost,
            ),
            Case("alarm", alarm, StateTone.WARNING, R.string.home_icon_alarm, context.getString(R.string.watchdog_alarm, cause), R.string.home_no_picture_lost),
        )
        for (case in cases) {
            compose.runOnIdle { ui = case.ui }
            compose.onNodeWithTag("home_state").assertTextEquals(case.state)
            // On a phone of usual size the state breaks between words, never inside one.
            assertBreaksBetweenWords(case.state, compose.onNodeWithTag("home_state").fetchSemanticsNode())
            compose.onNodeWithTag("home_state_tone").assert(SemanticsMatcher.expectValue(HomeStateTone, case.tone))
            compose.onNodeWithTag("home_state_icon", useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(case.symbol))))
                // The state beside it says the same in words: TalkBack does not read it twice.
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
            if (case.noPicture == null) {
                assertTrue(case.name, compose.onAllNodesWithTag("home_no_picture").fetchSemanticsNodes().isEmpty())
            } else {
                compose.onNode(hasText(context.getString(case.noPicture))).assertExists()
            }
            // The level only while sound arrives, and no live region on it.
            val level = compose.onAllNodesWithTag("home_level_bar").fetchSemanticsNodes()
            assertEquals(case.name, case.ui.state == WatchdogState.CONNECTED, level.isNotEmpty())
            level.forEach { assertTrue(it.config.getOrNull(SemanticsProperties.LiveRegion) == null) }
            save("portrait-${case.name}")
        }
    }

    /**
     * The battery of this phone and the quiet time stand as chips while monitoring runs, in the
     * words of the notification; the quiet time only while sound data arrive. A low battery off
     * the charger has the warning look.
     */
    @Test
    fun theChipsSayBatteryAndQuietTimeInTheWordsOfTheNotification() {
        var ui by mutableStateOf(connected)
        screen(PHONE_WIDTH_DP, PHONE_HEIGHT_DP) { ui }
        compose.onNodeWithTag("home_chip_battery").assertTextEquals(context.getString(R.string.notification_battery, 64))
            .assert(SemanticsMatcher.expectValue(HomeChipWarning, false))
        compose.onNodeWithTag("home_chip_quiet").assertTextEquals(context.getString(R.string.silence_hint_short, 3))

        // On the charger.
        compose.runOnIdle { ui = connected.copy(battery = BatteryNow(64, onCharger = true)) }
        val plain = context.getString(R.string.notification_battery, 64)
        compose.onNodeWithTag("home_chip_battery").assertTextEquals(context.getString(R.string.home_chip_battery_charging, plain))

        // Below the limit of the battery warning (15 %), off the charger: a warning.
        compose.runOnIdle { ui = connected.copy(battery = BatteryNow(12, onCharger = false)) }
        val low = context.getString(R.string.notification_battery, 12)
        compose.onNodeWithTag("home_chip_battery")
            .assertTextEquals(context.getString(R.string.home_chip_battery_not_charging, low))
            .assert(SemanticsMatcher.expectValue(HomeChipWarning, true))
        save("portrait-battery-low")

        // During an outage there is no sound to count: the battery stays, the quiet time goes.
        compose.runOnIdle {
            ui = MonitorUi(
                state = WatchdogState.INTERRUPTED,
                stateText = context.getString(R.string.watchdog_interrupted, "x"),
                battery = BatteryNow(64, onCharger = false),
                quietMinutes = 3,
            )
        }
        compose.onNodeWithTag("home_chip_battery").assertExists()
        assertTrue(compose.onAllNodesWithTag("home_chip_quiet").fetchSemanticsNodes().isEmpty())

        // Right after a sound there is no quiet time to say.
        compose.runOnIdle { ui = connected.copy(quietMinutes = 0) }
        assertTrue(compose.onAllNodesWithTag("home_chip_quiet").fetchSemanticsNodes().isEmpty())

        // Monitoring off: no chips at all.
        compose.runOnIdle { ui = MonitorUi(battery = BatteryNow(64, onCharger = false), quietMinutes = 3) }
        assertTrue(compose.onAllNodesWithTag("home_chip_battery").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_chip_quiet").fetchSemanticsNodes().isEmpty())
    }

    /**
     * A phone in landscape: the picture on the left, card, chips and buttons on the right, all in
     * view without scrolling. During an alarm the button to acknowledge stands above the others,
     * uncovered.
     */
    @Test
    fun inLandscapeThePictureStandsLeftOfTheCardWithoutScrolling() {
        var ui by mutableStateOf(connected)
        screen(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP) { ui }
        val picture = bounds("video")
        val card = bounds("home_state_tone")
        assertTrue("the picture $picture left of the card $card", picture.right <= card.left)
        assertTrue("the picture fills its column: $picture", picture.width > card.width * 0.8f)
        val screen = bounds(SCREEN_TAG)
        for (tag in listOf("home_state", "home_chip_battery", "home_chip_quiet", "home_mute", "home_stop")) {
            val part = bounds(tag)
            assertTrue("$tag on the screen: $part in $screen", part.top >= screen.top && part.bottom <= screen.bottom + 1f)
        }
        assertNoScroll()
        save("landscape-connected")

        compose.runOnIdle { ui = alarm }
        assertAcknowledgeAboveTheButtons()
        save("landscape-alarm")
    }

    /** During an alarm the button to acknowledge stands above mute and stop, and covers nothing. */
    @Test
    fun duringAnAlarmTheAcknowledgeStandsAboveTheButtons() {
        screen(PHONE_WIDTH_DP, PHONE_HEIGHT_DP) { alarm }
        assertAcknowledgeAboveTheButtons()
        val card = bounds("home_state_tone")
        assertTrue("the card is not covered", card.bottom <= bounds("home_acknowledge").top)
    }

    /**
     * O11 in German, whose words are longer: with twice the font size on a phone 320 dp wide and
     * 640 dp high, during an alarm, nothing is cut off, no word of a button is divided, and the
     * buttons stay on the phone, the one to acknowledge above the others.
     */
    @Test
    fun aLargeFontOnASmallPhoneKeepsTheButtonsWholeAndInReach() {
        val german = Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) }
        val germanResources = context.createConfigurationContext(german).resources
        screen(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, fontScale = 2f, locale = german to germanResources) {
            alarm.copy(stateText = germanResources.getString(R.string.watchdog_alarm, germanResources.getString(R.string.cause_no_data)))
        }
        save("portrait-large-font-alarm")
        assertAcknowledgeAboveTheButtons()
        compose.onNodeWithTag("home_state").assertIsDisplayed()
        val screen = bounds(SCREEN_TAG)
        // Every text on the screen is drawn whole within its place.
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertTrue(texts.size > 3)
        texts.forEach { node ->
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("")
            val layout = layout(node)
            for (line in 0 until layout.lineCount) {
                assertTrue("\"$text\" is not cut off", !layout.isLineEllipsized(line))
                // The drawn characters of the line, without the space where it wraps. Only their
                // width: where a centred text is placed is not what its reported layout says.
                val first = layout.getLineStart(line)
                val last = layout.getLineEnd(line, visibleEnd = true) - 1
                if (last < first) continue
                val left = layout.getBoundingBox(first).left
                val right = layout.getBoundingBox(last).right
                assertTrue("line $line of \"$text\" fits: $left to $right in ${layout.size}", right - left <= layout.size.width + 1f)
            }
            assertTrue("\"$text\" is drawn whole", layout.getLineBottom(layout.lineCount - 1) <= layout.size.height + 1f)
            val bounds = node.boundsInRoot
            assertTrue("\"$text\" stays on the phone: $bounds", bounds.left >= screen.left - 1f && bounds.right <= screen.right + 1f)
        }
        // The words on the buttons wrap between words, never inside one.
        for (label in listOf(R.string.action_acknowledge, R.string.action_mute, R.string.action_stop)) {
            val words = germanResources.getString(label)
            assertBreaksBetweenWords(words, compose.onNode(hasText(words), useUnmergedTree = true).fetchSemanticsNode())
        }
        for (tag in listOf("home_acknowledge", "home_mute", "home_stop")) {
            val button = bounds(tag)
            assertTrue("$tag stays on the phone: $button", button.left >= screen.left - 1f && button.right <= screen.right + 1f)
        }
    }

    private fun assertBreaksBetweenWords(words: String, node: SemanticsNode) {
        val layout = layout(node)
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            assertTrue("\"$words\" breaks between words", words[end - 1] == ' ' || words.getOrNull(end) == ' ')
        }
    }

    private fun assertAcknowledgeAboveTheButtons() {
        val screen = bounds(SCREEN_TAG)
        val acknowledge = bounds("home_acknowledge")
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
        for (tag in listOf("home_mute", "home_stop")) {
            val button = bounds(tag)
            assertTrue("acknowledge $acknowledge above $tag $button", acknowledge.bottom <= button.top)
            assertTrue("$tag on the screen: $button", button.bottom <= screen.bottom + 1f)
        }
        assertTrue("acknowledge on the screen", acknowledge.top >= screen.top)
    }

    /** The content of the home screen fits: nothing to scroll. */
    private fun assertNoScroll() {
        val range = compose.onNodeWithTag("home_content").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals("nothing to scroll", 0f, range.maxValue(), 0.5f)
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    /**
     * The home screen alone, [widthDp] by [heightDp], at a density that fits it on the emulator,
     * which stands upright. The bars of that emulator are not those of a phone of this size: the
     * screen gets no room for them.
     */
    private fun screen(
        widthDp: Int,
        heightDp: Int,
        fontScale: Float = 1f,
        locale: Pair<Configuration, Resources>? = null,
        ui: () -> MonitorUi,
    ) {
        val metrics = context.resources.displayMetrics
        val density = minOf(metrics.density, metrics.widthPixels / widthDp.toFloat(), metrics.heightPixels * FIT / heightDp)
        compose.setContent {
            val base = LocalContext.current
            val localized = remember(base) {
                locale?.let { (_, resources) ->
                    object : ContextWrapper(base) {
                        override fun getResources(): Resources = resources
                    }
                } ?: base
            }
            CompositionLocalProvider(
                LocalDensity provides Density(density, fontScale),
                LocalContext provides localized,
                LocalConfiguration provides (locale?.first ?: LocalConfiguration.current),
                LocalResources provides (locale?.second ?: LocalResources.current),
            ) {
                Box(
                    Modifier
                        .size(widthDp.dp, heightDp.dp)
                        .consumeWindowInsets(WindowInsets.safeDrawing)
                        .testTag(SCREEN_TAG),
                ) {
                    NapTheme { home(ui()) }
                }
            }
        }
    }

    @Composable
    private fun home(ui: MonitorUi) {
        HomeScreen(
            controller = null,
            camera = camera,
            cameraLoaded = true,
            credentialsLost = false,
            ui = ui,
            keepScreenOn = false,
            onStart = { },
            onStop = { },
            onAcknowledge = { },
            onDismissNotice = { },
            onDismissEnded = { },
            onOpenCamera = { },
            onOpenSettings = { },
        )
    }

    /**
     * Saves what the screen shows as a PNG where the test runner collects extra output; Gradle
     * copies it next to the results, and the pipeline keeps it with them. The owner sees the
     * states there without a phone. Nothing fails if that is not possible.
     */
    private fun save(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        runCatching {
            val image = compose.onNodeWithTag(SCREEN_TAG).captureToImage().asAndroidBitmap()
            val file = File(dir, "home-$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        }.onFailure { Log.w("HomeLayoutUiTest", "picture $name not saved: ${it.javaClass.simpleName}") }
    }

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    private class Case(
        val name: String,
        val ui: MonitorUi,
        val tone: StateTone,
        val symbol: Int,
        val state: String,
        val noPicture: Int?,
    )

    /** Connected and heard, as the service writes it, with the battery and three quiet minutes. */
    private val connected = MonitorUi(
        state = WatchdogState.CONNECTED,
        stateText = context.getString(R.string.watchdog_connected),
        levelDbfs = -45,
        battery = BatteryNow(64, onCharger = false),
        quietMinutes = 3,
    )

    /** An alarm while monitoring runs, its sound playing. */
    private val alarm = MonitorUi(
        state = WatchdogState.ALARM,
        stateText = context.getString(R.string.watchdog_alarm, context.getString(R.string.cause_no_data)),
        alarm = true,
        alarmSounding = true,
        battery = BatteryNow(64, onCharger = false),
    )

    private val camera = Camera(
        id = "home-layout-test",
        settings = CameraSettings(name = "Nursery", mainUrl = "rtsp://192.0.2.10:554/stream1"),
        // The credentials of the test camera of `e2e/start-camera.sh`, at a documentation address.
        credentials = Credentials("tester", "secret"),
    )

    private companion object {
        const val SCREEN_TAG = "test_screen"
        const val PHONE_WIDTH_DP = 411
        const val PHONE_HEIGHT_DP = 891
        const val LANDSCAPE_WIDTH_DP = 915
        const val LANDSCAPE_HEIGHT_DP = 412
        const val SMALL_WIDTH_DP = 320
        const val SMALL_HEIGHT_DP = 640

        /** The share of the emulator's height the screen may take: the window is a little smaller. */
        const val FIT = 0.85f
        const val PNG_QUALITY = 100
    }
}
