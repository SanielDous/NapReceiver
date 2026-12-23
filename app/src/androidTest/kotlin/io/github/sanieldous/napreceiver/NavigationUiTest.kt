package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.ui.NapDarkColors
import io.github.sanieldous.napreceiver.ui.StepGraphicMoving
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #114, navigation B: the home screen is the one main screen. The symbols in its top bar
 * open the camera screen and the settings above it, the pages of the settings open above their list,
 * "Diagnostics" opens the log, and back leads the same way home. The settings are locked while a real alarm sounds, not during the test
 * alarm. Edge to edge, the buttons at the bottom end above the bar of Android.
 */
@RunWith(AndroidJUnit4::class)
class NavigationUiTest {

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
    }

    @After
    fun tearDown() {
        try {
            instrumentation.runOnMainSync {
                MonitorMode.alarmSounding = false
                MonitorMode.testAlarmSounding = false
                MonitorMode.state = WatchdogState.OFF
            }
            scenario?.close()
        } finally {
            clear()
            // The tests of the setup begin a first start; the other tests begin on the home screen.
            SetupMarker(context).finished = true
            DeviceChecks.fixedForTests = null
        }
    }

    /** The two symbols are named for TalkBack, open their screens, and back leads home. */
    @Test
    fun theSymbolsOpenTheirScreensAndBackLeadsHome() {
        open()
        waitForTag("home_camera")
        compose.onNodeWithTag("home_camera")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_camera))))
        compose.onNodeWithTag("home_settings")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.action_settings))))

        // Camera, and back with Android's back.
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_screen")
        systemBack()
        waitForTag("home_state")
        waitUntilGone("camera_screen")

        // Settings, and back with the arrow at the top and with Android's back.
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_back")
        compose.onNodeWithTag("settings_back").performClick()
        waitForTag("home_state")
        waitUntilGone("settings_back")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_back")
        systemBack()
        waitForTag("home_state")
        waitUntilGone("settings_back")
    }

    /**
     * Issue #142: the log opens from the page "Diagnostics" of the settings and leads back there;
     * back from the page leads to the list of the settings, and from there home.
     */
    @Test
    fun theLogOpensFromTheSettings() {
        open()
        compose.openSetting("settings_log_view").performClick()
        waitForTag("log_screen")
        compose.onNodeWithTag("log_back").performClick()
        waitForTag("settings_log_view")
        waitUntilGone("log_screen")
        compose.onNodeWithTag("settings_log_view").performScrollTo().performClick()
        waitForTag("log_screen")
        systemBack()
        waitForTag("settings_log_view")
        systemBack()
        waitForTag("settings_back")
        waitUntilGone("settings_page_back")
        systemBack()
        waitForTag("home_state")
        waitUntilGone("settings_back")
    }

    /**
     * O2b, issue #262: the licences open from the list of the settings, in the app, and lead back
     * there with the arrow and with Android's back; from the list back leads home.
     */
    @Test
    fun theLicencesOpenFromTheSettings() {
        open()
        compose.openSetting("settings_licences").performClick()
        waitForTag("licences_screen")
        compose.onNodeWithTag("licences_back").performClick()
        waitForTag("settings_licences")
        waitUntilGone("licences_screen")
        compose.onNodeWithTag("settings_licences").performScrollTo().performClick()
        waitForTag("licences_screen")
        systemBack()
        waitForTag("settings_licences")
        waitUntilGone("licences_screen")
        systemBack()
        waitForTag("home_state")
        waitUntilGone("settings_back")
    }

    /**
     * While a real alarm sounds the settings are locked, and TalkBack hears why; the camera screen
     * stays within reach. The test alarm locks nothing.
     */
    @Test
    fun theSettingsAreLockedDuringAnAlarmButNotDuringATestAlarm() {
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").assertIsEnabled()

        instrumentation.runOnMainSync { MonitorMode.alarmSounding = true }
        waitForTag("home_acknowledge")
        compose.onNodeWithTag("home_settings")
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.home_settings_locked)))
        compose.onNodeWithTag("home_camera").assertIsEnabled()

        instrumentation.runOnMainSync {
            MonitorMode.alarmSounding = false
            MonitorMode.testAlarmSounding = true
        }
        compose.waitUntil(UI_WAIT_MS) {
            runCatching { compose.onNodeWithTag("home_settings").assertIsEnabled() }.isSuccess
        }
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_back")
    }

    /**
     * Edge to edge: the app is drawn behind the bars of Android, but the symbols at the top stand
     * below the status bar, and the button at the bottom ends above the navigation bar or gesture
     * bar, on the home screen and at the end of the settings.
     */
    @Test
    fun theButtonsKeepClearOfTheBarsOfAndroid() {
        open()
        waitForTag("home_setup_camera")
        var top = 0
        var bottom = 0
        var height = 0
        checkNotNull(scenario).onActivity { activity ->
            val view = activity.window.decorView
            val insets = checkNotNull(ViewCompat.getRootWindowInsets(view))
                .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            top = insets.top
            bottom = insets.bottom
            height = view.height
        }
        assertTrue("the emulator has a status bar", top > 0)
        assertTrue("the emulator has a navigation bar", bottom > 0)
        val limit = height - bottom + 1f

        val camera = compose.onNodeWithTag("home_camera").fetchSemanticsNode().boundsInWindow
        assertTrue("the camera symbol below the status bar: $camera, bar $top", camera.top >= top - 1f)
        val setUp = compose.onNodeWithTag("home_setup_camera").fetchSemanticsNode().boundsInWindow
        assertTrue("the button above the navigation bar: $setUp, window $height, bar $bottom", setUp.bottom <= limit)

        val reset = compose.openSetting("settings_reset_all").fetchSemanticsNode().boundsInWindow
        assertTrue("the last button of the settings above the navigation bar: $reset", reset.bottom <= limit)
    }

    /**
     * An alarm that begins while the settings slide in brings the home screen in the frame the app
     * sees it: the button to acknowledge is there, nothing of the settings is left, and the home
     * screen is new content without a transition, not the one fading out.
     */
    @Test
    fun anAlarmDuringTheWayIntoTheSettingsBringsTheHomeScreenAtOnce() {
        open()
        waitForTag("home_settings")
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("home_settings").performClick()
            advanceUntil("the settings slide in") { count("settings_back") == 1 && count("screen_area") == 2 }
            alarmMidway()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        sameHomeWhenTheAlarmEnds()
    }

    /** The same on the way back from the settings, while the home screen fades in. */
    @Test
    fun anAlarmDuringTheWayBackFromTheSettingsBringsTheHomeScreenAtOnce() {
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_back")
        waitUntilCount("screen_area", 1)
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("settings_back").performClick()
            advanceUntil("the home screen fades in") { count("home_state") == 1 && count("screen_area") == 2 }
            alarmMidway()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        sameHomeWhenTheAlarmEnds()
    }

    /**
     * Issue #114, settings A: an alarm that begins while a page of the settings stands open, with
     * "Advanced" open, brings the home screen in the frame the app sees it, as from the list; the
     * next visit of the settings begins on the list.
     */
    @Test
    fun anAlarmOnAPageOfTheSettingsBringsTheHomeScreenAtOnce() {
        open()
        compose.openSetting("settings_reconnect_delay")
        waitUntilCount("screen_area", 1)
        compose.mainClock.autoAdvance = false
        try {
            alarmMidway()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        sameHomeWhenTheAlarmEnds()
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_back")
        assertEquals("the list, not the page", 0, count("settings_page_back"))
    }

    /** The same while a page of the settings slides in above their list. */
    @Test
    fun anAlarmDuringTheWayIntoAPageOfTheSettingsBringsTheHomeScreenAtOnce() {
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_group_alarm")
        waitUntilCount("screen_area", 1)
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("settings_group_alarm").performClick()
            advanceUntil("the page slides in") { count("settings_page_back") == 1 && count("screen_area") == 2 }
            alarmMidway()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        sameHomeWhenTheAlarmEnds()
    }

    /** The same while a page of the settings goes back to their list. */
    @Test
    fun anAlarmDuringTheWayBackFromAPageOfTheSettingsBringsTheHomeScreenAtOnce() {
        open()
        compose.openSetting("settings_grace")
        waitUntilCount("screen_area", 1)
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("settings_page_back").performClick()
            advanceUntil("the list comes back") { count("settings_back") == 1 && count("screen_area") == 2 }
            alarmMidway()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        sameHomeWhenTheAlarmEnds()
    }

    /**
     * A back gesture that began on a page of the settings keeps its handler when an alarm brings the
     * home screen: let go, it changes nothing, and the app stays in front.
     */
    @Test
    fun aBackGestureOnAPageLetGoDuringAnAlarmKeepsTheAppInFront() {
        open()
        compose.openSetting("settings_grace")
        gesture(progress = 0.5f)
        alarm(true)
        waitForTag("home_acknowledge")
        systemBack()
        settle(SETTLE_MS)
        assertEquals(Lifecycle.State.RESUMED, checkNotNull(scenario).state)
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
        assertEquals(0, count("settings_page_back") + count("settings_back"))
    }

    /** The same during the search, with the keyboard open: the field goes at once, and the keyboard with it. */
    @Test
    fun anAlarmDuringTheSearchBringsTheHomeScreenAtOnce() {
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_search")
        compose.onNodeWithTag("settings_search").performClick()
        waitForTag("settings_search_field")
        compose.onNodeWithTag("settings_search_field").performTextInput("alarm")
        waitForTag("settings_search_result_grace")
        // The keyboard comes with the field, where the emulator shows one.
        runCatching { compose.waitUntil(UI_WAIT_MS) { keyboardShown() } }
        waitUntilCount("screen_area", 1)
        compose.mainClock.autoAdvance = false
        try {
            alarmMidway()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitUntil(UI_WAIT_MS) { !keyboardShown() }
        sameHomeWhenTheAlarmEnds()
    }

    /**
     * Predictive back on a page of the settings: the page shrinks while the gesture is drawn; let
     * go, it leads to the list, and from there home. Needs animations on in Android.
     */
    @Test
    fun aBackGestureOnAPageLeadsToTheListOfTheSettings() {
        val scale = shell("settings get global animator_duration_scale").trim()
        shell("settings put global animator_duration_scale 1")
        try {
            open()
            compose.openSetting("settings_grace")
            waitUntilCount("screen_area", 1)
            val whole = compose.onNodeWithTag("screen_area").fetchSemanticsNode().boundsInRoot.width

            gesture(progress = 0.5f)
            compose.waitUntil(UI_WAIT_MS) { width() < whole * 0.97f }
            systemBack()
            waitForTag("settings_back")
            waitUntilGone("settings_page_back")
            compose.waitUntil(UI_WAIT_MS) { abs(width() - whole) < 1f }
            systemBack()
            waitForTag("home_state")
            waitUntilGone("settings_back")
        } finally {
            shell("settings put global animator_duration_scale ${scale.takeIf { it.toFloatOrNull() != null } ?: "1"}")
        }
    }

    /**
     * Predictive back: while the gesture is drawn the settings shrink; a gesture that is taken back
     * leaves them whole and open. Let go, it leads home. Needs animations on in Android.
     */
    @Test
    fun aBackGestureThatIsTakenBackLeavesTheSettingsWhole() {
        val scale = shell("settings get global animator_duration_scale").trim()
        shell("settings put global animator_duration_scale 1")
        try {
            open()
            waitForTag("home_settings")
            compose.onNodeWithTag("home_settings").performClick()
            waitForTag("settings_back")
            waitUntilCount("screen_area", 1)
            val whole = compose.onNodeWithTag("screen_area").fetchSemanticsNode().boundsInRoot.width

            gesture(progress = 0.5f)
            compose.waitUntil(UI_WAIT_MS) { width() < whole * 0.97f }
            onDispatcher { it.dispatchOnBackCancelled() }
            compose.waitUntil(UI_WAIT_MS) { abs(width() - whole) < 1f }
            compose.onNodeWithTag("settings_back").assertIsDisplayed()

            gesture(progress = 0.5f)
            compose.waitUntil(UI_WAIT_MS) { width() < whole * 0.97f }
            systemBack()
            waitForTag("home_state")
            waitUntilGone("settings_back")
            compose.waitUntil(UI_WAIT_MS) { abs(width() - whole) < 1f }
        } finally {
            shell("settings put global animator_duration_scale ${scale.takeIf { it.toFloatOrNull() != null } ?: "1"}")
        }
    }

    /**
     * An alarm that begins while the home screen is at rest keeps the home screen as it is: nothing
     * is built anew, so an open question, the scroll position and the picture stay, and TalkBack
     * keeps its place on the state. Its end keeps it as well.
     */
    @Test
    fun anAlarmKeepsTheHomeScreenAtRestAsItIs() {
        open()
        waitForTag("home_title")
        val before = id("home_title")
        alarm(true)
        waitForTag("home_acknowledge")
        assertEquals("the same home screen during the alarm", before, id("home_title"))
        alarm(false)
        waitUntilGone("home_acknowledge")
        assertEquals("the same home screen after the alarm", before, id("home_title"))
    }

    /** "Stop" asked during an alarm stays until it is answered, also when the alarm ends meanwhile. */
    @Test
    fun theStopQuestionAskedDuringAnAlarmStaysWhenTheAlarmEnds() {
        instrumentation.runOnMainSync { MonitorMode.state = WatchdogState.CONNECTED }
        open()
        alarm(true)
        waitForTag("home_acknowledge")
        waitForTag("home_stop")
        compose.onNodeWithTag("home_stop").performClick()
        waitForTag("home_stop_question")
        alarm(false)
        waitUntilGone("home_acknowledge")
        settle(SETTLE_MS)
        assertEquals("the question stays", 1, count("home_stop_question"))
    }

    /**
     * A back gesture that began on the settings keeps its handler when an alarm brings the home
     * screen: let go, it changes nothing, and the app stays in front with the button to acknowledge.
     */
    @Test
    fun aBackGestureLetGoDuringAnAlarmKeepsTheAppInFront() {
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_back")
        gesture(progress = 0.5f)
        alarm(true)
        waitForTag("home_acknowledge")
        systemBack()
        settle(SETTLE_MS)
        assertEquals(Lifecycle.State.RESUMED, checkNotNull(scenario).state)
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
        assertEquals(0, count("settings_back"))
    }

    /**
     * Issue #114, setup B: an alarm while a page of the setup stands open brings the home screen in
     * the frame the app sees it, as from the settings.
     */
    @Test
    fun anAlarmOnAPageOfTheSetupBringsTheHomeScreenAtOnce() {
        openFirstStart()
        compose.mainClock.autoAdvance = false
        try {
            setupAlarmMidway()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        sameHomeWhenTheAlarmEnds()
    }

    /** The same while the next page of the setup slides in and the page before slides out. */
    @Test
    fun anAlarmDuringAPageChangeOfTheSetupBringsTheHomeScreenAtOnce() {
        withAnimations {
            openFirstStart()
            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithTag("setup_acknowledge").performClick()
                advanceUntil("the next page slides in") { count("setup_page") == 2 }
                setupAlarmMidway()
            } finally {
                compose.mainClock.autoAdvance = true
            }
            sameHomeWhenTheAlarmEnds()
        }
    }

    /** The same while the graphic of a page moves: the camera step, whose dots run until a camera is set up. */
    @Test
    fun anAlarmWhileTheGraphicOfTheSetupMovesBringsTheHomeScreenAtOnce() {
        withAnimations {
            openFirstStart()
            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithTag("setup_acknowledge").performClick()
                // Android 17 asks for the local network first; the test allows it, so that page rests.
                advanceUntil("the next page stands") { count("setup_page") == 1 && count("setup_next") + count("setup_skip") == 1 }
                if (count("setup_open_camera") == 0) {
                    // The way on of a page that came takes a tap only a double tap's time later.
                    compose.mainClock.advanceTimeBy(WAY_ON_GUARD_MS)
                    compose.onNodeWithTag("setup_next").performClick()
                }
                advanceUntil("the graphic of the camera step moves") { count("setup_page") == 1 && graphicMoving() }
                repeat(GRAPHIC_FRAMES) { compose.mainClock.advanceTimeByFrame() }
                assertTrue("still moving", graphicMoving())
                setupAlarmMidway()
            } finally {
                compose.mainClock.autoAdvance = true
            }
            sameHomeWhenTheAlarmEnds()
        }
    }

    /**
     * Issue #93, #114: the camera screen keeps its own button to acknowledge. An alarm that begins
     * while it comes in from the home screen draws it whole in the frame the app sees the alarm: one
     * screen, no button of the home screen behind it, the red of the button at full strength, and a
     * tap on it in that very frame reaches the service.
     */
    @Test
    fun anAlarmDuringTheWayIntoTheCameraScreenShowsItsButtonAtOnce() {
        open()
        waitForTag("home_camera")
        waitUntilCount("screen_area", 1)
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("home_camera").performClick()
            advanceUntil("the camera screen comes in") { count("camera_screen") == 1 && count("screen_area") == 2 }
            cameraAlarmMidway()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    /** The same on the way from the setup's camera step; back during the alarm then leads home, not into the setup. */
    @Test
    fun anAlarmDuringTheWayFromTheSetupIntoTheCameraScreenShowsItsButtonAtOnce() {
        openFirstStart()
        compose.onNodeWithTag("setup_acknowledge").performClick()
        toTheCameraStep()
        waitUntilCount("screen_area", 1)
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("setup_open_camera").performClick()
            advanceUntil("the camera screen comes in") { count("camera_screen") == 1 && count("screen_area") == 2 }
            cameraAlarmMidway()
            assertEquals("nothing of the setup", 0, count("setup_page") + count("setup_step_count"))
        } finally {
            compose.mainClock.autoAdvance = true
        }
        // Still sounding (the tap above went to a service that monitors nothing here): back leads
        // to where the camera screen came from, and that is the home screen while an alarm sounds.
        alarm(true)
        waitForTag("camera_acknowledge")
        systemBack()
        waitForTag("home_acknowledge")
        waitUntilGone("camera_screen")
        assertEquals("home, not the setup", 0, count("setup_page") + count("setup_step_count"))
        assertEquals(1, count("screen_area"))
    }

    /** On the way back from the camera screen to the home screen, an alarm leaves only the home screen. */
    @Test
    fun anAlarmDuringTheWayBackFromTheCameraScreenBringsTheHomeScreenAtOnce() {
        open()
        waitForTag("home_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_back")
        waitUntilCount("screen_area", 1)
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("camera_back").performClick()
            advanceUntil("the home screen fades in") { count("home_state") == 1 && count("screen_area") == 2 }
            homeAlarmMidwayFromTheCamera()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        sameHomeWhenTheAlarmEnds()
    }

    /** On the way back from the camera screen into the setup, an alarm brings the home screen, not the setup. */
    @Test
    fun anAlarmDuringTheWayBackFromTheCameraScreenIntoTheSetupBringsTheHomeScreenAtOnce() {
        openFirstStart()
        compose.onNodeWithTag("setup_acknowledge").performClick()
        toTheCameraStep()
        compose.onNodeWithTag("setup_open_camera").performClick()
        waitForTag("camera_back")
        waitUntilCount("screen_area", 1)
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("camera_back").performClick()
            advanceUntil("the setup fades in") { count("setup_page") == 1 && count("screen_area") == 2 }
            homeAlarmMidwayFromTheCamera()
            assertEquals("nothing of the setup", 0, count("setup_page") + count("setup_step_count"))
        } finally {
            compose.mainClock.autoAdvance = true
        }
        sameHomeWhenTheAlarmEnds()
    }

    /** From the first page of the setup on to its camera step; Android 17 asks for the local network first. */
    private fun toTheCameraStep() {
        compose.waitUntil(UI_WAIT_MS) { count("setup_open_camera") + count("setup_next") > 0 }
        if (count("setup_open_camera") == 0) {
            // The way on of a page that came takes a tap only a double tap's time later.
            settle(WAY_ON_GUARD_MS)
            compose.onNodeWithTag("setup_next").performClick()
        }
        waitForTag("setup_open_camera")
    }

    /** Sets the alarm on the way into the camera screen and checks the frame the app shows it in. */
    private fun cameraAlarmMidway() {
        instrumentation.runOnMainSync { MonitorMode.alarmSounding = true }
        advanceUntil("the alarm is seen") { count("camera_acknowledge") > 0 }
        assertEquals("only the camera screen is drawn", 1, count("screen_area"))
        assertEquals("no button of the home screen behind it", 0, count("home_acknowledge"))
        compose.onNodeWithTag("camera_acknowledge").assertIsDisplayed()
        // At full strength: the red of the button, not one faded with the screen coming in.
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().toPixelMap()
        val box = compose.onNodeWithTag("camera_acknowledge").fetchSemanticsNode().boundsInRoot
        var red = 0
        for (y in box.top.toInt().coerceAtLeast(0) until box.bottom.toInt().coerceAtMost(image.height)) {
            for (x in box.left.toInt().coerceAtLeast(0) until box.right.toInt().coerceAtMost(image.width)) {
                if (near(NapDarkColors.error, image[x, y])) red++
            }
        }
        assertTrue("the red of the button at full strength", red > 0)
        // A tap in that very frame acknowledges: the service gets the command.
        DiagnosticLog.clear()
        compose.onNodeWithTag("camera_acknowledge").performClick()
        compose.waitUntil(UI_WAIT_MS) { ACKNOWLEDGE_RECEIVED in DiagnosticLog.text() }
    }

    /** Sets the alarm on a way back from the camera screen; only the home screen is left. */
    private fun homeAlarmMidwayFromTheCamera() {
        instrumentation.runOnMainSync { MonitorMode.alarmSounding = true }
        advanceUntil("the alarm is seen") { count("home_acknowledge") > 0 }
        assertEquals("nothing of the camera screen is left", 0, count("camera_screen") + count("camera_acknowledge") + count("camera_back"))
        assertEquals("only the home screen is drawn", 1, count("screen_area"))
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
    }

    private fun near(expected: Color, actual: Color): Boolean =
        abs(expected.red - actual.red) < COLOR_TOLERANCE &&
            abs(expected.green - actual.green) < COLOR_TOLERANCE &&
            abs(expected.blue - actual.blue) < COLOR_TOLERANCE

    private fun graphicMoving(): Boolean = runCatching {
        compose.onAllNodes(SemanticsMatcher.expectValue(StepGraphicMoving, true)).fetchSemanticsNodes().size == 1
    }.getOrDefault(false)

    /** A first start of a new install: the setup opens by itself on its first page. */
    private fun openFirstStart() {
        SetupMarker(context).finished = false
        open()
        waitForTag("setup_acknowledge")
        waitUntilCount("setup_page", 1)
        waitUntilCount("screen_area", 1)
    }

    /** Sets the alarm and lets frames pass until the app shows it; then checks that one frame. */
    private fun setupAlarmMidway() {
        instrumentation.runOnMainSync { MonitorMode.alarmSounding = true }
        advanceUntil("the alarm is seen") { count("home_acknowledge") > 0 }
        val left = listOf("setup", "setup_page", "setup_graphic", "setup_acknowledge", "setup_next", "setup_skip", "setup_step_count")
        assertEquals("nothing of the setup is left", 0, left.sumOf { count(it) })
        assertEquals("only the home screen is drawn", 1, count("screen_area"))
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
    }

    /** Runs [block] with Android's animations on, as a phone has them; the emulator of the pipeline has them off. */
    private fun withAnimations(block: () -> Unit) {
        val scale = shell("settings get global animator_duration_scale").trim()
        shell("settings put global animator_duration_scale 1")
        try {
            block()
        } finally {
            shell("settings put global animator_duration_scale ${scale.takeIf { it.toFloatOrNull() != null } ?: "1"}")
        }
    }

    /** After an alarm that began during a transition, its end builds nothing anew. */
    private fun sameHomeWhenTheAlarmEnds() {
        waitUntilCount("screen_area", 1)
        val before = id("home_title")
        alarm(false)
        waitUntilGone("home_acknowledge")
        settle(SETTLE_MS)
        assertEquals("the same home screen after the alarm", before, id("home_title"))
    }

    private fun alarm(sounding: Boolean) {
        instrumentation.runOnMainSync { MonitorMode.alarmSounding = sounding }
    }

    private fun keyboardShown(): Boolean {
        var shown = false
        checkNotNull(scenario).onActivity { activity ->
            shown = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) ?: false
        }
        return shown
    }

    private fun id(tag: String): Int = compose.onNodeWithTag(tag).fetchSemanticsNode().id

    /** Lets time pass while the screens keep working. */
    private fun settle(ms: Long) {
        runCatching { compose.waitUntil(ms) { false } }
    }

    /** Sets the alarm and lets frames pass until the app shows it; then checks that one frame. */
    private fun alarmMidway() {
        instrumentation.runOnMainSync { MonitorMode.alarmSounding = true }
        // The screens read the service a few times per second, within the 300 ms of the transition.
        advanceUntil("the alarm is seen") { count("home_acknowledge") > 0 }
        val left = listOf("settings_back", "settings_page_back", "settings_search_field", "settings_reset_all", "settings_grace")
        assertEquals("nothing of the settings is left", 0, left.sumOf { count(it) })
        assertEquals("only the home screen is drawn", 1, count("screen_area"))
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
    }

    private fun advanceUntil(what: String, condition: () -> Boolean) {
        repeat(MAX_FRAMES) {
            if (condition()) return
            compose.mainClock.advanceTimeByFrame()
        }
        assertTrue("$what within $MAX_FRAMES frames", condition())
    }

    private fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun waitUntilCount(tag: String, expected: Int) {
        compose.waitUntil(UI_WAIT_MS) { count(tag) == expected }
    }

    /** The width the screen is drawn with; nothing while two screens stand in the transition. */
    private fun width(): Float =
        runCatching { compose.onNodeWithTag("screen_area").fetchSemanticsNode().boundsInRoot.width }.getOrDefault(-1f)

    private fun gesture(progress: Float) {
        onDispatcher {
            it.dispatchOnBackStarted(BackEventCompat(0f, GESTURE_Y, 0f, BackEventCompat.EDGE_LEFT))
            it.dispatchOnBackProgressed(BackEventCompat(GESTURE_X, GESTURE_Y, progress, BackEventCompat.EDGE_LEFT))
        }
    }

    private fun onDispatcher(block: (OnBackPressedDispatcher) -> Unit) {
        checkNotNull(scenario).onActivity { block(it.onBackPressedDispatcher) }
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    private fun systemBack() {
        checkNotNull(scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun waitForTag(tag: String) {
        // While a system window covers the app for a moment there is no screen to look at.
        compose.waitUntil(UI_WAIT_MS) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    private fun waitUntilGone(tag: String) {
        compose.waitUntil(UI_WAIT_MS) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }.getOrDefault(false)
        }
    }

    private fun clear() {
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private companion object {
        const val UI_WAIT_MS = 10_000L

        /** Longer than a read of the service by the screens (250 ms). */
        const val SETTLE_MS = 1_000L

        /** Frames of 16 ms: well beyond the 300 ms of a transition and the 250 ms of a read. */
        const val MAX_FRAMES = 40

        /** Frames of a moving graphic before the alarm: a third of its loop of 1.2 s. */
        const val GRAPHIC_FRAMES = 25

        /** More than the time in which the way on of a page that came takes no tap. */
        const val WAY_ON_GUARD_MS = 500L
        const val COLOR_TOLERANCE = 0.06f

        /**
         * What the service writes when "acknowledge" reaches it with no monitoring of its own: the
         * alarm of these tests is set on [MonitorMode] alone (see MonitorService.onStartCommand).
         */
        const val ACKNOWLEDGE_RECEIVED = "started again by Android after the process ended"
        const val GESTURE_X = 200f
        const val GESTURE_Y = 800f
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
