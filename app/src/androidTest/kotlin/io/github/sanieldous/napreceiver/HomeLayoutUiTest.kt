package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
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
import io.github.sanieldous.napreceiver.ui.LocalHomeInsets
import io.github.sanieldous.napreceiver.ui.MonitorUi
import io.github.sanieldous.napreceiver.ui.NapColors
import io.github.sanieldous.napreceiver.ui.NapTheme
import io.github.sanieldous.napreceiver.ui.StateTone
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #114, home screen A, on single screens with made-up values: the state card in every kind
 * of state, the chips, two columns in landscape, small windows, a large font on a small phone, and
 * the alarm. The screens get the bars of a phone of their size through [LocalHomeInsets]. The tests
 * save what they see as pictures with the results (see [save]).
 */
@RunWith(AndroidJUnit4::class)
class HomeLayoutUiTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createComposeRule()

    /** Pixels per dp of the screen under test. */
    private var density = 1f

    private var acknowledged = 0
    private var noticesDismissed = 0

    /** Each kind of state has its tone, its symbol and its words, and a picture says why it is missing. */
    @Test
    fun eachStateHasItsCardSymbolAndWords() {
        var ui by mutableStateOf(MonitorUi())
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { ui }
        val cause = context.getString(R.string.cause_no_data)
        val cases = listOf(
            Case("off", MonitorUi(), StateTone.OFF, R.string.home_icon_off, context.getString(R.string.home_monitoring_off), R.string.home_no_picture_off),
            Case(
                "connecting",
                MonitorUi(
                    state = WatchdogState.INTERRUPTED,
                    starting = true,
                    stateText = context.getString(R.string.watchdog_connecting),
                    stateCause = cause,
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
                    stateText = context.getString(R.string.card_interrupted),
                    stateCause = cause,
                    battery = BatteryNow(64, onCharger = false),
                ),
                StateTone.WARNING,
                R.string.home_icon_interrupted,
                context.getString(R.string.card_interrupted),
                R.string.home_no_picture_lost,
            ),
            Case("alarm", alarm, StateTone.WARNING, R.string.home_icon_alarm, context.getString(R.string.card_alarm), R.string.home_no_picture_lost),
        )
        for (case in cases) {
            compose.runOnIdle { ui = case.ui }
            compose.onNodeWithTag("home_state").assertTextEquals(case.state)
            // Section 8.1: the state alone is the headline; a cause stands below it, of every state.
            if (case.ui.stateCause.isEmpty()) {
                assertTrue(case.name, compose.onAllNodesWithTag("home_state_detail").fetchSemanticsNodes().isEmpty())
            } else {
                compose.onNodeWithTag("home_state_detail").assertTextEquals(case.ui.stateCause)
            }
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
            // With a player, as in the app: mute can be tapped while monitoring runs.
            if (case.ui.running) compose.onNodeWithTag("home_mute").assertIsEnabled()
            save("portrait-${case.name}")
        }
    }

    /**
     * N4a, #128: the causes that say the app's own rule stopped the way to the camera are long. The
     * short one stands in full below the state, the long text of a failed start in full in the notice.
     */
    @Test
    fun theCausesOfTheWayToTheCameraStandInFull() {
        var ui by mutableStateOf(MonitorUi())
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { ui }
        val interrupted = context.getString(R.string.card_interrupted)
        val noWifi = context.getString(R.string.cause_network_lost)
        compose.runOnIdle {
            ui = MonitorUi(
                state = WatchdogState.INTERRUPTED,
                stateText = interrupted,
                stateCause = noWifi,
                battery = BatteryNow(64, onCharger = false),
            )
        }
        // The state alone is the headline; the cause stands whole on the smaller line below it.
        compose.onNodeWithTag("home_state").assertTextEquals(interrupted)
        compose.onNodeWithTag("home_state_detail").assertTextEquals(noWifi)
        assertFalse(layout(compose.onNodeWithTag("home_state_detail").fetchSemanticsNode()).hasVisualOverflow)
        save("portrait-interrupted-no-wifi")

        val failed = context.getString(R.string.notice_start_failed_title) + ": " +
            context.getString(R.string.cause_connect_timeout_vpn_long)
        compose.runOnIdle { ui = MonitorUi(notice = failed, noticeStartFailed = true) }
        compose.onNodeWithTag("home_notice").performScrollTo().assertTextEquals(failed)
        assertFalse(layout(compose.onNodeWithTag("home_notice").fetchSemanticsNode()).hasVisualOverflow)
        compose.onNodeWithTag("home_notice_dismiss").performScrollTo()
        save("portrait-start-failed-vpn")
    }

    /** The light theme, which follows the phone: the same roles, so the same looks in its colours. */
    @Test
    fun theLightThemeKeepsTheLooksOfEachState() {
        var ui by mutableStateOf(connected)
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP, light = true)) { ui }
        compose.onNodeWithTag("home_state_tone").assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.CALM))
        save("light-connected")
        compose.runOnIdle { ui = alarm }
        compose.onNodeWithTag("home_state_tone").assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.WARNING))
        assertAlarmInReach()
        save("light-alarm")
    }

    /**
     * The battery of this phone and the quiet time stand as chips while monitoring runs, in the
     * words of the notification; the quiet time only while sound data arrive. A low battery off
     * the charger has the warning look.
     */
    @Test
    fun theChipsSayBatteryAndQuietTimeInTheWordsOfTheNotification() {
        var ui by mutableStateOf(connected)
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { ui }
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
                stateText = context.getString(R.string.card_interrupted),
                stateCause = "x",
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
     * A phone in landscape with its bars: the status bar and the gesture bar, the buttons of
     * Android at the side, or a cutout at the side. The picture stands on the left, card, chips and
     * buttons on the right, all in view without scrolling, above the gesture bar.
     */
    @Test
    fun inLandscapeThePictureStandsLeftOfTheCardWithoutScrolling() {
        screen(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, insets = landscapePhones.first().insets)) { connected }
        for (phone in landscapePhones) {
            show(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, insets = phone.insets))
            val picture = bounds("video")
            val card = bounds("home_state_tone")
            assertTrue("${phone.name}: the picture $picture left of the card $card", picture.right <= card.left)
            assertTrue("${phone.name}: the picture fills its column: $picture", picture.width > card.width * 0.8f)
            val screen = bounds(SCREEN_TAG)
            val above = screen.bottom - phone.bottomDp * density
            for (tag in listOf("home_state", "home_chip_battery", "home_chip_quiet", "home_mute", "home_stop", "video")) {
                val part = bounds(tag)
                assertTrue("${phone.name}: $tag on the screen, above the bar: $part in $screen", part.top >= screen.top && part.bottom <= above + 1f)
            }
            assertNoScroll(phone.name)
            save("landscape-connected-${phone.name}")
        }
    }

    /** During an alarm in landscape, with bars: "acknowledge alarm" in view above the gesture bar. */
    @Test
    fun inLandscapeTheAlarmIsAcknowledgedAboveTheGestureBar() {
        val phone = landscapePhones.first()
        screen(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, insets = phone.insets)) { alarm }
        assertAlarmInReach(bottomDp = phone.bottomDp, stateWhole = true)
        save("landscape-alarm")
    }

    /** Upright with the bars of a phone: the buttons end above the gesture bar. */
    @Test
    fun theButtonsEndAboveTheGestureBar() {
        var ui by mutableStateOf(connected)
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP, insets = WindowInsets(top = STATUS_BAR_DP.dp, bottom = NAVIGATION_BAR_DP.dp))) { ui }
        val above = bounds(SCREEN_TAG).bottom - NAVIGATION_BAR_DP * density
        for (tag in listOf("home_mute", "home_stop")) {
            assertTrue("$tag above the bar", bounds(tag).bottom <= above + 1f)
        }
        compose.runOnIdle { ui = alarm }
        assertAlarmInReach(bottomDp = NAVIGATION_BAR_DP, stateWhole = true)
        save("portrait-alarm-bars")
    }

    /** During an alarm the button to acknowledge stands above mute and stop, and covers nothing. */
    @Test
    fun duringAnAlarmTheAcknowledgeStandsAboveTheButtons() {
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { alarm }
        val acknowledge = bounds("home_acknowledge")
        for (tag in listOf("home_mute", "home_stop")) {
            assertTrue("acknowledge above $tag", acknowledge.bottom <= bounds(tag).top)
        }
        assertAlarmInReach(stateWhole = true)
        val card = bounds("home_state_tone")
        assertTrue("the card is not covered", card.bottom <= bounds("home_acknowledge").top)
    }

    /**
     * Review of PR 119: in every window, down to the smallest of split screen, "acknowledge alarm"
     * is in view whole and can be tapped, and the state stands above it where there is room. Where
     * mute and stop would take too much of the window, they scroll with the rest.
     */
    @Test
    fun inEveryWindowTheAlarmCanBeAcknowledged() {
        var words by mutableStateOf(context.resources)
        fun look(window: Window) = Look(window.widthDp, window.heightDp, window.fontScale, window.locale)
        screen(look(smallWindows.first())) {
            alarm.copy(stateText = words.getString(R.string.card_alarm), stateCause = words.getString(R.string.cause_no_data))
        }
        for (window in smallWindows) {
            compose.runOnIdle { words = resources(window.locale) }
            show(look(window))
            save("small-${window.name}")
            // The words on the button wrap between words, never inside one, however small.
            val label = words.getString(R.string.action_acknowledge)
            assertBreaksBetweenWords(label, acknowledgeLabel(label))
            assertAlarmInReach(stateWhole = window.state == StateRoom.WHOLE, stateStart = window.state == StateRoom.START, what = window.name)
        }
    }

    /**
     * Review of PR 119: the first tap on "acknowledge alarm" acknowledges, also while the content
     * still glides after a flick. A scrolling area takes the first tap during a fling for itself, to
     * stop it; the buttons that stay at the bottom must not belong to it.
     */
    @Test
    fun aTapOnTheAcknowledgeWhileTheContentGlidesAcknowledges() {
        // Enough below the state to glide a while: the hint on the media volume and a notice.
        screen(Look(FLING_WIDTH_DP, FLING_HEIGHT_DP)) {
            alarm.copy(volumeZero = true, notice = context.getString(R.string.notice_back_text, "42 s"))
        }
        val screen = bounds(SCREEN_TAG)
        val top = bounds("home_top_bar").bottom
        // The surface of the buttons takes every touch: the flick starts above it.
        val buttons = bounds("home_bottom_actions")
        val range = scrolled().second
        assertTrue("there is room to glide: $range", range > 0f)
        compose.mainClock.autoAdvance = false
        try {
            // A quick flick upwards on the content, between the top bar and the buttons.
            compose.onRoot().performTouchInput {
                swipe(
                    start = Offset(screen.center.x, buttons.top - 4f),
                    end = Offset(screen.center.x, top + 4f),
                    durationMillis = FLICK_MS,
                )
            }
            compose.mainClock.advanceTimeBy(FRAME_MS)
            val first = scrolled().first
            compose.mainClock.advanceTimeBy(FRAME_MS)
            val second = scrolled().first
            assertTrue("the content still glides: $first, then $second of $range", second != first && second < range)
            val before = acknowledged
            compose.onNodeWithTag("home_acknowledge").performClick()
            compose.mainClock.advanceTimeBy(FRAME_MS)
            assertEquals("the first tap acknowledges", before + 1, acknowledged)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    /** How far the content is scrolled, and how far it can be. */
    private fun scrolled(): Pair<Float, Float> {
        val range = compose.onNodeWithTag("home_content").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        return range.value() to range.maxValue()
    }

    /**
     * Review of PR 119: a tap on mute never moves mute and stop from under the thumb, also in a
     * window where they only just stay at the bottom and the hint "muted" appears under the state.
     */
    @Test
    fun muteLeavesTheButtonsWhereTheyAre() {
        var ui by mutableStateOf(connected)
        screen(Look(MEDIUM_WIDTH_DP, THRESHOLD_HEIGHT_DP)) { ui }
        val mute = unclipped("home_mute")
        val stop = unclipped("home_stop")
        assertTrue("mute and stop stay at the bottom: $mute", mute.bottom <= bounds(SCREEN_TAG).bottom + 1f && mute.top >= bounds("home_top_bar").bottom)
        // What the service says after the tap.
        compose.runOnIdle { ui = connected.copy(silent = true, hearingInState = true, stateText = context.getString(R.string.watchdog_connected_muted)) }
        compose.onNodeWithTag("home_muted_hint").assertExists()
        assertEquals("mute stays", mute, unclipped("home_mute"))
        assertEquals("stop stays", stop, unclipped("home_stop"))
        compose.runOnIdle { ui = connected }
        assertEquals("mute stays after unmuting", mute, unclipped("home_mute"))
    }

    /**
     * Review of PR 119: an alarm neither moves mute and stop nor leaves them where "acknowledge
     * alarm" stood once it is acknowledged; a second tap of a half-asleep thumb hits nothing.
     * German at twice the font size, whose button to acknowledge has two lines: in a window where
     * mute and stop scroll with the content (seen at its end) and in one where they stay.
     */
    @Test
    fun acknowledgingLeavesMuteAndStopWhereTheyWere() {
        val words = resources(Locale.GERMAN)
        val base = connected.copy(stateText = words.getString(R.string.watchdog_connected))
        var ui by mutableStateOf(base)
        fun look(heightDp: Int) = Look(MEDIUM_WIDTH_DP, heightDp, fontScale = 2f, locale = Locale.GERMAN)
        screen(look(BAND_HEIGHTS_DP.first())) { ui }
        for (height in BAND_HEIGHTS_DP) {
            compose.runOnIdle { ui = base }
            show(look(height))
            scrollBy(FAR)
            val buttons = listOf("home_mute", "home_stop")
            val before = buttons.map { unclipped(it) }
            // The test alarm shows the same button as an alarm, and leaves the rest as it is.
            compose.runOnIdle { ui = base.copy(testAlarmSounding = true) }
            val acknowledge = unclipped("home_acknowledge")
            assertEquals("$height: mute and stop stay during the alarm", before, buttons.map { unclipped(it) })
            before.forEach { assertTrue("$height: $it not under $acknowledge", !it.overlaps(acknowledge)) }
            save("acknowledge-$height")
            compose.runOnIdle { ui = base }
            assertEquals("$height: mute and stop stay after acknowledging", before, buttons.map { unclipped(it) })
            assertTrue("$height: the acknowledge is gone", compose.onAllNodesWithTag("home_acknowledge").fetchSemanticsNodes().isEmpty())
        }
    }

    /**
     * Review of PR 119: a tap on the empty room of the buttons at the bottom (their margin, the gap
     * between them) does nothing, also where a button of the content has scrolled behind it.
     */
    @Test
    fun aTapBesideTheButtonsReachesNothingBehindThem() {
        screen(Look(TAP_WIDTH_DP, TAP_HEIGHT_DP, insets = WindowInsets(bottom = STATUS_BAR_DP.dp))) {
            connected.copy(volumeZero = true, notice = context.getString(R.string.notice_back_text, "42 s"))
        }
        val shield = bounds("home_bottom_actions")
        // In the margin above mute and stop.
        val target = Offset(unclipped("home_notice_dismiss").center.x, shield.top + MARGIN_TAP_DP * density)
        assertTrue("the margin is free of buttons", bounds("home_mute").top > target.y)
        scrollUntilBehind("home_notice_dismiss", target)
        compose.onRoot().performTouchInput { click(target) }
        compose.waitForIdle()
        assertEquals("the hidden button is not hit", 0, noticesDismissed)

        // Where it is in view, the same tap reaches it.
        val inView = Offset(target.x, shield.top - FREE_TAP_DP * density)
        scrollUntilBehind("home_notice_dismiss", inView)
        compose.onRoot().performTouchInput { click(inView) }
        compose.waitForIdle()
        assertEquals("the button in view is hit", 1, noticesDismissed)
    }

    /**
     * Review of PR 119: the line TalkBack announces stays the same node when the symbol moves from
     * above the state to beside it, so that the change is announced (German at 360 dp, the change
     * back to the foreground stream).
     */
    @Test
    fun theStateStaysOneLineWhenItsSymbolMoves() {
        val words = resources(Locale.GERMAN)
        var ui by mutableStateOf(MonitorUi(state = WatchdogState.CONNECTING, stateText = words.getString(R.string.watchdog_switching_foreground)))
        screen(Look(MEDIUM_WIDTH_DP, PHONE_HEIGHT_DP, locale = Locale.GERMAN)) { ui }
        val before = compose.onNodeWithTag("home_state").fetchSemanticsNode()
        assertTrue("the symbol above the long word", bounds("home_state_icon", unmerged = true).bottom <= before.boundsInRoot.top)

        compose.runOnIdle { ui = connected.copy(stateText = words.getString(R.string.watchdog_connected)) }
        val after = compose.onNodeWithTag("home_state").fetchSemanticsNode()
        assertTrue("the symbol beside the short words", bounds("home_state_icon", unmerged = true).right <= after.boundsInRoot.left)
        assertEquals("the same line", before.id, after.id)
    }

    /**
     * O11 in German, whose words are longer: with twice the font size on a phone 320 dp wide and
     * 640 dp high, during an alarm, nothing is cut off, no word of a button is divided, and the
     * buttons stay on the phone, the one to acknowledge in view.
     */
    @Test
    fun aLargeFontOnASmallPhoneKeepsTheButtonsWholeAndInReach() {
        val germanResources = resources(Locale.GERMAN)
        screen(Look(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, fontScale = 2f, locale = Locale.GERMAN)) {
            alarm.copy(stateText = germanResources.getString(R.string.card_alarm), stateCause = germanResources.getString(R.string.cause_no_data))
        }
        save("portrait-large-font-alarm")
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
        val acknowledgeWords = germanResources.getString(R.string.action_acknowledge)
        assertBreaksBetweenWords(acknowledgeWords, acknowledgeLabel(acknowledgeWords))
        for (label in listOf(R.string.action_mute, R.string.action_stop)) {
            val words = germanResources.getString(label)
            assertBreaksBetweenWords(words, compose.onNode(hasText(words), useUnmergedTree = true).fetchSemanticsNode())
        }
        for (tag in listOf("home_acknowledge", "home_mute", "home_stop")) {
            val button = bounds(tag)
            assertTrue("$tag stays on the phone: $button", button.left >= screen.left - 1f && button.right <= screen.right + 1f)
        }
        assertAlarmInReach(stateStart = true)
    }

    /**
     * The words of the shown "acknowledge alarm". The screen also measures the button while no
     * alarm sounds; that copy is never placed and hidden from TalkBack, but the unmerged tree of
     * the tests still lists its words.
     */
    private fun acknowledgeLabel(words: String): SemanticsNode =
        compose.onNode(hasText(words) and hasAnyAncestor(hasTestTag("home_acknowledge")), useUnmergedTree = true).fetchSemanticsNode()

    private fun assertBreaksBetweenWords(words: String, node: SemanticsNode) {
        val layout = layout(node)
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            assertTrue("\"$words\" breaks between words", words[end - 1] == ' ' || words.getOrNull(end) == ' ')
        }
    }

    /**
     * "Acknowledge alarm" stands whole between the top bar and the gesture bar ([bottomDp]) and
     * takes a tap. The state stands above it, whole ([stateWhole]) or with its first line
     * ([stateStart]). Mute and stop stand below it, or follow the content above it and come into
     * view by scrolling, uncovered.
     */
    private fun assertAlarmInReach(bottomDp: Int = 0, stateWhole: Boolean = false, stateStart: Boolean = false, what: String = "") {
        val viewTop = bounds("home_top_bar").bottom
        val viewBottom = bounds(SCREEN_TAG).bottom - bottomDp * density
        // Where it is and how large it is, not only the part that is in view.
        val acknowledge = unclipped("home_acknowledge")
        assertTrue("$what: acknowledge $acknowledge whole between $viewTop and $viewBottom", acknowledge.top >= viewTop - 1f && acknowledge.bottom <= viewBottom + 1f)
        val state = compose.onNodeWithTag("home_state").fetchSemanticsNode()
        val stateBounds = unclipped("home_state")
        if (stateWhole) assertTrue("$what: the state $stateBounds above $acknowledge", stateBounds.top >= viewTop - 1f && stateBounds.bottom <= acknowledge.top + 1f)
        if (stateStart) {
            val firstLine = stateBounds.top + layout(state).getLineBottom(0)
            assertTrue("$what: the first line of the state $stateBounds above $acknowledge", stateBounds.top >= viewTop - 1f && firstLine <= acknowledge.top + 1f)
        }
        val before = acknowledged
        compose.onNodeWithTag("home_acknowledge").performClick()
        compose.runOnIdle { assertEquals("$what: the tap acknowledges", before + 1, acknowledged) }

        val buttons = listOf("home_mute", "home_stop")
        val pinned = buttons.all { unclipped(it).top >= acknowledge.bottom - 1f && unclipped(it).bottom <= viewBottom + 1f }
        if (pinned) return
        // Mute and stop scroll with the content: at its end they stand above the acknowledge,
        // which stays where it is.
        scrollBy(FAR)
        assertEquals("$what: acknowledge stays", acknowledge.top, unclipped("home_acknowledge").top, 1f)
        for (tag in buttons) {
            val end = unclipped(tag)
            assertTrue("$what: $tag $end not behind $acknowledge", end.bottom <= acknowledge.top + 1f)
            // Where the window has room for the whole button above the acknowledge, it can be
            // scrolled there.
            if (end.top < viewTop - 1f && acknowledge.top - viewTop >= end.height) {
                scrollBy(end.top - viewTop)
                val shown = unclipped(tag)
                assertTrue("$what: $tag $shown whole in view", shown.top >= viewTop - 1f && shown.bottom <= acknowledge.top + 1f)
                scrollBy(FAR)
            }
        }
    }

    private fun scrollBy(pixels: Float) {
        compose.onNodeWithTag("home_content").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, pixels) }
        compose.waitForIdle()
    }

    /** Scrolls the content until the middle of [tag] stands at the height of [point]. */
    private fun scrollUntilBehind(tag: String, point: Offset) {
        scrollBy(unclipped(tag).center.y - point.y)
        val now = unclipped(tag)
        assertTrue("$tag $now at $point", now.contains(point))
    }

    /** The content of the home screen fits: nothing to scroll. */
    private fun assertNoScroll(what: String) {
        val range = compose.onNodeWithTag("home_content").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals("$what: nothing to scroll", 0f, range.maxValue(), 0.5f)
    }

    /** Where [tag] is, also out of view, where its bounds in the root are empty. */
    private fun unclipped(tag: String): Rect {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    private fun bounds(tag: String, unmerged: Boolean = false): Rect =
        compose.onNodeWithTag(tag, useUnmergedTree = unmerged).fetchSemanticsNode().boundsInRoot

    /**
     * How the screen under test is shown: [widthDp] by [heightDp], the font [fontScale] times as
     * large, in [locale], keeping clear of [insets], in the light theme if [light].
     */
    private data class Look(
        val widthDp: Int,
        val heightDp: Int,
        val fontScale: Float = 1f,
        val locale: Locale? = null,
        val insets: WindowInsets = WindowInsets(0),
        val light: Boolean = false,
    )

    private var look by mutableStateOf(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP))

    /** The resources of the app in [locale], or as the emulator has them. */
    private fun resources(locale: Locale?): Resources {
        locale ?: return context.resources
        val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(config).resources
    }

    /**
     * The home screen alone, as [first] says, at a density that fits it on the emulator, which
     * stands upright. The bars of that emulator are not those of a phone of this size: the screen
     * keeps clear of the insets of the look instead. Only once per test; [show] changes the look.
     */
    private fun screen(first: Look, ui: () -> MonitorUi) {
        look = first
        density = densityOf(first)
        compose.setContent {
            val now = look
            // A new look starts a new screen, unscrolled, as a new window would.
            key(now) {
                val base = LocalContext.current
                val resources = remember(now.locale) { now.locale?.let { resources(it) } }
                val localized = remember(base, resources) {
                    resources?.let {
                        object : ContextWrapper(base) {
                            override fun getResources(): Resources = it
                        }
                    } ?: base
                }
                CompositionLocalProvider(
                    LocalDensity provides Density(densityOf(now), now.fontScale),
                    LocalContext provides localized,
                    LocalConfiguration provides (resources?.configuration ?: LocalConfiguration.current),
                    LocalResources provides (resources ?: LocalResources.current),
                    LocalHomeInsets provides now.insets,
                ) {
                    Box(
                        Modifier
                            .size(now.widthDp.dp, now.heightDp.dp)
                            .testTag(SCREEN_TAG),
                    ) {
                        if (now.light) NapColors(dark = false) { home(ui()) } else NapTheme { home(ui()) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Shows the screen of [screen] in another [next] look. */
    private fun show(next: Look) {
        compose.runOnIdle {
            look = next
            density = densityOf(next)
        }
        compose.waitForIdle()
    }

    private fun densityOf(look: Look): Float {
        val metrics = context.resources.displayMetrics
        return minOf(metrics.density, metrics.widthPixels / look.widthDp.toFloat(), metrics.heightPixels * FIT / look.heightDp)
    }

    /** The home screen with a player that plays nothing, so that its buttons look as in the app. */
    @Composable
    private fun home(ui: MonitorUi) {
        val base = LocalContext.current
        val player: Player = remember { ExoPlayer.Builder(base).build() }
        DisposableEffect(player) { onDispose { player.release() } }
        HomeScreen(
            controller = player,
            camera = camera,
            cameraLoaded = true,
            credentialsLost = false,
            ui = ui,
            keepScreenOn = false,
            onStart = { },
            onStop = { },
            onAcknowledge = { acknowledged++ },
            onDismissNotice = { noticesDismissed++ },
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

    /** A phone in landscape with its bars; [bottomDp] is the gesture bar. */
    private class Phone(val name: String, val insets: WindowInsets, val bottomDp: Int)

    private val landscapePhones = listOf(
        Phone("gesture-bar", WindowInsets(top = STATUS_BAR_DP.dp, bottom = STATUS_BAR_DP.dp), STATUS_BAR_DP),
        Phone("side-buttons", WindowInsets(top = STATUS_BAR_DP.dp, right = NAVIGATION_BAR_DP.dp), 0),
        Phone("cutout", WindowInsets(left = CUTOUT_DP.dp, top = STATUS_BAR_DP.dp, bottom = STATUS_BAR_DP.dp), STATUS_BAR_DP),
    )

    /** How much of the state has room above "acknowledge alarm" in a window. */
    private enum class StateRoom { WHOLE, START, NONE }

    private class Window(
        val name: String,
        val widthDp: Int,
        val heightDp: Int,
        val fontScale: Float,
        val locale: Locale?,
        val state: StateRoom,
    )

    /**
     * Split screen upright and in landscape, landscape at twice the font and display size, and the
     * smallest windows Android gives an app, at twice the font size.
     */
    private val smallWindows = listOf(
        Window("400x300", 400, 300, 1f, null, StateRoom.WHOLE),
        Window("411x190", 411, 190, 1f, null, StateRoom.NONE),
        Window("300x300", 300, 300, 1f, null, StateRoom.START),
        Window("300x300-font2-de", 300, 300, 2f, Locale.GERMAN, StateRoom.NONE),
        Window("732x330-font2-de", 732, 330, 2f, Locale.GERMAN, StateRoom.START),
        Window("250x220-font2-de", 250, 220, 2f, Locale.GERMAN, StateRoom.NONE),
        Window("200x220-font2-de", 200, 220, 2f, Locale.GERMAN, StateRoom.NONE),
        Window("200x190-font2-de", 200, 190, 2f, Locale.GERMAN, StateRoom.NONE),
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
        stateText = context.getString(R.string.card_alarm),
        stateCause = context.getString(R.string.cause_no_data),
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
        const val MEDIUM_WIDTH_DP = 360

        /**
         * At twice the font size in German, 360 dp wide: mute and stop scroll in the first window
         * and stay at the bottom in the others; in the second only because the two lines of
         * "acknowledge alarm" are counted all the time.
         */
        val BAND_HEIGHTS_DP = listOf(440, 540, 720)

        /** A window in which mute and stop only just stay at the bottom, 340 dp high with the bar. */
        const val THRESHOLD_HEIGHT_DP = 340
        const val LANDSCAPE_WIDTH_DP = 915
        const val LANDSCAPE_HEIGHT_DP = 412
        const val SMALL_WIDTH_DP = 320
        const val SMALL_HEIGHT_DP = 640
        const val TAP_WIDTH_DP = 360
        const val FLING_WIDTH_DP = 360
        const val FLING_HEIGHT_DP = 480
        const val FLICK_MS = 40L
        const val FRAME_MS = 16L
        const val TAP_HEIGHT_DP = 560

        /** The bars of a phone: status bar and gesture bar, the three buttons of Android, a cutout. */
        const val STATUS_BAR_DP = 24
        const val NAVIGATION_BAR_DP = 48
        const val CUTOUT_DP = 32

        /** Where the tests tap: in the margin above the buttons, and just above them. */
        const val MARGIN_TAP_DP = 3
        const val FREE_TAP_DP = 30

        /** Further than any content: scrolls to its end. */
        const val FAR = 100_000f

        /** The share of the emulator's height the screen may take: the window is a little smaller. */
        const val FIT = 0.85f
        const val PNG_QUALITY = 100
    }
}
