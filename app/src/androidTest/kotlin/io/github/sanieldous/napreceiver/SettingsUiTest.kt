package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.os.Build
import android.util.Base64
import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** Spec section 14: settings are kept, can be reset, and the service works with them. */
@RunWith(AndroidJUnit4::class)
class SettingsUiTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL

    /** Runs before the activity starts: no permission dialog and no settings of an earlier test. */
    @get:Rule(order = 0)
    val prepared = object : ExternalResource() {
        override fun before() {
            val automation = instrumentation.uiAutomation
            automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= ANDROID_17) {
                automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
            }
            clearSettings()
            // O8: these tests begin on the home screen, past the guided first start.
            SetupMarker(context).finished = true
        }
    }

    /**
     * The v2 rule runs the composition on a queued test dispatcher. The old rule ran it on an
     * unconfined one: after a `withContext(Dispatchers.IO)` in a `LaunchedEffect` the recomposer
     * went on on the IO thread, which broke the slot table and crashed the process now and then.
     */
    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @After
    fun tearDown() {
        try {
            if (MonitorMode.state != WatchdogState.OFF) {
                context.startService(MonitorService.stopIntent(context))
                compose.waitUntil(10_000) { MonitorMode.state == WatchdogState.OFF }
            }
        } finally {
            clearSettings()
            DiagnosticLog.verbose = false
        }
    }

    @Test
    fun aChangedSettingIsKeptAndCanBeReset() {
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_vibration")

        compose.onNodeWithTag("settings_vibration").performClick()
        compose.waitUntil(10_000) { !SettingsStore(context).load().alarmVibration }

        compose.onNodeWithTag("settings_reset_all").performScrollTo().performClick()
        waitForTag("settings_reset_confirm")
        compose.onNodeWithTag("settings_reset_confirm").performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load() == AppSettings() }
    }

    /**
     * O11: a switch is one element with its name, the role of a switch and its state; a slider has
     * a name and says its value in its unit, and "−" and "+" change it by one.
     */
    @Test
    fun switchesAndSlidersTellTalkBackWhatTheyAre() {
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_vibration")

        compose.onNodeWithTag("settings_vibration")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(hasText(context.getString(R.string.setting_vibration_title)))
            .assertIsOn()

        val grace = AppSettings().gracePeriodSeconds
        val title = context.getString(R.string.setting_grace_title)
        compose.onNodeWithTag("settings_grace")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(title)))
            .assert(spoken(R.plurals.spoken_seconds, grace))
        compose.onNodeWithTag("settings_grace_more")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(context.getString(R.string.setting_more, title))))
            .performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load().gracePeriodSeconds == grace + 1 }
        compose.onNodeWithTag("settings_grace").assert(spoken(R.plurals.spoken_seconds, grace + 1))
        compose.onNodeWithTag("settings_grace_less").performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load().gracePeriodSeconds == grace }
    }

    private fun spoken(plural: Int, value: Int) = SemanticsMatcher.expectValue(
        SemanticsProperties.StateDescription,
        context.resources.getQuantityString(plural, value, value),
    )

    /** Section 14.3, "Diagnose-Log": off by default, kept when changed, and the log follows it at once. */
    @Test
    fun theDetailedLogIsOffByDefaultAndFollowsTheSwitch() {
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_advanced")
        compose.onNodeWithTag("settings_advanced").performScrollTo().performClick()
        waitForTag("settings_diagnostic_log")

        compose.onNodeWithTag("settings_diagnostic_log").performScrollTo().assertIsOff()
        compose.onNodeWithTag("settings_share_log").performScrollTo().assertExists()
        assertFalse(AppSettings().diagnosticLog)
        assertFalse(SettingsStore(context).load().diagnosticLog)
        assertFalse(DiagnosticLog.verbose)

        compose.onNodeWithTag("settings_diagnostic_log").performScrollTo().performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load().diagnosticLog && DiagnosticLog.verbose }
        compose.onNodeWithTag("settings_diagnostic_log").assertIsOn()

        compose.onNodeWithTag("settings_reset_all").performScrollTo().performClick()
        waitForTag("settings_reset_confirm")
        compose.onNodeWithTag("settings_reset_confirm").performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load() == AppSettings() && !DiagnosticLog.verbose }
        compose.onNodeWithTag("settings_diagnostic_log").performScrollTo().assertIsOff()
    }

    @Test
    fun monitoringWorksWithTheStoredSettings() {
        SettingsStore(context).save(
            AppSettings(
                gracePeriodSeconds = 45,
                detectionTimeSeconds = 7,
                alarmRepeatMinutes = 12,
                maxReconnectDelaySeconds = 40,
            ),
        )
        DiagnosticLog.clear()

        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        compose.waitUntil(30_000) { MonitorMode.state == WatchdogState.CONNECTED }

        val log = DiagnosticLog.text()
        val expected = "detection 7 s, grace 45 s, repeat 12 min, longest wait 40 s"
        assertTrue("the start line names the settings in use: $log", expected in log)
        assertEquals(12, MonitorMode.alarmRepeatMinutes)
    }

    /**
     * F4, N4: with the detailed log on, a real connection writes the RTSP exchange, and neither the
     * log nor the text that is shared holds the user name or the password of the camera.
     */
    @Test
    fun theDetailedLogOfAConnectionHoldsNoCredentials() {
        // Through the switch, so that the screen cannot apply an older value after the start.
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_advanced")
        compose.onNodeWithTag("settings_advanced").performScrollTo().performClick()
        waitForTag("settings_diagnostic_log")
        compose.onNodeWithTag("settings_diagnostic_log").performScrollTo().performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load().diagnosticLog && DiagnosticLog.verbose }
        DiagnosticLog.clear()

        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        compose.waitUntil(30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue(DiagnosticLog.verbose)

        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl))
        // A form no pattern knows: only the credentials registered at the start can remove it.
        DiagnosticLog.add("Test", "the camera repeats $password as $user")
        assertTrue("the line itself is kept", "Test: the camera repeats <removed> as <removed>" in DiagnosticLog.text())
        val basic = Base64.encodeToString("$user:$password".toByteArray(), Base64.NO_WRAP).trimEnd('=')
        for (text in listOf(DiagnosticLog.text(), DiagnosticLog.sharedText())) {
            assertTrue("the RTSP exchange is in the detailed log: $text", "RtspClient" in text)
            assertFalse("no password", password in text)
            assertFalse("no Basic authorization", basic in text)
            assertFalse("no user name", Regex("(?<![\\p{L}\\p{N}])${Regex.escape(user)}(?![\\p{L}\\p{N}])").containsMatchIn(text))
        }
    }

    /** F28: a low battery off the charger is reported once while monitoring runs, until it is plugged in. */
    @Test
    fun aLowBatteryIsReportedWhileMonitoring() {
        try {
            shell("dumpsys battery unplug")
            shell("dumpsys battery set level 12")
            DiagnosticLog.clear()

            ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
            compose.waitUntil(30_000) { "12 %" in MonitorMode.batteryText }
            assertTrue(DiagnosticLog.text(), "battery warning LOW at 12 %" in DiagnosticLog.text())
            waitForTag("home_battery_warning")
            // A battery warning is no outage.
            compose.waitUntil(30_000) { MonitorMode.state == WatchdogState.CONNECTED }

            // On the charger the warning goes away by itself.
            shell("dumpsys battery set ac 1")
            compose.waitUntil(60_000) { MonitorMode.batteryText.isEmpty() }
            assertEquals(1, DiagnosticLog.text().split("battery warning LOW").size - 1)
        } finally {
            shell("dumpsys battery reset")
        }
    }

    private fun shell(command: String) {
        // Reading to the end waits until the command has run.
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes() }
    }

    private fun waitForTag(tag: String) {
        // While a system window covers the app for a moment there is no screen to look at; that is
        // "not yet", not a failure. If the screen never comes back, the wait still runs out.
        compose.waitUntil(10_000) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    private fun clearSettings() {
        context.getSharedPreferences(SETTINGS_PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val SETTINGS_PREFERENCES = "settings"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
