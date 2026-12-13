package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #114, navigation B: the home screen is the one main screen. The symbols in its top bar
 * open the camera screen and the settings above it, the settings open the debug screen, and back
 * leads the same way home. The settings are locked while a real alarm sounds, not during the test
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
            }
            scenario?.close()
        } finally {
            clear()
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
        waitForTag("camera_name")
        systemBack()
        waitForTag("home_state")
        waitUntilGone("camera_name")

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

    /** The debug screen opens from the settings, under "Diagnostics", and leads back there. */
    @Test
    fun theDebugScreenOpensFromTheSettings() {
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_debug")
        compose.onNodeWithTag("settings_debug").performScrollTo().performClick()
        waitForTag("debug_screen")
        compose.onNodeWithTag("debug_back").performClick()
        waitForTag("settings_debug")
        waitUntilGone("debug_screen")
        compose.onNodeWithTag("settings_debug").performScrollTo().performClick()
        waitForTag("debug_screen")
        systemBack()
        waitForTag("settings_debug")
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

        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_reset_all")
        val reset = compose.onNodeWithTag("settings_reset_all").performScrollTo().fetchSemanticsNode().boundsInWindow
        assertTrue("the last button of the settings above the navigation bar: $reset", reset.bottom <= limit)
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
