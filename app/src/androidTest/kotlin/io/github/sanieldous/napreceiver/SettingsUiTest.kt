package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Base64
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CallBehavior
import io.github.sanieldous.napreceiver.core.settings.NoiseVibration
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.ui.ThemeChoice
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    /**
     * Runs before the activity starts: no permission dialog and no settings of an earlier test.
     * After it has closed, the dark theme again: the app of a test that chose "follow the phone"
     * set it for the whole process, and later classes start from it.
     */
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

        override fun after() {
            instrumentation.runOnMainSync { ThemeChoice.followSystem = false }
            // Issue #183: here, after the rule closed the activity, whose media controller keeps
            // the service bound. The next class may start the service in its first second; it
            // must not reach the instance that is still being destroyed.
            Cleanup.waitUntilServiceIsGone(context)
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
        compose.openSetting("settings_vibration").performClick()
        compose.waitUntil(10_000) { !SettingsStore(context).load().alarmVibration }

        compose.openSetting("settings_reset_all").performClick()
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
        compose.openSetting("settings_vibration")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(hasText(context.getString(R.string.setting_vibration_title)))
            .assertIsOn()

        val grace = AppSettings().gracePeriodSeconds
        val title = context.getString(R.string.setting_grace_title)
        compose.onNodeWithTag("settings_grace")
            .performScrollTo()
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
        compose.openSetting("settings_diagnostic_log").assertIsOff()
        compose.openSetting("settings_share_log").assertExists()
        assertFalse(AppSettings().diagnosticLog)
        assertFalse(SettingsStore(context).load().diagnosticLog)
        assertFalse(DiagnosticLog.verbose)

        compose.onNodeWithTag("settings_diagnostic_log").performScrollTo().performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load().diagnosticLog && DiagnosticLog.verbose }
        compose.onNodeWithTag("settings_diagnostic_log").assertIsOn()

        compose.openSetting("settings_reset_all").performClick()
        waitForTag("settings_reset_confirm")
        compose.onNodeWithTag("settings_reset_confirm").performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load() == AppSettings() && !DiagnosticLog.verbose }
        compose.openSetting("settings_diagnostic_log").assertIsOff()
    }

    /** S4: every switch and every choice is stored at once, survives a recreate, and "reset all" puts it back. */
    @Test
    fun everySwitchIsStoredAndSurvivesARecreate() {
        for (tag in SWITCHES) {
            compose.openSetting(tag).performClick()
        }
        compose.openSetting("settings_noise_vibration_always").performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load() == SWITCHED }
        // Issue #114: the page of the alarm with "Advanced" open is what a recreate must keep.
        compose.openSetting("settings_reconnect_delay")

        compose.activityRule.scenario.recreate()
        // The page and its advanced part stay open, and every switch shows what is stored.
        waitForTag("settings_reconnect_delay")
        compose.onNodeWithTag("settings_page_back").assertExists()
        for (tag in SWITCHES) {
            compose.openSetting(tag).assertIsToggledAs(!defaultOf(tag))
        }
        compose.openSetting("settings_noise_vibration_always").assertIsSelected()
        compose.onNodeWithTag("settings_noise_vibration_when_inaudible").assertIsNotSelected()
        assertEquals(SWITCHED, SettingsStore(context).load())

        compose.openSetting("settings_reset_all").performClick()
        waitForTag("settings_reset_confirm")
        compose.onNodeWithTag("settings_reset_confirm").performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load() == AppSettings() }
        for (tag in SWITCHES) {
            compose.openSetting(tag).assertIsToggledAs(defaultOf(tag))
        }
        compose.openSetting("settings_noise_vibration_when_inaudible").assertIsSelected()
    }

    /**
     * N4a, issue #131: the way through a VPN app over mobile data is stored only after the
     * question, survives a recreate, and "reset all" switches it off.
     */
    @Test
    fun theWayThroughAVpnOverMobileDataIsStoredOnlyAfterTheQuestion() {
        compose.openSetting("settings_vpn_mobile").performClick()
        waitForTag("settings_vpn_mobile_cancel")
        compose.onNodeWithTag("settings_vpn_mobile_cancel").performClick()
        compose.waitForIdle()
        assertFalse(SettingsStore(context).load().vpnOverMobileData)

        compose.openSetting("settings_vpn_mobile").performClick()
        waitForTag("settings_vpn_mobile_confirm")
        compose.onNodeWithTag("settings_vpn_mobile_confirm").performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load() == AppSettings(vpnOverMobileData = true) }

        compose.activityRule.scenario.recreate()
        compose.openSetting("settings_vpn_mobile").assertIsOn()

        compose.openSetting("settings_reset_all").performClick()
        waitForTag("settings_reset_confirm")
        compose.onNodeWithTag("settings_reset_confirm").performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load() == AppSettings() }
        compose.openSetting("settings_vpn_mobile").assertIsOff()
    }

    /** S4, S5: every slider is stored within its limits, survives a recreate, and "reset all" puts it back. */
    @Test
    fun everySliderIsStoredAndSurvivesARecreate() {
        for ((tag, value) in SLIDERS) {
            compose.openSetting(tag)
                .performSemanticsAction(SemanticsActions.SetProgress) { it(value.toFloat()) }
        }
        compose.waitUntil(10_000) { SettingsStore(context).load() == MOVED }

        compose.activityRule.scenario.recreate()
        waitForTag("settings_silence_hint_minutes")
        for ((tag, value) in SLIDERS) {
            compose.openSetting(tag).assert(hasSliderValue(value))
        }
        assertEquals(MOVED, SettingsStore(context).load())

        compose.openSetting("settings_reset_all").performClick()
        waitForTag("settings_reset_confirm")
        compose.onNodeWithTag("settings_reset_confirm").performClick()
        compose.waitUntil(10_000) { SettingsStore(context).load() == AppSettings() }
        compose.openSetting("settings_grace").assert(hasSliderValue(AppSettings().gracePeriodSeconds))
    }

    /**
     * N4, F4: "share" hands Android's share sheet plain text, without a file, without a grant of
     * access and without the credentials of the camera. The intent is caught before the sheet opens.
     */
    @Test
    fun sharingTheLogHandsOverPlainTextWithoutCredentials() {
        compose.openSetting("settings_share_log")
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl))
        DiagnosticLog.protectCredentialsIn(cameraUrl)
        DiagnosticLog.add("Test", "share check: connecting to $cameraUrl")
        DiagnosticLog.add("Test", "share check: the camera repeats $password as $user")

        val started = AtomicReference<Intent>()
        val catcher = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                started.compareAndSet(null, Intent(intent))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(catcher)
        try {
            compose.onNodeWithTag("settings_share_log").performScrollTo().performClick()
            compose.waitUntil(10_000) { started.get() != null }
        } finally {
            instrumentation.removeMonitor(catcher)
        }

        val chooser = started.get()
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = checkNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals(context.getString(R.string.setting_diagnostic_log_subject), send.getStringExtra(Intent.EXTRA_SUBJECT))
        // Text, not a file: nothing to grant access to, and nothing that would carry a grant along.
        for (intent in listOf(chooser, send)) {
            assertEquals("no grant of access", 0, intent.flags and GRANTS)
            assertNull(intent.clipData)
        }
        assertFalse(send.hasExtra(Intent.EXTRA_STREAM))

        val text = checkNotNull(send.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue("the log is in it: $text", "share check: connecting to rtsp://" in text)
        assertTrue("the line with the credentials is in it: $text", "share check: the camera repeats " in text)
        assertFalse("no password", password in text)
        assertFalse("no user name", Regex("(?<![\\p{L}\\p{N}])${Regex.escape(user)}(?![\\p{L}\\p{N}])").containsMatchIn(text))
        assertTrue("the share sheet counts as shown", compose.onAllNodesWithTag("settings_share_log_note").fetchSemanticsNodes().isEmpty())
    }

    /**
     * UI review O4: "share" with an empty log says so below the row, and TalkBack says it as it
     * appears (a live region, as the other notes of the page); otherwise the tap seems to do nothing.
     */
    @Test
    fun sharingAnEmptyLogSaysSoAlsoToTalkBack() {
        compose.openSetting("settings_share_log")
        DiagnosticLog.clear()
        compose.onNodeWithTag("settings_share_log").performScrollTo().performClick()
        waitForTag("settings_share_log_note")
        compose.onNodeWithTag("settings_share_log_note")
            .assertTextEquals(context.getString(R.string.setting_diagnostic_log_empty))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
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
        compose.openSetting("settings_diagnostic_log").performClick()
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
            SettingsStore(context).save(AppSettings(lowBatteryPercent = BATTERY_WARNING_PERCENT))
            shell("dumpsys battery unplug")
            shell("dumpsys battery set level $LOW_BATTERY")
            DiagnosticLog.clear()

            ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
            compose.waitUntil(30_000) { "$LOW_BATTERY %" in MonitorMode.batteryText }
            assertTrue(DiagnosticLog.text(), "battery warning LOW at $LOW_BATTERY %" in DiagnosticLog.text())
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

    private fun SemanticsNodeInteraction.assertIsToggledAs(on: Boolean): SemanticsNodeInteraction =
        if (on) assertIsOn() else assertIsOff()

    /** The value a slider stands at, whatever words describe it. */
    private fun hasSliderValue(value: Int): SemanticsMatcher = SemanticsMatcher("slider at $value") {
        it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current == value.toFloat()
    }

    private fun defaultOf(tag: String): Boolean = tag in SWITCHES_ON_BY_DEFAULT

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
        /**
         * The battery the test sets, below the app's own threshold and above the 20 % at which
         * Android itself warns: SystemUI of the images of Android 15 and 16 crashes on its own
         * warning ("Unknown authority com.google.android.flipendo.api").
         */
        const val LOW_BATTERY = 25
        const val BATTERY_WARNING_PERCENT = 30

        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val SETTINGS_PREFERENCES = "settings"

        /**
         * Every switch of the settings screen, basic and advanced, but the way through a VPN over
         * mobile data: it asks first and has its own test.
         */
        val SWITCHES = listOf(
            "settings_vibration",
            "settings_alarm_maximum",
            "settings_theme_system",
            "settings_battery_warning",
            "settings_keep_screen_on",
            "settings_picture_in_picture",
            "settings_volume_warning",
            "settings_alarm_volume_warning",
            "settings_bluetooth_warning",
            "settings_level_in_notification",
            "settings_silence_on_reconnect",
            "settings_call_quieter",
            "settings_ramp",
            "settings_diagnostic_log",
            "settings_silence_hint",
            "settings_start_after_restart",
            // The others are only open while the first is on.
            "settings_notification_picture",
            "settings_picture_lock_screen",
            "settings_picture_zoom",
        )
        val SWITCHES_ON_BY_DEFAULT = setOf(
            "settings_vibration",
            "settings_battery_warning",
            "settings_keep_screen_on",
            "settings_volume_warning",
            "settings_alarm_volume_warning",
            "settings_bluetooth_warning",
            "settings_level_in_notification",
            "settings_silence_on_reconnect",
            "settings_ramp",
            "settings_silence_hint",
            "settings_picture_zoom",
            "settings_picture_in_picture",
        )

        /** Every switch the other way round, and the noise vibration set to "always". */
        val SWITCHED = AppSettings(
            alarmVibration = false,
            alarmVolume = AlarmVolume.ALWAYS_MAXIMUM,
            theme = Theme.FOLLOW_SYSTEM,
            lowBatteryPercent = null,
            keepScreenOnWithVideo = false,
            lowMediaVolumePercent = null,
            warnOnBluetoothOutput = false,
            warnOnLowAlarmVolume = false,
            levelInNotification = false,
            silenceAlarmOnReconnect = false,
            callBehavior = CallBehavior.DUCK,
            alarmRampSeconds = null,
            diagnosticLog = true,
            silenceHintMinutes = null,
            startAfterBoot = true,
            noiseVibration = NoiseVibration.ALWAYS,
            notificationPicture = true,
            pictureOnLockScreen = true,
            pictureFollowsZoom = false,
            pictureInPicture = false,
        )

        /** Every slider of the settings, each moved to a value within its limits but its default. */
        val SLIDERS = linkedMapOf(
            "settings_grace" to 45,
            "settings_battery_warning_percent" to 20,
            "settings_detection" to 7,
            "settings_volume_warning_percent" to 40,
            "settings_ramp_seconds" to 12,
            "settings_repeat" to 12,
            "settings_reconnect_delay" to 40,
            "settings_silence_hint_minutes" to 60,
        )
        val MOVED = AppSettings(
            gracePeriodSeconds = 45,
            lowBatteryPercent = 20,
            detectionTimeSeconds = 7,
            lowMediaVolumePercent = 40,
            alarmRampSeconds = 12,
            alarmRepeatMinutes = 12,
            maxReconnectDelaySeconds = 40,
            silenceHintMinutes = 60,
        )

        const val GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
