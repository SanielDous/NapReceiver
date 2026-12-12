package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #93 with a real alarm of the service: the test camera goes away while the settings are
 * open, and the home screen with its button to acknowledge comes, played by a [TcpRelay] between
 * the app and the camera of `e2e/start-camera.sh`. The other tests of this behaviour set the state
 * of the service by hand.
 */
@RunWith(AndroidJUnit4::class)
class AlarmFromServiceE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The test opens the activity itself, after it has prepared what the activity finds. */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SettingsStore(context).save(SHORT)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        MonitorMode.notice = ""
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The settings are open when the camera goes away. The alarm brings the home screen with the
     * button to acknowledge; the settings cannot be opened while it sounds, and after it nothing
     * leads back by itself.
     */
    @Test
    fun aRealAlarmBringsTheHomeScreenFromTheSettings() {
        val between = checkNotNull(relay)
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, between.route(cameraUrl), ""))
        compose.waitUntil(CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_reset_all")
        compose.onNodeWithTag("settings_reset_all").performScrollTo()

        between.cut()
        compose.waitUntil(ALARM_MS) { MonitorMode.alarmSounding }
        waitForTag("home_acknowledge")
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
        assertGone("settings_reset_all")
        compose.onNodeWithTag("home_settings").assertIsNotEnabled()

        compose.onNodeWithTag("home_acknowledge").performClick()
        compose.waitUntil(UI_MS) { !MonitorMode.alarmSounding }
        settle(1_500)
        compose.onNodeWithTag("home_state").assertIsDisplayed()
        assertGone("settings_reset_all")
    }

    private fun assertGone(tag: String) {
        assertTrue("$tag is gone", compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty())
    }

    private fun waitForTag(tag: String) {
        // While a system window covers the app for a moment there is no screen to look at.
        compose.waitUntil(UI_MS) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    /** Lets time pass while the screens keep working. */
    private fun settle(ms: Long) {
        runCatching { compose.waitUntil(ms) { false } }
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** T3: the shortest detection time and grace period the settings allow. */
        val SHORT = AppSettings(detectionTimeSeconds = 3, gracePeriodSeconds = 10, maxReconnectDelaySeconds = 5)
        const val CONNECT_MS = 30_000L

        /** Detection time and grace period, with a generous margin for slow runners. */
        const val ALARM_MS = 45_000L
        const val UI_MS = 10_000L
    }
}
