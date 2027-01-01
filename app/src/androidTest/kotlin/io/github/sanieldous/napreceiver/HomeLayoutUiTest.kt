package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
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
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.alarm.AlarmToneNote
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.view.Zoom
import io.github.sanieldous.napreceiver.core.view.ZoomSection
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.PictureZoomStore
import io.github.sanieldous.napreceiver.device.BatteryNow
import io.github.sanieldous.napreceiver.playback.alarmToneNoteText
import io.github.sanieldous.napreceiver.ui.Accessibility
import io.github.sanieldous.napreceiver.ui.AlarmToneNotes
import io.github.sanieldous.napreceiver.ui.CameraChoice
import io.github.sanieldous.napreceiver.ui.HomeChipWarning
import io.github.sanieldous.napreceiver.ui.HomeScreen
import io.github.sanieldous.napreceiver.ui.HomeStateTone
import io.github.sanieldous.napreceiver.ui.LocalHomeInsets
import io.github.sanieldous.napreceiver.ui.MIN_PICTURE_SHARE
import io.github.sanieldous.napreceiver.ui.MIN_PLACEHOLDER_SP
import io.github.sanieldous.napreceiver.ui.MonitorUi
import io.github.sanieldous.napreceiver.ui.NapColors
import io.github.sanieldous.napreceiver.ui.NapTheme
import io.github.sanieldous.napreceiver.ui.PictureZoom
import io.github.sanieldous.napreceiver.ui.StateTone
import io.github.sanieldous.napreceiver.ui.nameRowAsBeforeForTests
import java.io.File
import java.util.Locale
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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

    /** F8a: the screen is shown in the small window of picture-in-picture. */
    private var pictureInPicture = false

    /** Issue #250, F1a: the stored cameras the state card offers to choose from; none by default. */
    private var choices by mutableStateOf(emptyList<CameraChoice>())

    /**
     * F8a, issue #242: the small window of picture-in-picture, 240 x 135 dp, at twice the font size
     * in German: the picture fills it and nothing else is there, nothing can be tapped. A calm state
     * has no badge; a state that is not calm has a badge with its short word, whole and inside the
     * window; an alarm has a red border round the window and says "Alarm".
     */
    @Test
    fun theSmallWindowShowsThePictureAndABadgeOnly() {
        pictureInPicture = true
        val words = resources(Locale.GERMAN)
        var ui by mutableStateOf(connected)
        screen(Look(PIP_WIDTH_DP, PIP_HEIGHT_DP, fontScale = 2f, locale = Locale.GERMAN)) { ui }
        val window = bounds(SCREEN_TAG)
        val picture = bounds("home_picture")
        assertEquals("the picture fills the width of the window", window.width, picture.width, PIXEL_SLACK)
        assertEquals("the picture fills the height of the window", window.height, picture.height, PIXEL_SLACK)
        fun nothingButThePicture(case: String) {
            assertEquals("$case: nothing to tap", emptyList<SemanticsNode>(), compose.onAllNodes(hasClickAction()).fetchSemanticsNodes())
            for (tag in NOT_IN_THE_WINDOW) {
                compose.onAllNodesWithTag(tag, useUnmergedTree = true).assertCountEquals(0)
            }
        }
        nothingButThePicture("connected")
        compose.onAllNodesWithTag("home_pip_badge").assertCountEquals(0)
        compose.onAllNodesWithTag("home_pip_alarm").assertCountEquals(0)
        save("pip-connected-font2-de")

        val cases = listOf(
            Triple("muted", connected.copy(silent = true, hearingInState = true, stateText = context.getString(R.string.watchdog_connected_muted)), R.string.home_icon_not_heard),
            Triple("interrupted", interrupted, R.string.home_icon_interrupted),
            Triple(
                "connecting",
                MonitorUi(state = WatchdogState.INTERRUPTED, starting = true, stateText = context.getString(R.string.watchdog_connecting)),
                R.string.home_icon_connecting,
            ),
            Triple("off", MonitorUi(), R.string.home_icon_off),
        )
        for ((name, state, word) in cases) {
            compose.runOnIdle { ui = state }
            compose.onNodeWithTag("home_pip_state", useUnmergedTree = true).assertTextEquals(words.getString(word))
            val badge = bounds("home_pip_badge")
            assertTrue("$name: the badge stands in the window, $badge in $window", badge.left >= window.left && badge.top >= window.top && badge.right <= window.right && badge.bottom <= window.bottom)
            val text = layout(compose.onNodeWithTag("home_pip_state", useUnmergedTree = true).fetchSemanticsNode())
            assertFalse("$name: the word is whole", text.hasVisualOverflow)
            compose.onAllNodesWithTag("home_pip_alarm").assertCountEquals(0)
            nothingButThePicture(name)
            save("pip-$name-font2-de")
        }

        compose.runOnIdle { ui = alarm }
        compose.onNodeWithTag("home_pip_alarm").assertExists()
        compose.onNodeWithTag("home_pip_state", useUnmergedTree = true).assertTextEquals(words.getString(R.string.home_icon_alarm))
        nothingButThePicture("alarm")
        save("pip-alarm-font2-de")
    }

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
            // Issue #280: the sound plays before the first frame; the picture says that none came yet.
            Case(
                "connected, no picture yet",
                connected.copy(pictureAwaited = true),
                StateTone.CALM,
                R.string.home_icon_connected,
                context.getString(R.string.watchdog_connected),
                R.string.home_no_picture_yet,
            ),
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
     * Issue #329: the camera's name and the state read as one. With two cameras and monitoring off
     * the name is a button whose row is 48 dp high to tap (F1a), more than its words; the state
     * follows the words, not that row, as it does where the name cannot be tapped. The row stays
     * 48 dp high and whole inside the card, and the name stays above the state. In every state of
     * the card, with a short name and one of two lines, at three font sizes, on a small phone, a
     * phone, a tablet and in a low window. Counter-proof: placed as before the fix
     * ([nameRowAsBeforeForTests]), the gap at the usual font is too large.
     */
    @Test
    fun theCameraNameAndTheStateStandTogether() {
        var ui by mutableStateOf(MonitorUi())
        choices = listOf(
            CameraChoice(nursery.id, nursery.settings.name, "192.0.2.10"),
            CameraChoice("home-layout-test-2", "Hallway", "192.0.2.11"),
        )
        val connecting = MonitorUi(
            state = WatchdogState.INTERRUPTED,
            starting = true,
            stateText = context.getString(R.string.watchdog_connecting),
            battery = BatteryNow(64, onCharger = false),
        )
        val states = listOf("off" to MonitorUi(), "connecting" to connecting, "connected" to connected, "interrupted" to interrupted, "alarm" to alarm)
        val twoLines = "Kinderzimmer oben am Fenster links"
        class Case(val name: String, val look: Look, val cameraName: String, val ui: MonitorUi)
        val cases = buildList {
            for ((width, height) in listOf(SMALL_WIDTH_DP to SMALL_HEIGHT_DP, PHONE_WIDTH_DP to PHONE_HEIGHT_DP, TABLET_WIDTH_DP to TABLET_HEIGHT_DP)) {
                for (font in listOf(1f, 1.3f, 2f)) {
                    for (cameraName in listOf("Nursery", twoLines)) {
                        val short = if (cameraName == twoLines) "long" else "short"
                        add(Case("${width}x$height-font$font-$short-off", Look(width, height, font, Locale.GERMAN), cameraName, MonitorUi()))
                    }
                }
            }
            for ((state, value) in states.drop(1)) {
                for (font in listOf(1f, 2f)) add(Case("${PHONE_WIDTH_DP}x$PHONE_HEIGHT_DP-font$font-$state", Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP, font, Locale.GERMAN), "Nursery", value))
            }
            // A low window in landscape, where the card has its compact padding.
            add(Case("${LANDSCAPE_WIDTH_DP}x$LOW_NAME_HEIGHT_DP-off", Look(LANDSCAPE_WIDTH_DP, LOW_NAME_HEIGHT_DP, 1f, Locale.GERMAN), "Nursery", MonitorUi()))
        }
        screen(cases.first().look) { ui }
        val failures = mutableListOf<String>()
        fun gap(what: String): Float {
            val name = compose.onNodeWithTag("home_title", useUnmergedTree = true).fetchSemanticsNode()
            val state = unclipped("home_state")
            val nameBox = Rect(name.positionInRoot, name.size.toSize())
            if (nameBox.right > state.left && nameBox.bottom > state.top + PIXEL_SLACK) failures += "$what: the name $nameBox reaches into the state $state"
            return (state.top - nameBox.bottom) / density
        }
        for (case in cases) {
            compose.runOnIdle {
                camera = nursery.copy(settings = nursery.settings.copy(name = case.cameraName))
                ui = case.ui
            }
            show(case.look)
            save("name-${case.name}")
            val gap = gap(case.name)
            if (gap < -PIXEL_SLACK / density || gap > MAX_NAME_GAP_DP + PIXEL_SLACK / density) {
                failures += "${case.name}: ${"%.1f".format(gap)} dp between the name and the state, not 0 to $MAX_NAME_GAP_DP dp"
            }
            val targets = compose.onAllNodesWithTag("home_choose_camera").fetchSemanticsNodes()
            if (case.ui.running) {
                if (targets.isNotEmpty()) failures += "${case.name}: the camera can be chosen while monitoring runs"
                continue
            }
            val target = targets.singleOrNull()
            if (target == null) {
                failures += "${case.name}: the name cannot be tapped to choose the camera"
                continue
            }
            val placed = Rect(target.positionInRoot, target.size.toSize())
            if (placed.height / density < MIN_TOUCH_DP - PIXEL_SLACK / density) failures += "${case.name}: the name's row is ${placed.height / density} dp high, less than $MIN_TOUCH_DP dp"
            val drawn = target.boundsInRoot
            if (abs(drawn.top - placed.top) > PIXEL_SLACK || abs(drawn.bottom - placed.bottom) > PIXEL_SLACK) {
                failures += "${case.name}: the name's row is laid out at $placed but cut to $drawn"
            }
        }

        // The row of 48 dp is tapped where it lies over the top of the state and where it reaches
        // into the card's padding above the name: both open the choice (review of PR 342).
        compose.runOnIdle {
            camera = nursery
            ui = MonitorUi()
        }
        show(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP, 1f, Locale.GERMAN))
        val row = compose.onNodeWithTag("home_choose_camera").fetchSemanticsNode().size
        for ((where, y) in listOf("over the state" to row.height - EDGE_TAP_PX, "in the card's padding" to EDGE_TAP_PX)) {
            compose.onNodeWithTag("home_choose_camera").performTouchInput { click(Offset(centerX, y)) }
            compose.waitForIdle()
            if (compose.onAllNodesWithTag("home_camera_chooser").fetchSemanticsNodes().isEmpty()) {
                failures += "a tap on the name's row $where (${y.toInt()} px of ${row.height}) does not open the choice"
            } else {
                compose.onNodeWithTag("home_choose_home-layout-test-2").performClick()
                compose.waitForIdle()
            }
        }
        // The row held pressed, for the owner's eye: its highlight over the top of the state.
        savePressed("name-pressed")

        // Counter-proof: the state below the whole row, as before the fix. The flag is no state
        // Compose watches: it is set while monitoring runs, and the row of the name comes, and its
        // texts are measured anew, when monitoring is off again.
        try {
            nameRowAsBeforeForTests = true
            compose.runOnIdle {
                camera = nursery
                ui = connected
            }
            show(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP, 1f, Locale.GERMAN))
            compose.runOnIdle { ui = MonitorUi() }
            compose.waitForIdle()
            save("name-as-before")
            savePressed("name-pressed-as-before")
            val old = gap("as before")
            if (old <= MAX_NAME_GAP_DP) failures += "counter-proof: placed as before the fix the gap is ${"%.1f".format(old)} dp, which the test should find too large"
        } finally {
            nameRowAsBeforeForTests = false
            compose.runOnIdle { camera = nursery }
            choices = emptyList()
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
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
     * Android at the side, or a cutout at the side. Issue #141, 2A: there is no top bar; the picture
     * stands on the left, as high as the window allows, the symbols of the bar, card, chips and
     * buttons on the right, all in view without scrolling, above the gesture bar.
     */
    @Test
    fun inLandscapeThePictureTakesTheHeightBesideTheCardWithoutScrolling() {
        screen(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, insets = landscapePhones.first().insets)) { connected }
        for (phone in landscapePhones) {
            show(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, insets = phone.insets))
            assertTrue("${phone.name}: no top bar", compose.onAllNodesWithTag("home_top_bar").fetchSemanticsNodes().isEmpty())
            val picture = bounds("video")
            val card = bounds("home_state_tone")
            val screen = bounds(SCREEN_TAG)
            assertTrue("${phone.name}: the picture $picture left of the card $card", picture.right <= card.left)
            // Before issue #141 the picture was about 400 x 225 dp here.
            assertTrue(
                "${phone.name}: the picture $picture takes most of the height of $screen",
                picture.height >= screen.height * MIN_LOW_PICTURE_SHARE,
            )
            assertTrue("${phone.name}: the picture $picture is wider than the card $card", picture.width > card.width * 1.5f)
            // The symbols of the bar stand above the card, in its column.
            for (tag in listOf("home_camera", "home_settings")) {
                val symbol = bounds(tag)
                assertTrue("${phone.name}: $tag $symbol above the card $card", symbol.bottom <= card.top + 1f && symbol.left >= card.left - 1f)
            }
            val above = screen.bottom - phone.bottomDp * density
            for (tag in listOf("home_state", "home_chip_battery", "home_chip_quiet", "home_mute", "home_stop", "video", "home_fullscreen")) {
                val part = bounds(tag)
                assertTrue("${phone.name}: $tag on the screen, above the bar: $part in $screen", part.top >= screen.top && part.bottom <= above + 1f)
            }
            assertNoScroll(phone.name)
            save("landscape-connected-${phone.name}")
        }
        // The phone of the proposal in issue #141: the picture more than three quarters as high as the window.
        show(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, insets = landscapePhones.first().insets))
        val picture = bounds("video")
        assertTrue("the picture $picture", picture.height >= bounds(SCREEN_TAG).height * GESTURE_BAR_PICTURE_SHARE)
    }

    /**
     * Issue #141, 2A: in a low window, with a cutout at the side, at twice the font size in German,
     * and in landscape split screen, "acknowledge alarm" stands whole above the gesture bar and
     * takes a tap; the settings are locked as in the top bar.
     */
    @Test
    fun inALowWindowTheAlarmIsAcknowledgedInEveryForm() {
        val cutout = landscapePhones.last()
        val german = resources(Locale.GERMAN)
        var words by mutableStateOf(context.resources)
        val looks = listOf(
            "cutout" to Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, insets = cutout.insets),
            "cutout-font2-de" to Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, fontScale = 2f, locale = Locale.GERMAN, insets = cutout.insets),
            "split-915x300" to Look(LANDSCAPE_WIDTH_DP, SPLIT_LOW_HEIGHT_DP, insets = WindowInsets(bottom = STATUS_BAR_DP.dp)),
        )
        screen(looks.first().second) {
            alarm.copy(stateText = words.getString(R.string.card_alarm), stateCause = words.getString(R.string.cause_no_data))
        }
        for ((name, look) in looks) {
            compose.runOnIdle { words = if (look.locale == null) context.resources else german }
            show(look)
            assertTrue("$name: no top bar", compose.onAllNodesWithTag("home_top_bar").fetchSemanticsNodes().isEmpty())
            compose.onNodeWithTag("home_settings").assertIsNotEnabled()
            save("low-alarm-$name")
            // Each of them has the gesture bar at the bottom.
            assertAlarmInReach(bottomDp = STATUS_BAR_DP, what = name)
        }
    }

    /**
     * Issue #141, 2C: a wide window with room in height (a tablet in landscape) keeps the top bar
     * and gives the picture two thirds of the width.
     */
    @Test
    fun aLargeWindowGivesThePictureTwoThirds() {
        screen(Look(TABLET_WIDTH_DP, TABLET_HEIGHT_DP, insets = WindowInsets(top = STATUS_BAR_DP.dp, bottom = STATUS_BAR_DP.dp))) { connected }
        compose.onNodeWithTag("home_top_bar").assertExists()
        val picture = bounds("video")
        val card = bounds("home_state_tone")
        assertTrue("the picture $picture left of the card $card", picture.right <= card.left)
        assertEquals("the picture $picture twice as wide as the card $card", 2f, picture.width / card.width, 0.15f)
        assertNoScroll("tablet")
        save("split-tablet")

        // Issue #161: a window wider than high, at the least width for two columns (560 dp).
        show(Look(TWO_COLUMNS_MIN_WIDTH_DP, SPLIT_LOW_HEIGHT_DP, insets = WindowInsets(bottom = STATUS_BAR_DP.dp)))
        assertTrue("560 x 300: two columns", bounds("video").right <= bounds("home_state_tone").left)
    }

    /**
     * Issue #161: a tablet upright has one column, the picture across its width below the card,
     * not two columns with the picture in half of it. On a very large tablet upright the column
     * stands in the middle, at most 840 dp wide.
     */
    @Test
    fun uprightATabletHasOneColumnWithThePictureAcrossIt() {
        val bars = WindowInsets(top = STATUS_BAR_DP.dp, bottom = STATUS_BAR_DP.dp)
        screen(Look(TABLET_HEIGHT_DP, TABLET_WIDTH_DP, insets = bars)) { connected }
        for ((widthDp, heightDp) in listOf(TABLET_HEIGHT_DP to TABLET_WIDTH_DP, STORE_TABLET_HEIGHT_DP to TABLET_WIDTH_DP, TWO_COLUMNS_MIN_WIDTH_DP to TABLET_HEIGHT_DP)) {
            show(Look(widthDp, heightDp, insets = bars))
            val name = "${widthDp}x$heightDp"
            compose.onNodeWithTag("home_top_bar").assertExists()
            val screen = bounds(SCREEN_TAG)
            val picture = bounds("video")
            val card = bounds("home_state_tone")
            assertTrue("$name: the card $card above the picture $picture", card.bottom <= picture.top + 1f)
            assertEquals("$name: the picture $picture as wide as the card $card", card.width, picture.width, 2f)
            assertEquals("$name: the picture $picture across the screen $screen", screen.width - 2 * EDGE_DP * density, picture.width, 2f)
            for (tag in listOf("home_mute", "home_stop")) {
                assertTrue("$name: $tag below the picture", bounds(tag).top >= picture.bottom - 1f)
            }
            save("single-tablet-upright-$name")
        }
        // A large tablet upright: one column of at most 840 dp in the middle; the buttons in it too.
        show(Look(LARGE_UPRIGHT_WIDTH_DP, LARGE_UPRIGHT_HEIGHT_DP, insets = bars))
        val screen = bounds(SCREEN_TAG)
        for (tag in listOf("video", "home_state_tone", "home_bottom_actions")) {
            val part = bounds(tag)
            assertTrue("$tag $part at most 840 dp wide", part.width <= READING_COLUMN_DP * density + 1f)
            assertEquals("$tag $part in the middle of $screen", screen.center.x, part.center.x, 2f)
        }
        save("single-tablet-upright-large")
    }

    /**
     * Issue #161: the level bar of the full screen is 96 dp on a phone, as before, and a fifth of
     * the shorter side on a tablet, in both orientations.
     */
    @Test
    fun theLevelBarOfTheFullScreenGrowsOnATablet() {
        screen(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP)) { connected }
        val looks = listOf(
            Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP) to 96,
            Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP) to 96,
            Look(TABLET_WIDTH_DP, TABLET_HEIGHT_DP) to 160,
            Look(TABLET_HEIGHT_DP, TABLET_WIDTH_DP) to 160,
            Look(TABLET_WIDTH_DP, STORE_TABLET_HEIGHT_DP) to 144,
        )
        withControlsStaying {
            for ((look, levelDp) in looks) {
                show(look)
                compose.onNodeWithTag("home_fullscreen").performClick()
                val bar = bounds("home_level_bar")
                assertEquals("${look.widthDp}x${look.heightDp}: the level bar $bar", levelDp * density, bar.width, 2f)
                save("fullscreen-level-${look.widthDp}x${look.heightDp}")
            }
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
     * O13, store pictures of PR 256: during an alarm the safety note stands whole above "acknowledge
     * alarm", in every language of the app. On the phone of the store pictures (411 x 731 dp with
     * a status bar and a gesture bar) the cause of a failed connection takes two lines in Spanish,
     * Italian and Dutch, and the note stood behind the button with half its first line in view.
     * At the normal font size on these phones the picture makes room and the note is whole without
     * scrolling. On a small phone and with a larger font, where even the picture at half its height
     * leaves no room, the note comes whole into view at the end of the content, above the button. All cases are looked
     * at before the test fails, so that one run names every language that fails.
     */
    @Test
    fun duringAnAlarmTheSafetyNoteStandsWholeInEveryLanguage() {
        class Case(val widthDp: Int, val heightDp: Int, val fontScale: Float, val insets: WindowInsets, val withoutScrolling: Boolean)
        val storeBars = WindowInsets(top = STATUS_BAR_DP.dp, bottom = STATUS_BAR_DP.dp)
        val cases = listOf(
            Case(STORE_PHONE_WIDTH_DP, STORE_PHONE_HEIGHT_DP, 1f, storeBars, withoutScrolling = true),
            Case(PHONE_WIDTH_DP, PHONE_HEIGHT_DP, 1f, storeBars, withoutScrolling = true),
            // German needs more room than half the picture gives on a phone this small: scrolling.
            Case(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, 1f, WindowInsets(0), withoutScrolling = false),
            Case(STORE_PHONE_WIDTH_DP, STORE_PHONE_HEIGHT_DP, 1.3f, storeBars, withoutScrolling = false),
            Case(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, 2f, WindowInsets(0), withoutScrolling = false),
        )
        var words by mutableStateOf(context.resources)
        fun look(case: Case, locale: Locale) = Look(case.widthDp, case.heightDp, case.fontScale, locale, case.insets)
        screen(look(cases.first(), Locale.ENGLISH)) {
            alarm.copy(stateText = words.getString(R.string.card_alarm), stateCause = words.getString(R.string.cause_player_error))
        }
        val failures = mutableListOf<String>()
        for (locale in APP_LOCALES) {
            for (case in cases) {
                compose.runOnIdle { words = resources(locale) }
                show(look(case, locale))
                val what = "${locale.toLanguageTag()} ${case.widthDp}x${case.heightDp} font ${case.fontScale}"
                save("alarm-note-${locale.toLanguageTag()}-${case.widthDp}x${case.heightDp}-${case.fontScale}")
                val note = compose.onNodeWithTag("home_disclaimer").fetchSemanticsNode()
                val expected = words.getString(R.string.home_disclaimer)
                if (note.config.getOrNull(SemanticsProperties.Text)?.joinToString("") != expected) failures += "$what: the note says something else"
                val text = layout(note)
                if ((0 until text.lineCount).any { text.isLineEllipsized(it) } || text.getLineBottom(text.lineCount - 1) > text.size.height + 1f) {
                    failures += "$what: the note is not laid out whole"
                }
                fun whole(): Boolean {
                    val shown = unclipped("home_disclaimer")
                    return shown.top >= viewTop() - 1f && shown.bottom <= unclipped("home_acknowledge").top + 1f
                }
                if (whole()) continue
                if (case.withoutScrolling) {
                    failures += "$what: the note ${unclipped("home_disclaimer")} is not whole between ${viewTop()} and the acknowledge ${unclipped("home_acknowledge")}"
                    continue
                }
                scrollBy(FAR)
                if (!whole()) failures += "$what: scrolled to the end, the note ${unclipped("home_disclaimer")} is not whole above the acknowledge ${unclipped("home_acknowledge")}"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * F23, issue #326: during an alarm whose tone is not heard, the sentence of the alarm screen
     * stands on the red card below the state, in every language with the longer of its two long
     * forms (alarm volume zero, a mode such as "Do not disturb"), on the store phone and the phone
     * at the normal font and on the store phone and a small phone at larger fonts. It is laid out
     * whole and comes whole into view above "Acknowledge alarm", at rest or scrolled to; the first
     * line of the state stays in view above the acknowledge, which takes a tap (F8). All cases are
     * looked at before the test fails.
     */
    @Test
    fun duringAnAlarmWithoutItsToneTheSentenceStandsWholeInEveryLanguage() {
        assumeTrue("Only the debug build lets a test set the sentence about the alarm tone (AlarmToneNotes)", BuildConfig.DEBUG)
        class Case(val widthDp: Int, val heightDp: Int, val fontScale: Float, val insets: WindowInsets)
        val storeBars = WindowInsets(top = STATUS_BAR_DP.dp, bottom = STATUS_BAR_DP.dp)
        val cases = listOf(
            Case(STORE_PHONE_WIDTH_DP, STORE_PHONE_HEIGHT_DP, 1f, storeBars),
            Case(PHONE_WIDTH_DP, PHONE_HEIGHT_DP, 1f, storeBars),
            Case(STORE_PHONE_WIDTH_DP, STORE_PHONE_HEIGHT_DP, 1.3f, storeBars),
            Case(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, 1.3f, WindowInsets(0)),
            Case(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, 2f, WindowInsets(0)),
        )
        var words by mutableStateOf(context.resources)
        fun longest(resources: Resources): AlarmToneNote =
            listOf(AlarmToneNote.VOLUME_ZERO, AlarmToneNote.SILENCED_BY_MODE).maxBy { resources.getString(alarmToneNoteText(it)).length }
        fun look(case: Case, locale: Locale) = Look(case.widthDp, case.heightDp, case.fontScale, locale, case.insets)
        try {
            AlarmToneNotes.fixedForTests = longest(resources(Locale.ENGLISH))
            screen(look(cases.first(), Locale.ENGLISH)) {
                alarm.copy(stateText = words.getString(R.string.card_alarm), stateCause = words.getString(R.string.cause_player_error))
            }
            val failures = mutableListOf<String>()
            for (locale in APP_LOCALES) {
                val note = longest(resources(locale))
                for (case in cases) {
                    // Before the new look: its screen reads the sentence when it is built.
                    AlarmToneNotes.fixedForTests = note
                    compose.runOnIdle { words = resources(locale) }
                    show(look(case, locale))
                    val what = "${locale.toLanguageTag()} ${case.widthDp}x${case.heightDp} font ${case.fontScale} $note"
                    save("alarm-tone-${locale.toLanguageTag()}-${case.widthDp}x${case.heightDp}-${case.fontScale}")
                    val found = compose.onAllNodesWithTag("home_alarm_tone_missing").fetchSemanticsNodes()
                    if (found.isEmpty()) {
                        failures += "$what: no sentence on the card"
                        continue
                    }
                    val line = found.single()
                    val expected = words.getString(alarmToneNoteText(note))
                    if (line.config.getOrNull(SemanticsProperties.Text)?.joinToString("") != expected) failures += "$what: the sentence says something else"
                    val text = layout(line)
                    if ((0 until text.lineCount).any { text.isLineEllipsized(it) } || text.getLineBottom(text.lineCount - 1) > text.size.height + 1f) {
                        failures += "$what: the sentence is not laid out whole"
                    }
                    val card = unclipped("home_state_tone")
                    val shownLine = unclipped("home_alarm_tone_missing")
                    if (shownLine.top < card.top - 1f || shownLine.bottom > card.bottom + 1f) failures += "$what: the sentence $shownLine stands outside the card $card"
                    runCatching { assertAlarmInReach(stateStart = true, what = what) }.onFailure { failures += it.message.orEmpty() }
                    // At rest, or scrolled to: whole between the top of the view and the acknowledge.
                    // A sentence higher than that room (twice the font on a small phone) is read
                    // by scrolling through it: its first line comes to the top of the view, its
                    // last line above the acknowledge.
                    scrollBy(-FAR)
                    val room = unclipped("home_acknowledge").top - viewTop()
                    fun topInView() = unclipped("home_alarm_tone_missing").top >= viewTop() - 1f
                    fun bottomInView() = unclipped("home_alarm_tone_missing").bottom <= unclipped("home_acknowledge").top + 1f
                    if (topInView() && bottomInView()) continue
                    scrollBy(unclipped("home_alarm_tone_missing").top - viewTop())
                    if (unclipped("home_alarm_tone_missing").height <= room) {
                        if (!topInView() || !bottomInView()) failures += "$what: scrolled to, the sentence ${unclipped("home_alarm_tone_missing")} is not whole above the acknowledge ${unclipped("home_acknowledge")}"
                        continue
                    }
                    if (!topInView()) failures += "$what: the start of the sentence ${unclipped("home_alarm_tone_missing")} does not come into view below ${viewTop()}"
                    scrollBy(unclipped("home_alarm_tone_missing").bottom - unclipped("home_acknowledge").top)
                    if (!bottomInView()) failures += "$what: the end of the sentence ${unclipped("home_alarm_tone_missing")} does not come into view above ${unclipped("home_acknowledge")}"
                }
            }
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
        } finally {
            AlarmToneNotes.fixedForTests = null
        }
    }

    /**
     * F8, F23, F27, #284 (review of PR #344, S4; owner decision of 24.12.2026): the fullest home
     * screen of an alarm, a real alarm under a mode that silences alarms while monitoring runs.
     * Before the alarm, the note of #284 stands with its button. During the alarm the card names
     * the mode and only the button stays below it: the note is left out. After the acknowledge,
     * with the outage going on, the note is back beside the button. In every language, on the
     * store phone at the normal font and on a small phone at twice the font; during the alarm the
     * picture stays at half its height at least (or keeps its size where even that is not
     * enough), the first line of the state stays in view above "Acknowledge alarm", which takes a
     * tap, and the sentence and the button can be scrolled into view. At every step there is
     * exactly one way to the mode's page (review of PR #357); the test alarm and the alarm that
     * says monitoring ended, with monitoring off, have it below the card's sentence instead. All
     * cases are looked at before the test fails.
     */
    @Test
    fun anAlarmUnderAModeThatSilencesAlarmsKeepsThePictureAndTheAcknowledge() {
        assumeTrue("Only the debug build lets a test set the sentence about the alarm tone (AlarmToneNotes)", BuildConfig.DEBUG)
        class Case(val widthDp: Int, val heightDp: Int, val fontScale: Float, val insets: WindowInsets)
        val cases = listOf(
            Case(STORE_PHONE_WIDTH_DP, STORE_PHONE_HEIGHT_DP, 1f, WindowInsets(top = STATUS_BAR_DP.dp, bottom = STATUS_BAR_DP.dp)),
            Case(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, 2f, WindowInsets(0)),
        )
        fun look(case: Case, locale: Locale) = Look(case.widthDp, case.heightDp, case.fontScale, locale, case.insets)
        var ui by mutableStateOf(connected)
        try {
            AlarmToneNotes.fixedForTests = AlarmToneNote.SILENCED_BY_MODE
            screen(look(cases.first(), Locale.ENGLISH)) { ui }
            val failures = mutableListOf<String>()
            for (locale in APP_LOCALES) {
                val words = resources(locale)
                for (case in cases) {
                    val what = "${locale.toLanguageTag()} ${case.widthDp}x${case.heightDp} font ${case.fontScale}"
                    // Before the alarm, during monitoring under the mode: the note with its button.
                    compose.runOnIdle {
                        ui = connected.copy(stateText = words.getString(R.string.watchdog_connected), alarmSilencedByDnd = true)
                    }
                    show(look(case, locale))
                    for (tag in listOf("home_dnd_hint", "home_open_dnd")) {
                        if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) failures += "$what: no $tag outside an alarm"
                    }
                    compose.runOnIdle { ui = connected.copy(stateText = words.getString(R.string.watchdog_connected)) }
                    show(look(case, locale))
                    val full = unclipped("video")
                    compose.runOnIdle {
                        ui = alarm.copy(
                            stateText = words.getString(R.string.card_alarm),
                            stateCause = words.getString(R.string.cause_player_error),
                            alarmSilencedByDnd = true,
                        )
                    }
                    compose.waitForIdle()
                    save("alarm-under-mode-${locale.toLanguageTag()}-${case.widthDp}x${case.heightDp}-${case.fontScale}")
                    val picture = unclipped("video")
                    if (picture.height < full.height * MIN_PICTURE_SHARE - 1f) failures += "$what: the picture $picture is below half its height $full"
                    for (tag in listOf("home_alarm_tone_missing", "home_open_dnd")) {
                        if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) failures += "$what: no $tag"
                    }
                    oneWayToTheMode("$what, during the alarm", "home_open_dnd")?.let { failures += it }
                    // Owner decision of 24.12.2026: during the alarm the card says it; the note is left out.
                    if (compose.onAllNodesWithTag("home_dnd_hint").fetchSemanticsNodes().isNotEmpty()) failures += "$what: the note on the mode stands beside the card's sentence"
                    runCatching { assertAlarmInReach(stateStart = true, what = what) }.onFailure { failures += it.message.orEmpty() }
                    for (tag in listOf("home_alarm_tone_missing", "home_open_dnd")) {
                        runCatching { compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed() }
                            .onFailure { failures += "$what: $tag cannot be scrolled into view: ${it.message?.lineSequence()?.firstOrNull()}" }
                    }
                    // Acknowledged, the outage goes on (the watchdog stays in ALARM, without sound):
                    // the card no longer says the sentence, and the note is back with its button.
                    compose.runOnIdle { ui = ui.copy(alarmSounding = false) }
                    compose.waitForIdle()
                    for (tag in listOf("home_dnd_hint", "home_open_dnd")) {
                        if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) failures += "$what: no $tag after the acknowledge"
                    }
                    oneWayToTheMode("$what, acknowledged", "home_open_dnd")?.let { failures += it }
                    // Monitoring off: the test alarm, and the alarm that says monitoring ended (F41).
                    val off = listOf(
                        "test alarm" to MonitorUi(testAlarmSounding = true),
                        "monitoring ended" to MonitorUi(
                            alarmSounding = true,
                            stateText = words.getString(R.string.alarm_title_ended),
                            stateCause = words.getString(R.string.cause_ended_not_resumed),
                        ),
                    )
                    for ((which, state) in off) {
                        compose.runOnIdle { ui = state }
                        compose.waitForIdle()
                        oneWayToTheMode("$what, $which", "home_alarm_tone_missing_open_dnd")?.let { failures += it }
                        // Review of PR #358: with the button below the card's sentence, the first
                        // line of the state still stands above "Acknowledge alarm", which takes a
                        // tap. Monitoring is off, so the start (or the way to the camera) stands
                        // where mute and stop stand while monitoring runs.
                        scrollBy(-FAR)
                        val main = listOf("home_start", "home_setup_camera")
                            .filter { compose.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }
                        if (main.isEmpty()) failures += "$what, $which: neither home_start nor home_setup_camera"
                        runCatching { assertAlarmInReach(stateStart = true, what = "$what, $which", buttons = main) }
                            .onFailure { failures += it.message.orEmpty() }
                        runCatching { compose.onNodeWithTag("home_alarm_tone_missing_open_dnd").performScrollTo().assertIsDisplayed() }
                            .onFailure { failures += "$what, $which: the button cannot be scrolled into view: ${it.message?.lineSequence()?.firstOrNull()}" }
                    }
                }
            }
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
        } finally {
            AlarmToneNotes.fixedForTests = null
        }
    }

    /** Review of PR #357: of the two ways to the mode's page, exactly [expected] stands; else what is wrong. */
    private fun oneWayToTheMode(what: String, expected: String): String? {
        val counts = listOf("home_open_dnd", "home_alarm_tone_missing_open_dnd")
            .associateWith { compose.onAllNodesWithTag(it).fetchSemanticsNodes().size }
        return if (counts[expected] == 1 && counts.values.sum() == 1) null else "$what: the ways to the mode's page are $counts, expected one $expected"
    }

    /**
     * F5a, F8, O13: the words in place of the picture stand whole, in one of three forms. With room
     * ("symbol"): the symbol above them and margins of 16 dp. Without room for the symbol ("tight"):
     * no symbol, margins of 8 dp, the words at their size. Where even that is too low ("smaller"):
     * smaller words, down to [MIN_PLACEHOLDER_SP]. "Bild ist alt" and "Bild hängt", the longest of these words, and
     * "Diese Kamera sendet kein Bild" of a camera with sound only (issue #323), in every language on
     * the narrowest phone at font 1.0, 1.3 and 2.0, without an alarm. Read from the layout
     * that is drawn: its font size and whether its lines stand outside its box. Each of the three
     * forms must turn up, so that both sides of each line are proven.
     */
    @Test
    fun theWordsInPlaceOfThePictureStandWholeInEachOfTheirForms() {
        var words by mutableStateOf(context.resources)
        var kind by mutableStateOf("old")
        screen(Look(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, 1f, Locale.ENGLISH)) {
            connected.copy(
                stateText = words.getString(R.string.watchdog_connected),
                pictureOld = kind != "none" && kind != "unplayable",
                videoOff = kind == "stuck",
                noPictureTrack = kind == "none" || kind == "unplayable",
                // Issue #356: a picture track no decoder of this phone takes.
                pictureUnplayable = kind == "unplayable",
            )
        }
        val forms = mutableMapOf<String, MutableList<String>>()
        val failures = mutableListOf<String>()
        var full: Float? = null
        for (locale in APP_LOCALES) {
            for (font in listOf(1f, 1.3f, 2f)) {
                for (form in listOf("old", "stuck", "none", "unplayable")) {
                    compose.runOnIdle {
                        words = resources(locale)
                        kind = form
                    }
                    show(Look(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, font, locale))
                    val expected = words.getString(
                        when (form) {
                            "stuck" -> R.string.home_picture_stuck
                            "none" -> R.string.home_picture_none
                            "unplayable" -> R.string.home_picture_unplayable
                            else -> R.string.home_picture_old
                        },
                    )
                    val what = "${locale.toLanguageTag()} font $font $form"
                    val node = compose.onNode(hasText(expected) and hasAnyAncestor(hasTestTag("home_no_picture")), useUnmergedTree = true)
                        .fetchSemanticsNode()
                    val text = layout(node)
                    // The size auto-sizing chose: the semantics hand over the drawn layout, but with
                    // the text's own style at its full size (TextAnnotatedStringNode of foundation
                    // 1.13). The paragraphs are those drawn, so their width on one line, against the
                    // same words measured at the full size, gives the size drawn.
                    val input = text.layoutInput
                    val atFull = TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection)
                        .measure(input.text, input.style, softWrap = false, skipCache = true)
                        .multiParagraph.intrinsics.maxIntrinsicWidth
                    val size = input.style.fontSize.value * text.multiParagraph.intrinsics.maxIntrinsicWidth / atFull
                    val symbol = compose.onAllNodesWithTag("home_no_picture_symbol", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                    val outside = text.hasVisualOverflow &&
                        (text.getLineBottom(text.lineCount - 1) > node.size.height + 1f ||
                            (0 until text.lineCount).any { text.getLineRight(it) - text.getLineLeft(it) > node.size.width + 1f })
                    Log.i("HomeLayoutUiTest", "no picture: $what: ${"%.2f".format(size)}sp, ${text.lineCount} lines, lines of ${(text.getLineBottom(0) - text.getLineTop(0)).toInt()} px, symbol $symbol, layout ${text.size} in ${node.size}, overflow ${text.hasVisualOverflow}")
                    if (outside || (0 until text.lineCount).any { text.isLineEllipsized(it) }) failures += "$what: not whole at ${size}sp, ${text.lineCount} lines, layout ${text.size} in ${node.size}"
                    if (size < MIN_PLACEHOLDER_SP - SIZE_SLACK_SP) failures += "$what: ${size}sp, below the least size"
                    if (symbol) {
                        // With the symbol the words have their full size, the same in every case.
                        if (full == null) full = size
                        if (abs(size - full!!) > SIZE_SLACK_SP) failures += "$what: ${size}sp beside the symbol, not the full ${full}sp"
                    }
                    forms.getOrPut(if (symbol) "symbol" else if (full != null && size >= full!! - SIZE_SLACK_SP) "tight" else "smaller") { mutableListOf() } += what
                }
            }
        }
        // The first case, English at font 1.0, has the symbol: so the full size was known before any other.
        assertTrue("the first case has the symbol: $forms", forms["symbol"]?.firstOrNull() == "en font 1.0 old")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        for (form in listOf("symbol", "tight", "smaller")) assertTrue("form ($form) turns up: $forms", forms[form].orEmpty().isNotEmpty())
    }

    /**
     * O13, F8: while more of the home screen is below what is in view, a fade at the lower edge of
     * the view says so, right above what stays at the bottom; scrolled to the end, and where
     * everything fits, there is none. During an alarm in German at twice the font on a small phone
     * the safety note is below; connected on a large phone everything fits.
     */
    @Test
    fun aFadeSaysThatMoreIsBelowWhileTheContentDoesNotFit() {
        val german = Locale.GERMAN
        val words = resources(german)
        var ui by mutableStateOf(alarm.copy(stateText = words.getString(R.string.card_alarm), stateCause = words.getString(R.string.cause_player_error)))
        screen(Look(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, 2f, german)) { ui }
        assertTrue("the content does not fit", scrolled().second > 0f)
        val fade = unclipped("home_more_below")
        val bottom = bounds("home_bottom_actions")
        assertEquals("the fade ends where what stays at the bottom begins", bottom.top, fade.bottom, PIXEL_SLACK)
        assertTrue("the fade is no element for TalkBack", compose.onNodeWithTag("home_more_below").fetchSemanticsNode().config.none { (key, _) ->
            key == SemanticsProperties.Text || key == SemanticsProperties.ContentDescription || key == SemanticsActions.OnClick
        })
        scrollBy(FAR)
        assertGone("home_more_below")

        // Everything fits: no fade.
        compose.runOnIdle { ui = connected }
        show(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP))
        assertEquals("everything fits", 0f, scrolled().second, 0f)
        assertGone("home_more_below")
    }

    /**
     * Review of PR 282, F8: the picture gives way to the safety note only while an alarm is shown.
     * Without one it keeps its size even where the content then has to scroll; during the alarm,
     * in Spanish on the store phone, it gets smaller, never below half its height.
     */
    @Test
    fun thePictureMakesRoomOnlyDuringAnAlarm() {
        val spanish = Locale.forLanguageTag("es")
        val words = resources(spanish)
        val cause = words.getString(R.string.cause_player_error)
        val notice = words.getString(R.string.notice_back_text, "42 s")
        // The same content with more and more below the state: the media volume at zero, a notice.
        val extras: List<(MonitorUi) -> MonitorUi> = listOf(
            { it },
            { it.copy(volumeZero = true) },
            { it.copy(notice = notice) },
            { it.copy(volumeZero = true, notice = notice) },
        )
        val outage = interrupted.copy(stateText = words.getString(R.string.card_interrupted), stateCause = cause)
        val during = alarm.copy(stateText = words.getString(R.string.card_alarm), stateCause = cause)
        var ui by mutableStateOf(connected)
        screen(Look(STORE_PHONE_WIDTH_DP, STORE_PHONE_HEIGHT_DP, 1f, spanish, WindowInsets(top = STATUS_BAR_DP.dp, bottom = STATUS_BAR_DP.dp))) { ui }
        val full = unclipped("video")
        var scrolls = false
        var smaller = false
        for ((index, extra) in extras.withIndex()) {
            // Without an alarm the picture keeps its size, also where the content then scrolls.
            compose.runOnIdle { ui = extra(outage) }
            compose.waitForIdle()
            if (scrolled().second > 0f) scrolls = true
            assertEquals("without an alarm the picture keeps its size ($index)", full.width, unclipped("video").width, 1f)
            // During the alarm it may make room, never below half its height.
            compose.runOnIdle { ui = extra(during) }
            compose.waitForIdle()
            val picture = unclipped("video")
            if (picture.width < full.width - 1f) smaller = true
            assertTrue("never below half its height ($index): $picture, full $full", picture.height >= full.height * MIN_PICTURE_SHARE - 1f)
        }
        assertTrue("without an alarm the content had to scroll in one of the cases", scrolls)
        assertTrue("during the alarm the picture made room in one of the cases", smaller)
    }

    /**
     * Review of PR 282 (S4): where the picture has made room during an alarm, at half its height or
     * near it, its buttons still fit: there is no "full screen" during an alarm, and "whole picture"
     * of a zoomed picture stands whole inside it, at least 48 dp to tap, clear of "acknowledge
     * alarm". Every language on phones 320 to 411 dp wide.
     */
    @Test
    fun duringAnAlarmTheButtonOfTheZoomFitsTheSmallerPicture() {
        var words by mutableStateOf(context.resources)
        val bars = WindowInsets(top = STATUS_BAR_DP.dp, bottom = STATUS_BAR_DP.dp)
        val looks = listOf(
            Triple(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, WindowInsets(0)),
            Triple(MEDIUM_WIDTH_DP, MEDIUM_PHONE_HEIGHT_DP, bars),
            Triple(STORE_PHONE_WIDTH_DP, STORE_PHONE_HEIGHT_DP, bars),
        )
        fun look(index: Int, locale: Locale) = looks[index].let { (width, height, insets) -> Look(width, height, 1f, locale, insets) }
        screen(look(0, Locale.ENGLISH)) {
            alarm.copy(stateText = words.getString(R.string.card_alarm), stateCause = words.getString(R.string.cause_player_error))
        }
        val failures = mutableListOf<String>()
        var smaller = 0
        for (locale in APP_LOCALES) {
            for (index in looks.indices) {
                compose.runOnIdle { words = resources(locale) }
                show(look(index, locale))
                val what = "${locale.toLanguageTag()} ${look(index, locale).widthDp}x${look(index, locale).heightDp}"
                val picture = unclipped("video")
                if (picture.width < bounds(SCREEN_TAG).width - 2 * EDGE_DP * density - 2f) smaller++
                if (compose.onAllNodesWithTag("video_zoom_reset").fetchSemanticsNodes().isEmpty()) {
                    compose.onNodeWithTag("video").performTouchInput { doubleClick(center) }
                    compose.waitForIdle()
                }
                if (compose.onAllNodesWithTag("home_fullscreen").fetchSemanticsNodes().isNotEmpty()) failures += "$what: a full-screen button during the alarm"
                val reset = compose.onAllNodesWithTag("video_zoom_reset").fetchSemanticsNodes().singleOrNull()
                if (reset == null) {
                    failures += "$what: no \"whole picture\" after a double tap"
                    continue
                }
                val touch = reset.touchBoundsInRoot
                if (touch.height < MIN_TOUCH_DP * density - 1f || touch.width < MIN_TOUCH_DP * density - 1f) failures += "$what: \"whole picture\" $touch is under 48 dp"
                val shown = reset.boundsInRoot
                if (shown.top < picture.top - 1f || shown.bottom > picture.bottom + 1f || shown.left < picture.left - 1f || shown.right > picture.right + 1f) {
                    failures += "$what: \"whole picture\" $shown is not whole inside the picture $picture"
                }
                if (shown.overlaps(unclipped("home_acknowledge"))) failures += "$what: \"whole picture\" $shown stands on the acknowledge"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        assertTrue("the picture made room in some of the cases: $smaller", smaller > 0)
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
        var cause by mutableStateOf(R.string.cause_no_data)
        screen(look(smallWindows.first())) {
            alarm.copy(stateText = words.getString(R.string.card_alarm), stateCause = words.getString(cause))
        }
        for (window in smallWindows) {
            compose.runOnIdle {
                words = resources(window.locale)
                cause = if (window.longCause) longestWordCause(words) else R.string.cause_no_data
            }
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

    /**
     * Issue #141, full screen 1A: the button on the picture opens it while monitoring runs. Upright
     * the picture is as wide as the screen, the state line stands above it and the controls below
     * it, in the black. The button of the controls and back leave it, and the picture keeps its
     * view throughout (F8).
     */
    @Test
    fun theFullScreenOpensWithItsButtonAndClosesWithItsButtonAndBack() {
        var ui by mutableStateOf(MonitorUi())
        val bars = WindowInsets(top = STATUS_BAR_DP.dp, bottom = NAVIGATION_BAR_DP.dp)
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP, insets = bars)) { ui }
        withControlsStaying {
            // Only while monitoring runs.
            assertGone("home_fullscreen")
            compose.runOnIdle { ui = connected }
            val enter = compose.onNodeWithTag("home_fullscreen")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_full_screen))))
            assertTrue("48 dp to tap", enter.fetchSemanticsNode().size.height >= 48 * density - 1f)
            val player = playerView()
            val video = compose.onNodeWithTag("video").fetchSemanticsNode().id
            enter.performClick()

            compose.onNodeWithTag("home_fullscreen_state").assertTextEquals(connected.stateText)
            for (tag in listOf("home_state_tone", "home_top_bar", "home_fullscreen", "home_chip_battery")) assertGone(tag)
            assertSame("the same view of the picture", player, playerView())
            assertEquals("the same picture", video, compose.onNodeWithTag("video").fetchSemanticsNode().id)
            val screen = bounds(SCREEN_TAG)
            val picture = bounds("video")
            assertEquals("the picture $picture as wide as $screen", screen.width, picture.width, 2f)
            assertTrue("the state line above the picture", bounds("home_fullscreen_state_line").bottom <= picture.top + 1f)
            assertTrue("the controls below the picture", bounds("home_fullscreen_controls").top >= picture.bottom - 1f)
            assertTrue("the controls above the bar", bounds("home_fullscreen_controls").bottom <= screen.bottom - NAVIGATION_BAR_DP * density + 1f)
            compose.onNodeWithTag("home_mute").assertIsDisplayed()
            compose.onNodeWithTag("home_stop").assertIsDisplayed()
            compose.onNodeWithTag("home_fullscreen_exit")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_leave_full_screen))))
            save("fullscreen-portrait")

            compose.onNodeWithTag("home_fullscreen_exit").performClick()
            compose.onNodeWithTag("home_state_tone").assertExists()
            assertGone("home_fullscreen_state_line")
            assertSame("the same view of the picture", player, playerView())

            // Back leaves the full screen, not the app.
            compose.onNodeWithTag("home_fullscreen").performClick()
            compose.onNodeWithTag("home_fullscreen_state_line").assertExists()
            compose.runOnIdle { checkNotNull(backDispatcher).onBackPressed() }
            compose.onNodeWithTag("home_state_tone").assertExists()
            assertGone("home_fullscreen_state_line")
            assertSame("the same view of the picture", player, playerView())
            assertEquals("the same picture", video, compose.onNodeWithTag("video").fetchSemanticsNode().id)
        }
    }

    /**
     * Issue #141: in landscape the full screen shows the picture whole and as high as the screen,
     * clear of a cutout, with the state line at its top and the controls at its bottom.
     */
    @Test
    fun inLandscapeTheFullScreenShowsThePictureAsHighAsTheScreen() {
        screen(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP, insets = WindowInsets(left = CUTOUT_DP.dp))) { connected }
        withControlsStaying {
            compose.onNodeWithTag("home_fullscreen").performClick()
            val screen = bounds(SCREEN_TAG)
            val picture = bounds("video")
            val cutout = CUTOUT_DP * density
            assertEquals("the picture $picture as high as $screen", screen.height, picture.height, 2f)
            assertTrue("the picture $picture clear of the cutout", picture.left >= screen.left + cutout - 1f)
            assertEquals("the picture in the middle beside the cutout", screen.left + cutout + (screen.width - cutout) / 2f, picture.center.x, 2f)
            for (tag in listOf("home_fullscreen_state_line", "home_fullscreen_controls", "home_mute", "home_stop", "home_fullscreen_exit")) {
                val part = bounds(tag)
                assertTrue("$tag $part on the screen, clear of the cutout", part.left >= screen.left + cutout - 1f && part.right <= screen.right + 1f && part.top >= screen.top - 1f && part.bottom <= screen.bottom + 1f)
            }
            save("fullscreen-landscape-controls")
        }
    }

    /**
     * Issue #141: an alarm and the test alarm end the full screen in the first frame that knows of
     * them; "acknowledge alarm" stands there and takes a tap. Afterwards the home screen stays as
     * it is. The end of monitoring ends it as well.
     */
    @Test
    fun anAlarmTheTestAlarmAndTheEndOfMonitoringEndTheFullScreen() {
        var ui by mutableStateOf(connected)
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { ui }
        withControlsStaying {
            for ((name, interrupting) in listOf("alarm" to alarm, "test-alarm" to connected.copy(testAlarmSounding = true))) {
                compose.onNodeWithTag("home_fullscreen").performClick()
                compose.onNodeWithTag("home_fullscreen_state_line").assertExists()
                compose.mainClock.autoAdvance = false
                try {
                    InstrumentationRegistry.getInstrumentation().runOnMainSync { ui = interrupting }
                    compose.mainClock.advanceTimeByFrame()
                    assertGone("home_fullscreen_state_line")
                    compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
                    // No full screen during an alarm, so no button for it either.
                    assertGone("home_fullscreen")
                } finally {
                    compose.mainClock.autoAdvance = true
                }
                save("fullscreen-ended-by-$name")
                assertAlarmInReach(stateWhole = true, what = name)
                // Acknowledged, the home screen stays.
                compose.runOnIdle { ui = connected }
                compose.onNodeWithTag("home_state_tone").assertExists()
                assertGone("home_fullscreen_state_line")
            }
            compose.onNodeWithTag("home_fullscreen").performClick()
            compose.onNodeWithTag("home_fullscreen_state_line").assertExists()
            compose.runOnIdle { ui = MonitorUi() }
            assertGone("home_fullscreen_state_line")
            compose.onNodeWithTag("home_state_tone").assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.OFF))
            compose.runOnIdle { ui = connected }
            assertGone("home_fullscreen_state_line")
        }
    }

    /**
     * Issue #141, F6: the zoom stays when the full screen opens and closes, the same part of the
     * same picture, only larger. A double tap still zooms there and is no single tap. Issue #241:
     * the section in view is stored for the picture in the notification, whole when the picture
     * appears and as it changes, in the full screen as well.
     */
    @Test
    fun theZoomStaysWhenTheFullScreenOpensAndCloses() {
        val zoomStore = PictureZoomStore(context)
        zoomStore.clear()
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { connected }
        compose.waitUntil(UI_WAIT_MS) { zoomStore.load()?.section == ZoomSection() }
        compose.onNodeWithTag("video").performTouchInput { doubleClick(center) }
        compose.onNodeWithTag("video_zoom_reset").assertExists()
        compose.waitUntil(UI_WAIT_MS) { zoomStore.load()?.section?.scale == Zoom.DOUBLE_TAP_SCALE }
        val section = checkNotNull(zoomStore.load()).section
        assertEquals("zoomed on the middle: $section", 0.5f, section.centerX, CENTER_SLACK)
        assertEquals("zoomed on the middle: $section", 0.5f, section.centerY, CENTER_SLACK)
        compose.onNodeWithTag("home_fullscreen").performClick()
        compose.onNodeWithTag("home_fullscreen_state_line").assertExists()
        compose.onNodeWithTag("video_zoom_reset").assertExists()
        // A double tap in the full screen shows the whole picture again; the controls stay.
        compose.onNodeWithTag("home_fullscreen_controls").assertExists()
        compose.onNodeWithTag("video").performTouchInput { doubleClick(center) }
        assertGone("video_zoom_reset")
        compose.waitUntil(UI_WAIT_MS) { zoomStore.load()?.section?.isWhole == true }
        compose.onNodeWithTag("home_fullscreen_controls").assertExists()
        compose.onNodeWithTag("video").performTouchInput { doubleClick(center) }
        compose.onNodeWithTag("video_zoom_reset").assertExists()
        compose.runOnIdle { checkNotNull(backDispatcher).onBackPressed() }
        compose.onNodeWithTag("home_state_tone").assertExists()
        compose.onNodeWithTag("video_zoom_reset").assertExists()
    }

    /**
     * Issue #241: a zoom made before the video size is known is stored again once it is, so that
     * the notification does not stay whole. And F6: the zoom outlives a visit to another screen
     * (the settings, to switch the picture in the notification on): the home screen goes and comes
     * back with the same zoom, and the store keeps the section.
     */
    @Test
    fun theZoomOutlivesAnotherScreenAndLearnsTheVideoSize() {
        val zoomStore = PictureZoomStore(context)
        zoomStore.clear()
        val sized = SizedPlayer()
        testPlayer = sized
        try {
            screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { connected }
            compose.waitUntil(UI_WAIT_MS) { zoomStore.load()?.section == ZoomSection() }
            compose.onNodeWithTag("video").performTouchInput { doubleClick(center) }
            compose.waitUntil(UI_WAIT_MS) { zoomStore.load()?.section?.scale == Zoom.DOUBLE_TAP_SCALE }
            assertEquals("no video size yet", 0, checkNotNull(zoomStore.load()).videoWidth)

            compose.runOnIdle { sized.size = VideoSize(VIDEO_WIDTH, VIDEO_HEIGHT) }
            compose.waitUntil(UI_WAIT_MS) { zoomStore.load()?.videoWidth == VIDEO_WIDTH }
            val stored = checkNotNull(zoomStore.load())
            assertEquals(VIDEO_HEIGHT, stored.videoHeight)
            assertEquals("still the zoom", Zoom.DOUBLE_TAP_SCALE, stored.section.scale)

            compose.runOnIdle { homeShown = false }
            assertGone("video")
            compose.runOnIdle { homeShown = true }
            compose.onNodeWithTag("video_zoom_reset").assertExists()
            // Longer than the zoom rests before it is stored: nothing writes "whole".
            compose.mainClock.advanceTimeBy(SETTLE_MS)
            compose.waitForIdle()
            assertEquals("the store keeps the section", stored, zoomStore.load())
        } finally {
            // Nothing to release: it holds nothing.
            testPlayer = null
        }
    }

    /**
     * Issue #241: the holder of the zoom is replaced while the home screen stays (AppScreen does so
     * at every cold start, when the stored camera is loaded, and for another camera). A double tap
     * then zooms in the new holder, where it was tapped, and the section is stored.
     */
    @Test
    fun aNewHolderOfTheZoomTakesTheDoubleTap() {
        val zoomStore = PictureZoomStore(context)
        zoomStore.clear()
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { connected }
        compose.waitUntil(UI_WAIT_MS) { zoomStore.load()?.section == ZoomSection() }
        // Touched once before, so that the gesture handling has started with the first holder.
        compose.onNodeWithTag("video").performTouchInput { doubleClick(center) }
        compose.onNodeWithTag("video").performTouchInput { doubleClick(center) }
        assertGone("video_zoom_reset")
        compose.runOnIdle { zoomHolder++ }
        compose.waitForIdle()
        compose.onNodeWithTag("video").performTouchInput { doubleClick(Offset(width / 4f, height / 2f)) }
        compose.onNodeWithTag("video_zoom_reset").assertExists()
        compose.waitUntil(UI_WAIT_MS) { zoomStore.load()?.section?.scale == Zoom.DOUBLE_TAP_SCALE }
        val section = checkNotNull(zoomStore.load()).section
        assertTrue("zoomed left of the middle: $section", section.centerX < 0.5f - OFF_MIDDLE)
        assertEquals("at the height of the middle: $section", 0.5f, section.centerY, CENTER_SLACK)
    }

    /**
     * F8, F8a, issue #323: a camera with sound only, connected. The place of the picture says that
     * the camera sends none, before "Bild ist alt" (which cannot come without a picture track, but
     * the order is pinned here), on the home screen and in the full screen; in the small window
     * only the symbol, without words, as for every placeholder there.
     */
    @Test
    fun aCameraWithSoundOnlySaysSoInPlaceOfThePicture() {
        val none = context.getString(R.string.home_picture_none)
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { connected.copy(noPictureTrack = true, pictureOld = true) }
        fun words() = compose.onAllNodes(hasText(none) and hasAnyAncestor(hasTestTag("home_no_picture")), useUnmergedTree = true)
        words().assertCountEquals(1)
        compose.onAllNodes(hasText(context.getString(R.string.home_picture_old)), useUnmergedTree = true).assertCountEquals(0)
        save("picture-none")

        compose.onNodeWithTag("home_fullscreen").performClick()
        compose.onNodeWithTag("home_fullscreen_state_line").assertExists()
        words().assertCountEquals(1)
        save("picture-none-fullscreen")

        compose.runOnIdle { pictureInPicture = true }
        show(Look(PIP_WIDTH_DP, PIP_HEIGHT_DP))
        compose.onAllNodesWithTag("home_no_picture_symbol", useUnmergedTree = true).assertCountEquals(1)
        words().assertCountEquals(0)
        save("pip-picture-none")
    }

    /**
     * F8a, issue #242, review of PR 245: the window shows the zoom of the app and keeps its section.
     * Zoomed off the middle on the home screen, then shown in the window (240 x 135 dp), the same
     * holder of the zoom as in AppScreen: longer than the zoom rests before it is stored, the store
     * still has the same section (up to the rounding of the change of size), and the window has no
     * button to reset the zoom.
     */
    @Test
    fun theWindowKeepsTheStoredSectionOfTheZoom() {
        val zoomStore = PictureZoomStore(context)
        zoomStore.clear()
        zoomAboveTheLook = true
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { connected }
        compose.waitUntil(UI_WAIT_MS) { zoomStore.load()?.section == ZoomSection() }
        compose.onNodeWithTag("video").performTouchInput { doubleClick(Offset(width / 4f, height / 3f)) }
        compose.onNodeWithTag("video_zoom_reset").assertExists()
        compose.waitUntil(UI_WAIT_MS) { zoomStore.load()?.section?.scale == Zoom.DOUBLE_TAP_SCALE }
        val before = checkNotNull(zoomStore.load()).section
        assertTrue("zoomed off the middle: $before", before.centerX < 0.5f - OFF_MIDDLE)

        compose.runOnIdle { pictureInPicture = true }
        show(Look(PIP_WIDTH_DP, PIP_HEIGHT_DP))
        compose.onNodeWithTag("video").assertExists()
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        compose.waitForIdle()
        val after = checkNotNull(zoomStore.load()).section
        assertEquals("the same scale: $after", before.scale, after.scale, SECTION_SLACK)
        assertEquals("the same middle across: $after", before.centerX, after.centerX, SECTION_SLACK)
        assertEquals("the same middle down: $after", before.centerY, after.centerY, SECTION_SLACK)
        compose.onAllNodesWithTag("video_zoom_reset", useUnmergedTree = true).assertCountEquals(0)
    }

    /**
     * Issue #141: the controls of the full screen go after 5 seconds without a touch; the state line
     * stays. A single tap on the picture or beside it brings them back. With an accessibility
     * service on nothing goes, and during an outage they stay, with the state line in amber.
     */
    @Test
    fun theControlsGoAfterFiveSecondsButStayWithTalkBackAndDuringAnOutage() {
        var ui by mutableStateOf(connected)
        // The test's own UiAutomation can count as an accessibility service: here none is on.
        Accessibility.forTests = false
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { ui }
        compose.onNodeWithTag("home_fullscreen").performClick()
        compose.mainClock.autoAdvance = false
        try {
            compose.mainClock.advanceTimeBy(CONTROLS_MS - SECOND_MS)
            compose.onNodeWithTag("home_fullscreen_controls").assertExists()
            compose.mainClock.advanceTimeBy(2 * SECOND_MS)
            assertGone("home_fullscreen_controls")
            compose.onNodeWithTag("home_fullscreen_state_line").assertIsDisplayed()
            // A tap on the picture, once no second tap follows.
            compose.onNodeWithTag("video").performClick()
            compose.mainClock.advanceTimeBy(DOUBLE_TAP_WAIT_MS)
            compose.onNodeWithTag("home_fullscreen_controls").assertExists()
            // Another tap on the picture hides them again.
            compose.onNodeWithTag("video").performClick()
            compose.mainClock.advanceTimeBy(DOUBLE_TAP_WAIT_MS)
            assertGone("home_fullscreen_controls")
            // A tap beside the picture, in the black above it, brings them as well.
            val screen = bounds(SCREEN_TAG)
            val picture = bounds("video")
            compose.onRoot().performTouchInput { click(Offset(screen.center.x, (bounds("home_fullscreen_state_line").bottom + picture.top) / 2f)) }
            compose.mainClock.advanceTimeBy(DOUBLE_TAP_WAIT_MS)
            compose.onNodeWithTag("home_fullscreen_controls").assertExists()
            compose.mainClock.advanceTimeBy(CONTROLS_MS + SECOND_MS)
            assertGone("home_fullscreen_controls")

            // An accessibility service (TalkBack, Switch Access …): they come and stay.
            Accessibility.forTests = true
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("home_fullscreen_controls").assertExists()
            compose.mainClock.advanceTimeBy(3 * CONTROLS_MS)
            compose.onNodeWithTag("home_fullscreen_controls").assertExists()
            Accessibility.forTests = false

            // An outage: the controls stay, the state line says it in amber.
            InstrumentationRegistry.getInstrumentation().runOnMainSync { ui = interrupted }
            compose.mainClock.advanceTimeBy(3 * CONTROLS_MS)
            compose.onNodeWithTag("home_fullscreen_controls").assertExists()
            compose.onNodeWithTag("home_fullscreen_state").assertTextEquals(context.getString(R.string.card_interrupted))
            compose.onNodeWithTag("home_fullscreen_state_line").assert(SemanticsMatcher.expectValue(HomeStateTone, StateTone.WARNING))
            compose.onNode(hasText(context.getString(R.string.home_no_picture_lost))).assertExists()
        } finally {
            Accessibility.forTests = null
            compose.mainClock.autoAdvance = true
        }
        save("fullscreen-interrupted")
    }

    /**
     * Issue #141, review of PR 149: without a touch the controls come back with the click of an
     * accessibility service on the picture, named "show controls", and with any key.
     */
    @Test
    fun theControlsComeBackWithAKeyAndWithTheClickOfAService() {
        Accessibility.forTests = false
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { connected }
        compose.onNodeWithTag("home_fullscreen").performClick()
        compose.mainClock.autoAdvance = false
        try {
            compose.mainClock.advanceTimeBy(CONTROLS_MS + SECOND_MS)
            assertGone("home_fullscreen_controls")
            val show = context.getString(R.string.action_show_controls)
            val hide = context.getString(R.string.action_hide_controls)
            compose.onNodeWithTag("video").assert(clickLabel(show))
            compose.onNodeWithTag("video").performSemanticsAction(SemanticsActions.OnClick)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("home_fullscreen_controls").assertExists()
            compose.onNodeWithTag("video").assert(clickLabel(hide))

            compose.mainClock.advanceTimeBy(CONTROLS_MS + SECOND_MS)
            assertGone("home_fullscreen_controls")
            // A key, as a keyboard, a D-pad or a switch sends it, to the window as Android does.
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val view = checkNotNull(hostView)
                view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
                view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
            }
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("home_fullscreen_controls").assertExists()
        } finally {
            Accessibility.forTests = null
            compose.mainClock.autoAdvance = true
        }
    }

    /**
     * Issue #141, review of PR 149: with the controls hidden, a double tap beside the picture shows
     * them with its first tap; its second tap lands on mute and must not mute.
     */
    @Test
    fun theSecondTapOfADoubleTapThatBringsTheControlsMutesNothing() {
        Accessibility.forTests = false
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { connected }
        compose.onNodeWithTag("home_fullscreen").performClick()
        compose.mainClock.autoAdvance = false
        try {
            // Where mute stands while the controls are shown.
            compose.mainClock.advanceTimeBy(DOUBLE_TAP_WAIT_MS)
            val mute = bounds("home_mute").center
            compose.mainClock.advanceTimeBy(CONTROLS_MS + SECOND_MS)
            assertGone("home_fullscreen_controls")
            compose.onRoot().performTouchInput { click(mute) }
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("home_fullscreen_controls").assertExists()
            compose.onRoot().performTouchInput { click(mute) }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnUiThread { assertEquals("not muted", 1f, checkNotNull(player).volume) }
            // Once they have stood a double tap's time, mute takes its tap.
            compose.mainClock.advanceTimeBy(DOUBLE_TAP_WAIT_MS)
            compose.onRoot().performTouchInput { click(mute) }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnUiThread { assertEquals("muted", 0f, checkNotNull(player).volume) }
        } finally {
            Accessibility.forTests = null
            compose.mainClock.autoAdvance = true
        }
    }

    /**
     * Issue #141, review of PR 149: a tap on "full screen" in the very frame an alarm arrives opens
     * no full screen, neither during the alarm nor after "acknowledge alarm" by itself.
     */
    @Test
    fun aTapForTheFullScreenInTheFrameOfAnAlarmIsDropped() {
        var ui by mutableStateOf(connected)
        screen(Look(PHONE_WIDTH_DP, PHONE_HEIGHT_DP)) { ui }
        withControlsStaying {
            // The click of the button as it stood before the alarm, in the frame the alarm comes.
            val click = checkNotNull(compose.onNodeWithTag("home_fullscreen").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                ui = alarm
                click()
            }
            compose.onNodeWithTag("home_acknowledge").assertExists()
            assertGone("home_fullscreen_state_line")
            compose.runOnIdle { ui = connected }
            compose.onNodeWithTag("home_state_tone").assertExists()
            assertGone("home_fullscreen_state_line")
        }
    }

    /**
     * Issue #141, review of PR 149: zoomed in the full screen in landscape, "whole picture" stands
     * below the state line, not under it.
     */
    @Test
    fun inTheFullScreenTheWholePictureButtonStandsBelowTheStateLine() {
        var ui by mutableStateOf(connected)
        screen(Look(LANDSCAPE_WIDTH_DP, LANDSCAPE_HEIGHT_DP)) { ui }
        withControlsStaying {
            compose.onNodeWithTag("home_fullscreen").performClick()
            compose.onNodeWithTag("video").performTouchInput { doubleClick(center) }
            compose.onNodeWithTag("video_zoom_reset").assertIsDisplayed()
            assertTrue(
                "whole picture below the state line",
                bounds("video_zoom_reset").top >= bounds("home_fullscreen_state_line").bottom,
            )
            save("fullscreen-landscape-zoomed")
            // Still there with a warning, when the line is amber.
            compose.runOnIdle { ui = interrupted }
            assertTrue(
                "whole picture below the amber line",
                bounds("video_zoom_reset").top >= bounds("home_fullscreen_state_line").bottom,
            )
            save("fullscreen-landscape-zoomed-interrupted")
        }
    }

    private fun clickLabel(label: String) =
        SemanticsMatcher("click is named $label") { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }

    /** Runs [block] with an accessibility service counted as on: the controls of the full screen stay. */
    private fun withControlsStaying(block: () -> Unit) {
        Accessibility.forTests = true
        try {
            block()
        } finally {
            Accessibility.forTests = null
        }
    }

    private fun assertGone(tag: String) {
        assertTrue("$tag is gone", compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty())
    }

    /** The one view the player draws the picture into. */
    private fun playerView(): PlayerView {
        var found: PlayerView? = null
        compose.runOnIdle {
            fun search(view: View) {
                if (view is PlayerView) found = view
                if (view is ViewGroup) for (index in 0 until view.childCount) search(view.getChildAt(index))
            }
            search(checkNotNull(hostView).rootView)
        }
        return checkNotNull(found) { "a view of the picture" }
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
     * Issue #264 (screens check of PR 296): the cause below the state was divided inside a word
     * ("fehlgeschlagen") beside the symbol, in German on a phone 320 dp wide at twice the font.
     * Where a word of the cause does not fit beside the symbol, the symbol stands above the texts.
     */
    @Test
    fun theCauseBelowTheStateBreaksBetweenWords() {
        var ui by mutableStateOf(alarm)
        for ((locale, cause) in listOf(Locale.GERMAN to R.string.cause_player_error, DUTCH to R.string.cause_authentication_failed)) {
            val words = resources(locale)
            val look = Look(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, fontScale = 2f, locale = locale)
            if (locale == Locale.GERMAN) screen(look) { ui } else show(look)
            compose.runOnIdle { ui = alarm.copy(stateText = words.getString(R.string.card_alarm), stateCause = words.getString(cause)) }
            compose.waitForIdle()
            assertBreaksBetweenWords(ui.stateCause, compose.onNodeWithTag("home_state_detail").fetchSemanticsNode())
            val symbol = bounds("home_state_icon", unmerged = true)
            val detail = bounds("home_state_detail")
            assertTrue("${locale.toLanguageTag()}: the symbol stands above the cause: $symbol, $detail", symbol.bottom <= detail.top)
            // F8: the first line of the state stays in view above the acknowledge.
            assertAlarmInReach(stateWhole = false, stateStart = true, what = "cause-font2-${locale.toLanguageTag()}")
            save("cause-font2-${locale.toLanguageTag()}")
        }
    }

    /**
     * Issue #264, review of PR 297 round 2: a cause with a word too long to stand beside the symbol
     * moves the symbol above the texts only where the symbol, the camera's name and the first line
     * of the state then still stand above the buttons at the bottom; the limit is measured, with
     * the gesture bar and the font. German at twice the font with "fehlgeschlagen", status and
     * gesture bar of 24 dp. Android scales large text less than small text: at twice the font the
     * state's line is about 54 dp high and the name's 36 dp, so the stack with the symbol above
     * needs about 184 dp, with a name of two lines about 220 dp; the view keeps at least two fifths
     * of the room between the bars. Beside at 320 x 520 dp (163 dp), above at 320 x 620 dp
     * (203 dp), beside there again with a name of two lines; on the phone of 320 x 568 dp (182 dp,
     * at the limit) either form, at 1.5 beside, as the word fits there. The first line of the
     * state stays in view in all of them.
     */
    @Test
    fun theSymbolMovesAboveOnlyWhereTheStateStaysInView() {
        val words = resources(Locale.GERMAN)
        val ui = alarm.copy(stateText = words.getString(R.string.card_alarm), stateCause = words.getString(R.string.cause_player_error))
        val bars = WindowInsets(top = STATUS_BAR_DP.dp, bottom = STATUS_BAR_DP.dp)
        /** [above]: the symbol must stand above (true), beside (false), or either at the limit (null). */
        class Case(val name: String, val heightDp: Int, val font: Float, val cameraName: String, val above: Boolean?, val widthDp: Int = SMALL_WIDTH_DP)
        val twoLines = "Kinderzimmer oben am Fenster links"
        val cases = listOf(
            Case("320x520-font2", 520, 2f, "Nursery", above = false),
            Case("320x568-font2", 568, 2f, "Nursery", above = null),
            Case("320x568-font1.5", 568, 1.5f, "Nursery", above = false),
            Case("320x620-font2", 620, 2f, "Nursery", above = true),
            Case("320x620-font2-two-line-name", 620, 2f, twoLines, above = false),
            // Round 3: a low wide window (a tablet or foldable in landscape split) has no top bar;
            // the card starts below the row of the symbols, so the symbol always stays beside.
            // 800 x 440 and 800 x 479 dp are low as well (wide, and under 480 dp high): the same
            // rule, beside.
            Case("800x460-font2", 460, 2f, "Nursery", above = false, widthDp = 800),
        )
        screen(Look(cases.first().widthDp, cases.first().heightDp, cases.first().font, Locale.GERMAN, bars)) { ui }
        val failures = mutableListOf<String>()
        for (case in cases) {
            compose.runOnIdle { camera = nursery.copy(settings = nursery.settings.copy(name = case.cameraName)) }
            show(Look(case.widthDp, case.heightDp, case.font, Locale.GERMAN, bars))
            save("symbol-${case.name}")
            val symbol = bounds("home_state_icon", unmerged = true)
            val state = bounds("home_state")
            val above = symbol.bottom <= state.top
            val beside = symbol.right <= state.left
            if (case.above == true && !above) failures += "${case.name}: the symbol $symbol does not stand above the state $state"
            if (case.above == false && !beside) failures += "${case.name}: the symbol $symbol does not stand beside the state $state"
            if (case.cameraName == twoLines) {
                val title = compose.onNodeWithTag("home_title").fetchSemanticsNode()
                if (layout(title).lineCount < 2) failures += "${case.name}: the camera's name takes ${layout(title).lineCount} line, the case needs two"
            }
            runCatching { assertAlarmInReach(stateStart = true, what = case.name) }.onFailure { failures += "${case.name}: ${it.message}" }
        }
        compose.runOnIdle { camera = nursery }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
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
        largeFontOnASmallPhone(Locale.GERMAN, "portrait-large-font-alarm")
    }

    /** The same in Spanish (issue #228), whose words are often longer than the English ones. */
    @Test
    fun inSpanishALargeFontOnASmallPhoneKeepsTheButtonsWholeAndInReach() {
        largeFontOnASmallPhone(SPANISH, "portrait-large-font-alarm-es")
    }

    /** The same in Dutch (issue #228), whose compound words can be long. */
    @Test
    fun inDutchALargeFontOnASmallPhoneKeepsTheButtonsWholeAndInReach() {
        largeFontOnASmallPhone(DUTCH, "portrait-large-font-alarm-nl")
    }

    /** The same in Polish (issue #228), whose words are often long ("Monitorowanie"). */
    @Test
    fun inPolishALargeFontOnASmallPhoneKeepsTheButtonsWholeAndInReach() {
        largeFontOnASmallPhone(POLISH, "portrait-large-font-alarm-pl")
    }

    /** The same in Brazilian Portuguese (issue #228), whose words are often longer than the English ones. */
    @Test
    fun inPortugueseALargeFontOnASmallPhoneKeepsTheButtonsWholeAndInReach() {
        largeFontOnASmallPhone(PORTUGUESE, "portrait-large-font-alarm-pt-BR")
    }

    /** The same in French (issue #228), with "Arrêter l’alarme" and its no-break spaces. */
    @Test
    fun inFrenchALargeFontOnASmallPhoneKeepsTheButtonsWholeAndInReach() {
        largeFontOnASmallPhone(Locale.FRENCH, "portrait-large-font-alarm-fr")
    }

    /** The same in Italian (issue #228), whose words are often longer than the English ones. */
    @Test
    fun inItalianALargeFontOnASmallPhoneKeepsTheButtonsWholeAndInReach() {
        largeFontOnASmallPhone(ITALIAN, "portrait-large-font-alarm-it")
    }

    private fun largeFontOnASmallPhone(locale: Locale, picture: String) {
        val localeResources = resources(locale)
        screen(Look(SMALL_WIDTH_DP, SMALL_HEIGHT_DP, fontScale = 2f, locale = locale)) {
            alarm.copy(stateText = localeResources.getString(R.string.card_alarm), stateCause = localeResources.getString(R.string.cause_no_data))
        }
        save(picture)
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
        val acknowledgeWords = localeResources.getString(R.string.action_acknowledge)
        assertBreaksBetweenWords(acknowledgeWords, acknowledgeLabel(acknowledgeWords))
        for (label in listOf(R.string.action_mute, R.string.action_stop)) {
            val words = localeResources.getString(label)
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
     * ([stateStart]). Mute and stop ([buttons]; with monitoring off, the start) stand below it, or
     * follow the content above it and come into view by scrolling, uncovered.
     */
    private fun assertAlarmInReach(
        bottomDp: Int = 0,
        stateWhole: Boolean = false,
        stateStart: Boolean = false,
        what: String = "",
        buttons: List<String> = listOf("home_mute", "home_stop"),
    ) {
        val viewTop = viewTop()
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

    /** Below the top bar, or in a low window without one (issue #141), below the bars of the phone. */
    private fun viewTop(): Float {
        val bar = compose.onAllNodesWithTag("home_top_bar").fetchSemanticsNodes()
        return bar.singleOrNull()?.boundsInRoot?.bottom ?: (bounds(SCREEN_TAG).top + look.insets.getTop(Density(density)))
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
            aboveTheLook = remember(zoomHolder) { PictureZoom() }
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
                // Issue #161: the smallest width of a window of this look, which says whether it is large.
                val baseConfiguration = resources?.configuration ?: LocalConfiguration.current
                val configuration = remember(baseConfiguration, now) {
                    Configuration(baseConfiguration).apply { smallestScreenWidthDp = minOf(now.widthDp, now.heightDp) }
                }
                CompositionLocalProvider(
                    LocalDensity provides Density(densityOf(now), now.fontScale),
                    LocalContext provides localized,
                    LocalConfiguration provides configuration,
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
    /** Android's back of the screen under test, and its view, as the screen sees them. */
    private var backDispatcher: OnBackPressedDispatcher? = null
    private var hostView: View? = null
    private var player: Player? = null

    /** Issue #241: a player of the test's own instead of the silent one, and whether the home screen is there. */
    private var testPlayer: Player? = null
    private var homeShown by mutableStateOf(true)

    /** Issue #241: a new value gives the home screen a new holder of the zoom, as another camera does in AppScreen. */
    private var zoomHolder by mutableStateOf(0)

    /**
     * F8a: the holder of the zoom lives above the look, so that another look (the small window)
     * keeps it, as AppScreen keeps it when the activity goes into the window.
     */
    private var zoomAboveTheLook = false
    private var aboveTheLook: PictureZoom? = null

    @Composable
    private fun home(ui: MonitorUi) {
        backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        hostView = LocalView.current
        val base = LocalContext.current
        val exo: Player = remember { ExoPlayer.Builder(base).build() }
        DisposableEffect(exo) { onDispose { exo.release() } }
        player = exo
        // Kept above the home screen, as AppScreen keeps it while another screen is open.
        val kept = if (zoomAboveTheLook) checkNotNull(aboveTheLook) else remember(zoomHolder) { PictureZoom() }
        if (!homeShown) return
        HomeScreen(
            controller = testPlayer ?: exo,
            camera = camera,
            cameraLoaded = true,
            credentialsLost = false,
            ui = ui,
            keepScreenOn = false,
            pictureInPicture = pictureInPicture,
            onStart = { },
            onStop = { },
            onAcknowledge = { acknowledged++ },
            onDismissNotice = { noticesDismissed++ },
            onDismissEnded = { },
            onOpenCamera = { },
            onOpenSettings = { },
            pictureZoom = kept,
            cameraChoices = choices,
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

    /**
     * Saves the screen while the camera's name is held pressed, its highlight drawn, and lets go
     * without a tap (the press is cancelled). The press of a row in scrolling content is shown
     * after a short wait, which the clock passes.
     */
    private fun savePressed(name: String) {
        compose.onNodeWithTag("home_choose_camera").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(PRESS_SHOWN_MS)
        compose.waitForIdle()
        save(name)
        compose.onNodeWithTag("home_choose_camera").performTouchInput { cancel() }
        compose.waitForIdle()
    }

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    /** Issue #241: a player that plays nothing and says the video size it is given. */
    @OptIn(UnstableApi::class)
    private class SizedPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var size: VideoSize = VideoSize.UNKNOWN
            set(value) {
                field = value
                invalidateState()
            }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().add(Player.COMMAND_GET_TRACKS).build())
            .setVideoSize(size)
            .build()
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
        /** With the cause of the language whose longest word is longest, not "No data". */
        val longCause: Boolean = false,
    )

    /**
     * The cause of an alarm, in the language of [words], whose longest word is the longest
     * (German "fehlgeschlagen", Dutch "gebruikersnaam"): issue #264, such a word may move the
     * symbol above the state.
     */
    private fun longestWordCause(words: android.content.res.Resources): Int =
        ALARM_CAUSES.maxBy { id -> words.getString(id).split(' ', '\u00a0').maxOf { it.length } }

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
        // Issue #228: Spanish in the smallest windows, where only the acknowledge has to fit.
        Window("300x300-font2-es", 300, 300, 2f, SPANISH, StateRoom.NONE),
        Window("200x190-font2-es", 200, 190, 2f, SPANISH, StateRoom.NONE),
        Window("300x300-font2-nl", 300, 300, 2f, DUTCH, StateRoom.NONE),
        Window("200x190-font2-nl", 200, 190, 2f, DUTCH, StateRoom.NONE),
        // Issue #228: Polish in the same smallest windows.
        Window("300x300-font2-pl", 300, 300, 2f, POLISH, StateRoom.NONE),
        Window("200x190-font2-pl", 200, 190, 2f, POLISH, StateRoom.NONE),
        // Issue #228: Brazilian Portuguese in the same smallest windows.
        Window("300x300-font2-pt-BR", 300, 300, 2f, PORTUGUESE, StateRoom.NONE),
        Window("200x190-font2-pt-BR", 200, 190, 2f, PORTUGUESE, StateRoom.NONE),
        // French in the same two windows.
        Window("300x300-font2-fr", 300, 300, 2f, Locale.FRENCH, StateRoom.NONE),
        Window("200x190-font2-fr", 200, 190, 2f, Locale.FRENCH, StateRoom.NONE),
        Window("300x300-font2-it", 300, 300, 2f, ITALIAN, StateRoom.NONE),
        Window("200x190-font2-it", 200, 190, 2f, ITALIAN, StateRoom.NONE),
        // Issue #264, review of PR 297: a cause with a long word, which moves the symbol above the
        // state where the symbol, the name and the first line of the state then still stand above
        // the buttons, and leaves it beside where they would not (which form, see
        // theSymbolMovesAboveOnlyWhereTheStateStaysInView); the first line of the state stays in
        // view above the acknowledge in both.
        Window("732x330-font2-de-long-cause", 732, 330, 2f, Locale.GERMAN, StateRoom.START, longCause = true),
        Window("320x400-font2-de-long-cause", 320, 400, 2f, Locale.GERMAN, StateRoom.START, longCause = true),
        Window("320x560-font2-de-long-cause", 320, 560, 2f, Locale.GERMAN, StateRoom.START, longCause = true),
    ) + listOf(Locale.ENGLISH, Locale.GERMAN, SPANISH, Locale.FRENCH, ITALIAN, DUTCH, POLISH, PORTUGUESE).map { locale ->
        Window("320x600-font2-${locale.toLanguageTag()}-long-cause", 320, 600, 2f, locale, StateRoom.START, longCause = true)
    }

    /** Connected and heard, as the service writes it, with the battery and three quiet minutes. */
    private val connected = MonitorUi(
        state = WatchdogState.CONNECTED,
        stateText = context.getString(R.string.watchdog_connected),
        levelDbfs = -45,
        battery = BatteryNow(64, onCharger = false),
        quietMinutes = 3,
    )

    /** An outage while monitoring runs, before its alarm. */
    private val interrupted = MonitorUi(
        state = WatchdogState.INTERRUPTED,
        stateText = context.getString(R.string.card_interrupted),
        stateCause = context.getString(R.string.cause_no_data),
        battery = BatteryNow(64, onCharger = false),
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

    private val nursery = Camera(
        id = "home-layout-test",
        settings = CameraSettings(name = "Nursery", mainUrl = "rtsp://192.0.2.10:554/stream1"),
        // The credentials of the test camera of `e2e/start-camera.sh`, at a documentation address.
        credentials = Credentials("tester", "secret"),
    )

    /** The camera on the screen under test; a test may give it a longer name. */
    private var camera by mutableStateOf(nursery)

    private companion object {
        const val SCREEN_TAG = "test_screen"

        /** Issue #241: the section is stored once the zoom rested a moment. */
        const val UI_WAIT_MS = 5_000L

        /** A double tap in the middle hits it within a pixel. */
        const val CENTER_SLACK = 0.01f

        /** The section of the zoom after a change of size: the same up to the rounding of floats. */
        const val SECTION_SLACK = 0.001f
        const val VIDEO_WIDTH = 640

        /** A double tap at a quarter of the width zooms clearly off the middle (to about 0.35). */
        const val OFF_MIDDLE = 0.05f
        const val VIDEO_HEIGHT = 360

        /** Well past the rest of the zoom before it is stored (0.3 s). */
        const val SETTLE_MS = 1_000L

        /** F8a: a small window of picture-in-picture, 16:9, and what it must not show. */
        const val PIP_WIDTH_DP = 240
        const val PIP_HEIGHT_DP = 135
        const val PIXEL_SLACK = 2f
        val NOT_IN_THE_WINDOW = listOf(
            "home_mute", "home_stop", "home_start", "home_setup_camera", "home_acknowledge", "home_fullscreen",
            "home_top_bar", "home_bar_actions", "home_state", "home_state_tone", "home_chip_battery", "home_chip_quiet",
            "home_fullscreen_state_line", "home_fullscreen_controls", "video_zoom_reset",
        )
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

        /** Issue #141: how much of the height of a phone in landscape the picture takes at least, and with the gesture bar. */
        const val MIN_LOW_PICTURE_SHARE = 0.68f
        const val GESTURE_BAR_PICTURE_SHARE = 0.75f

        /** Landscape split screen, and a tablet in landscape; the right column of two keeps 300 dp. */
        const val SPLIT_LOW_HEIGHT_DP = 300
        const val TABLET_WIDTH_DP = 1280
        const val TABLET_HEIGHT_DP = 800
        const val MIN_RIGHT_COLUMN_DP = 300

        /**
         * Issue #161: the tablet of the store pictures (2560 x 1440 px at 320 dpi), a large tablet
         * upright, the least width of two columns, the column of one, and the edge of the screen.
         */
        const val STORE_TABLET_HEIGHT_DP = 720
        const val LARGE_UPRIGHT_WIDTH_DP = 1000
        const val LARGE_UPRIGHT_HEIGHT_DP = 1500
        const val TWO_COLUMNS_MIN_WIDTH_DP = 560
        const val READING_COLUMN_DP = 840
        const val EDGE_DP = 16

        /** Issue #141: the controls of the full screen stay this long; a single tap counts after a double tap's wait. */
        const val CONTROLS_MS = 5_000L
        const val SECOND_MS = 1_000L
        const val DOUBLE_TAP_WAIT_MS = 500L
        /** A phone 360 dp wide, 800 dp high (the outer screen of a foldable, many small phones). */
        const val MEDIUM_PHONE_HEIGHT_DP = 800

        /** The least size of a touch target. */
        const val MIN_TOUCH_DP = 48

        /**
         * Issue #329: the most room between the box of the camera's name and the box of the state.
         * The arrow of a choosable name is 24 dp high, 2 dp more than the name at the usual font;
         * before the fix the row of 48 dp put 14 dp there.
         */
        const val MAX_NAME_GAP_DP = 3f

        /** Review of PR 342: a tap this many pixels inside an edge of the name's row. */
        const val EDGE_TAP_PX = 2f

        /** Past the wait before a press in scrolling content shows, and its highlight grown. */
        const val PRESS_SHOWN_MS = 1_000L

        /** Issue #329: a window in landscape low enough for the compact state card. */
        const val LOW_NAME_HEIGHT_DP = 360

        const val SMALL_WIDTH_DP = 320

        /** How far a font size read from the drawn words may be off by rounding of their widths. */
        const val SIZE_SLACK_SP = 0.1f
        const val SMALL_HEIGHT_DP = 640

        /** O13: the phone of the store pictures, 1080 x 1920 px at 420 dpi. */
        const val STORE_PHONE_WIDTH_DP = 411
        const val STORE_PHONE_HEIGHT_DP = 731

        /** The eight languages of the app (values, values-de, values-es, ...). */
        val APP_LOCALES: List<Locale> = listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR").map(Locale::forLanguageTag)
        /** Issue #228: the app's texts in Spanish (values-es). */
        val SPANISH: Locale = Locale.forLanguageTag("es")
        /** Issue #228: the app's texts in Dutch (values-nl). */
        val DUTCH: Locale = Locale.forLanguageTag("nl")

        /** The causes an alarm can name, of a connection that failed or broke off (F21, F22a). */
        val ALARM_CAUSES = listOf(
            R.string.cause_connect_timeout,
            R.string.cause_no_data,
            R.string.cause_no_audio,
            R.string.cause_player_error,
            R.string.cause_authentication_failed,
            R.string.cause_no_audio_track,
            R.string.cause_local_network_permission,
            R.string.cause_certificate_changed,
            R.string.cause_tls_failed,
        )
        /** Issue #228: the app's texts in Polish (values-pl). */
        val POLISH: Locale = Locale.forLanguageTag("pl")
        /** Issue #228: the app's texts in Brazilian Portuguese (values-pt-rBR). */
        val PORTUGUESE: Locale = Locale.forLanguageTag("pt-BR")
        /** Issue #228: the app's texts in Italian (values-it). */
        val ITALIAN: Locale = Locale.forLanguageTag("it")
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
