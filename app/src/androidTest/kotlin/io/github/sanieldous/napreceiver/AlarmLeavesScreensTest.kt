package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.media.AudioManager
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AlarmVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.StartChecks
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #93, decision of 12.12.2026: a real alarm brings the home screen from the settings and the
 * log, also with a question open there; the camera screen stays with its own button. The
 * alarm is the state the service shows; the service itself is not needed for this. And the check
 * before a start against the alarm volume of the emulator.
 */
@RunWith(AndroidJUnit4::class)
class AlarmLeavesScreensTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The tests open the activity themselves, after they have prepared what it finds. */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        clear()
        SetupMarker(context).finished = true
        DeviceChecks.fixedForTests = READY
        MonitorMode.notice = ""
    }

    @After
    fun tearDown() {
        try {
            instrumentation.runOnMainSync { MonitorMode.alarmSounding = false }
            if (MonitorMode.state != WatchdogState.OFF) {
                context.startService(MonitorService.stopIntent(context))
                compose.waitUntil(10_000) { MonitorMode.state == WatchdogState.OFF }
            }
            scenario?.close()
        } finally {
            clear()
            DeviceChecks.fixedForTests = null
        }
        // Issue #183: the next class may start the service in its first second; it must not reach
        // the instance that is still being destroyed.
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * From the settings, with the question "reset all" open: the home screen with its button to
     * acknowledge. The question goes and changes nothing, and nothing leads back by itself.
     */
    @Test
    fun anAlarmLeavesTheSettingsWithAQuestionOpen() {
        SettingsStore(context).save(AppSettings(startAfterBoot = true))
        open()
        compose.openSetting("settings_reset_all").performClick()
        waitForTag("settings_reset_confirm")

        alarm(true)
        waitForTag("home_acknowledge")
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
        assertGone("settings_reset_confirm")
        assertGone("settings_page_back")

        // Acknowledged: the home screen stays, and the question did not reset anything.
        alarm(false)
        settle(1_500)
        compose.onNodeWithTag("home_state").assertIsDisplayed()
        assertGone("settings_page_back")
        assertGone("settings_reset_confirm")
        assertTrue(SettingsStore(context).load().startAfterBoot)
    }

    /**
     * The log gives way to the alarm like the settings do. Issue #142: it opens from the settings,
     * under "Diagnostics".
     */
    @Test
    fun anAlarmLeavesTheLog() {
        open()
        compose.openSetting("settings_log_view").performClick()
        waitForTag("log_screen")

        alarm(true)
        waitForTag("home_acknowledge")
        assertGone("log_screen")
    }

    /** O2b, issue #262: the licences, opened from the list of the settings, give way as the log does. */
    @Test
    fun anAlarmLeavesTheLicences() {
        open()
        compose.openSetting("settings_licences").performClick()
        waitForTag("licences_screen")

        alarm(true)
        waitForTag("home_acknowledge")
        assertGone("licences_screen")
        // Acknowledged: the home screen stays; nothing leads back to the licences by itself.
        alarm(false)
        settle(1_500)
        compose.onNodeWithTag("home_state").assertIsDisplayed()
        assertGone("licences_screen")
    }

    /**
     * The camera screen stays, with its own button and what was typed, the password as well. An
     * open question about leaving does not stand in front of the alarm, and asks again on the next
     * way out. Issue #114: back goes one page of the assistant back first, with everything kept.
     */
    @Test
    fun anAlarmKeepsTheCameraScreenAndClosesItsQuestion() {
        open()
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCameraByHand()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Edited camera")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")

        alarm(true)
        waitForTag("camera_acknowledge")
        settle(1_000)
        assertGone("home_acknowledge")
        assertEquals("Edited camera", fieldText("camera_name"))
        // F4: drawn as dots, and still all six characters of it.
        assertEquals(6, fieldText("camera_password").length)
        assertTrue("secret" !in fieldText("camera_password"))
        alarm(false)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("camera_acknowledge").fetchSemanticsNodes().isEmpty() }

        // One page back first, to the search; from there the screen asks.
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_find")
        assertGone("camera_discard")
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_discard")
        alarm(true)
        waitForTag("camera_acknowledge")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("camera_acknowledge").assertIsDisplayed()
        alarm(false)
        // While the alarm sounds no question opens; once the screen knows it is over, it asks again.
        waitUntilGone("camera_acknowledge")
        compose.onNodeWithTag("camera_by_hand").inReach().performClick()
        waitForTag("camera_name")
        assertEquals("Edited camera", fieldText("camera_name"))
        assertEquals(6, fieldText("camera_password").length)

        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_find")
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_discard")
    }

    /** Issue #114: the search of a new camera runs at once; an alarm during it leaves the page as it is. */
    @Test
    fun anAlarmDuringTheSearchKeepsThePage() {
        open()
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        waitForTag("camera_find")
        alarm(true)
        waitForTag("camera_acknowledge")
        compose.onNodeWithTag("camera_acknowledge").assertIsDisplayed()
        compose.onNodeWithTag("camera_find").assertExists()
        // "Enter by hand" stays offered, during the search as after it.
        compose.onNodeWithTag("camera_by_hand").assertExists()
        // The service ends the alarm; here the test does.
        alarm(false)
        waitUntilGone("camera_acknowledge")
        compose.onNodeWithTag("camera_find").assertExists()
    }

    /** The question "delete camera?" does not stand in front of the alarm either, and the camera stays. */
    @Test
    fun anAlarmClosesTheDeleteQuestion() {
        storeCamera()
        open()
        waitForTag("home_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_delete")
        compose.onNodeWithTag("camera_delete").performScrollTo().performClick()
        waitForTag("camera_delete_confirm")

        alarm(true)
        waitForTag("camera_acknowledge")
        waitUntilGone("camera_delete_confirm")
        compose.onNodeWithTag("camera_acknowledge").assertIsDisplayed()
        // Tapped during the alarm, it does not open again.
        compose.onNodeWithTag("camera_delete").performScrollTo().performClick()
        settle(1_000)
        assertGone("camera_delete_confirm")
        alarm(false)
        settle(1_000)
        assertGone("camera_delete_confirm")
        assertEquals("Test camera", CameraStore(context).selected()?.settings?.name)
    }

    /**
     * The search for cameras and the list of streams close for an alarm; what was typed stays.
     * Issue #114: both are on the page of a stored camera.
     */
    @Test
    fun anAlarmClosesTheSearchAndTheListOfStreams() {
        storeCamera()
        open()
        waitForTag("home_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_name")
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Edited camera")

        // Typing opened the keyboard: a tap while it slides in can miss (the nightly of 15.12.2026).
        compose.tapAfterTyping("camera_search_start") { compose.hasCameraTag("camera_search") }
        alarm(true)
        waitForTag("camera_acknowledge")
        waitUntilGone("camera_search")
        compose.onNodeWithTag("camera_acknowledge").assertIsDisplayed()
        alarm(false)
        waitUntilGone("camera_acknowledge")
        assertGone("camera_search")

        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/stream1")
        compose.tapAfterTyping("camera_streams_start") { compose.hasCameraTag("camera_streams") }
        alarm(true)
        waitForTag("camera_acknowledge")
        waitUntilGone("camera_streams")
        compose.onNodeWithTag("camera_acknowledge").assertIsDisplayed()
        alarm(false)
        waitUntilGone("camera_acknowledge")
        assertGone("camera_streams")
        assertEquals("Edited camera", fieldText("camera_name"))
        assertEquals("rtsp://192.0.2.10:554/stream1", fieldText("camera_main_url"))
    }

    /** The checks before a start do not stand in front of the alarm, and do not come back after it. */
    @Test
    fun anAlarmClosesTheChecksBeforeAStart() {
        storeCamera()
        DeviceChecks.fixedForTests = READY.copy(batteryOptimized = true)
        open()
        waitForTag("home_start")
        compose.onNodeWithTag("home_start").performClick()
        waitForTag("start_check")

        alarm(true)
        waitForTag("home_acknowledge")
        waitUntilGone("start_check")
        compose.onNodeWithTag("home_acknowledge").assertIsDisplayed()
        alarm(false)
        settle(1_500)
        assertGone("start_check")
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /**
     * While an alarm sounds the settings, and with them the log, cannot be opened, and the
     * way back from the camera screen into the setup ends on the home screen: the setup has no button to
     * acknowledge. Afterwards nothing leads back by itself.
     */
    @Test
    fun whileAnAlarmSoundsNoScreenWithoutTheButtonIsShown() {
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_show_setup")
        compose.onNodeWithTag("settings_show_setup").performScrollTo().performClick()
        waitForTag("setup_acknowledge")
        compose.onNodeWithTag("setup_acknowledge").performClick()
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            waitForTag("setup_next")
            compose.onNodeWithTag("setup_next").performClick()
        }
        waitForTag("setup_open_camera")
        compose.onNodeWithTag("setup_open_camera").performClick()
        waitForTag("camera_find")

        alarm(true)
        waitForTag("camera_acknowledge")
        // Nothing typed: back leads to the setup at once, which gives way to the home screen.
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("home_acknowledge")
        assertGone("setup")
        assertGone("setup_open_camera")
        compose.onNodeWithTag("home_settings").assertIsNotEnabled()
        compose.onNodeWithTag("home_camera").assertIsEnabled()

        alarm(false)
        settle(1_500)
        compose.onNodeWithTag("home_state").assertIsDisplayed()
        assertGone("setup_open_camera")
        compose.onNodeWithTag("home_settings").assertIsEnabled()
    }

    /**
     * The warning about a low alarm volume, with the real volume of the emulator, and its way out:
     * "turn up" raises the volume above the limit, and the line goes.
     */
    @Test
    fun turnUpRaisesALowAlarmVolume() {
        val audio = context.getSystemService(AudioManager::class.java)
        val before = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val low = audio.getStreamMinVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
        assumeOnPhonesRequireOnThePipeline("the emulator allows a low alarm volume", low * 100 / maximum < StartChecks.LOW_ALARM_VOLUME_PERCENT)
        storeCamera()
        // What the emulator really says about its volume; the rest as on a phone that is ready.
        DeviceChecks.fixedForTests = null
        audio.setStreamVolume(AudioManager.STREAM_ALARM, low, 0)
        try {
            open()
            waitForTag("home_start")
            compose.onNodeWithTag("home_start").performClick()
            waitForTag("start_check_fix_ALARM_VOLUME_LOW")
            compose.onNodeWithTag("start_check_fix_ALARM_VOLUME_LOW").performScrollTo().performClick()
            compose.waitUntil(10_000) {
                audio.getStreamVolume(AudioManager.STREAM_ALARM) * 100 / maximum >= StartChecks.LOW_ALARM_VOLUME_PERCENT
            }
            // The list follows the phone; the volume bar of Android may cover the app for a moment.
            compose.waitUntil(10_000) {
                runCatching { compose.onAllNodesWithTag("start_check_fix_ALARM_VOLUME_LOW").fetchSemanticsNodes().isEmpty() }
                    .getOrDefault(false)
            }
            closeStartCheck()
        } finally {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, before, 0)
        }
    }

    /** With the alarm always at full volume the check says nothing about a low alarm volume. */
    @Test
    fun aLowAlarmVolumeIsNoProblemWithTheAlarmAlwaysAtFullVolume() {
        storeCamera()
        // Something else to say, so that the checks show and nothing starts.
        DeviceChecks.fixedForTests = READY.copy(alarmVolumePercent = 20, batteryOptimized = true)
        SettingsStore(context).save(AppSettings(alarmVolume = AlarmVolume.ALWAYS_MAXIMUM))
        open()
        waitForTag("home_start")
        compose.onNodeWithTag("home_start").performClick()
        waitForTag("start_check_fix_BATTERY_OPTIMIZED")
        settle(1_000)
        assertGone("start_check_fix_ALARM_VOLUME_LOW")
        closeStartCheck()

        // The same phone with the alarm volume of the phone: the warning is there.
        SettingsStore(context).save(AppSettings())
        checkNotNull(scenario).recreate()
        waitForTag("home_start")
        compose.onNodeWithTag("home_start").performClick()
        waitForTag("start_check_fix_ALARM_VOLUME_LOW")
        closeStartCheck()
    }

    private fun closeStartCheck() {
        compose.onNodeWithTag("start_check_cancel").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty() }
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    private fun alarm(sounding: Boolean) {
        instrumentation.runOnMainSync { MonitorMode.alarmSounding = sounding }
    }

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun fieldText(tag: String): String =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun waitUntilGone(tag: String) {
        compose.waitUntil(10_000) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }.getOrDefault(false)
        }
    }

    private fun assertGone(tag: String) {
        assertTrue("$tag is gone", compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty())
    }

    private fun storeCamera() {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = "Test camera", mainUrl = RtspUrl.redacted(cameraUrl)),
            credentials = Credentials(user, password),
        )
        store.save(camera)
        store.selectedId = camera.id
    }

    private fun clear() {
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun waitForTag(tag: String) {
        // While a system window covers the app for a moment there is no screen to look at.
        compose.waitUntil(10_000) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    /** Lets time pass while the screens keep working. */
    private fun settle(ms: Long) {
        runCatching { compose.waitUntil(ms) { false } }
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val ANDROID_17 = 37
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
