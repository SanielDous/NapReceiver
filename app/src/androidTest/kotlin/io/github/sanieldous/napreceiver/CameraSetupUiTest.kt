package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.SettingsSpec
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.LivePreview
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

/**
 * F1, F4, F8: a camera is set up on the screens of the app and monitoring starts from the home
 * screen, against the test camera of `e2e/start-camera.sh`.
 */
@RunWith(AndroidJUnit4::class)
class CameraSetupUiTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL

    /** Runs before the activity starts: no permission dialog and no camera of an earlier test. */
    @get:Rule(order = 0)
    val prepared = object : ExternalResource() {
        override fun before() {
            val automation = instrumentation.uiAutomation
            automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= ANDROID_17) {
                automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
            }
            clearCameras()
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
            // O8: these tests begin on the home screen, past the guided first start.
            SetupMarker(context).finished = true
            // The emulator is no phone on a bedside table: the tests say what the checks see.
            DeviceChecks.fixedForTests = READY
            MonitorMode.notice = ""
        }

        /**
         * Issue #183: after the rule closed the activity, whose media controller keeps the service
         * bound. The next class may start the service in its first second; it must not reach the
         * instance that is still being destroyed.
         */
        override fun after() {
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
            clearCameras()
            DeviceChecks.fixedForTests = null
        }
    }

    @Test
    fun aCameraIsSetUpAndMonitoringStartsFromTheHomeScreen() {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        val address = RtspUrl.redacted(cameraUrl)

        DiagnosticLog.clear()
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCamera("Test camera", address, user, password)

        // Issue #114, b2, b3: the rows tick, and the camera shows its picture and the level of its sound.
        compose.waitUntil(CHECK_WAIT_MS) { compose.hasCameraTag("camera_check_passed") }
        for (row in listOf("reachable", "signed_in", "streams", "picture", "sound")) waitForTag("camera_check_row_$row")
        compose.onNodeWithTag("camera_check_video").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("camera_check_level").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("camera_check_noise").performScrollTo().assertIsDisplayed()
        assertEquals("the live picture plays", 1, LivePreview.open.get())
        compose.onNodeWithTag("camera_save").inReach().performClick()

        // Back on the home screen, with the name of the camera and the start button.
        waitForTag("home_start")
        compose.onNodeWithText("Test camera").assertIsDisplayed()
        // The player of the check went with the screen.
        compose.waitUntil(10_000) { LivePreview.open.get() == 0 }

        // F4: the camera is stored, and the password is not in the clear, nor in the log.
        val stored = checkNotNull(CameraStore(context).selected())
        assertEquals(address, stored.settings.mainUrl)
        assertEquals(password, stored.credentials.password)
        val raw = preferences().all.values.joinToString("\n") { it.toString() }
        assertTrue("the camera is in the file: $raw", address in raw)
        assertFalse(password in raw)
        assertFalse(user in raw)
        val log = DiagnosticLog.text()
        assertTrue("the check is in the log: $log", "ConnectionTest: live check: " in log)
        assertFalse("the log holds no password", password in log)
        // Issue #114, g: the check that passed is kept for the page of the camera, without credentials.
        val check = checkNotNull(CameraStore(context).lastCheck(stored.id))
        assertEquals(address, check.mainUrl)
        assertTrue("the picture arrived", check.picture)

        compose.onNodeWithTag("home_start").performClick()
        compose.waitUntil(30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        waitForTag("home_stop")

        // Mute is shown clearly and does not end monitoring.
        compose.onNodeWithTag("home_mute").performClick()
        waitForTag("home_muted_hint")
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        // F11: "mute" of the notification and the button in the app are the same switch.
        context.startService(MonitorService.muteIntent(context))
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("home_muted_hint").fetchSemanticsNodes().isEmpty() }
        context.startService(MonitorService.muteIntent(context))
        waitForTag("home_muted_hint")
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        compose.onNodeWithTag("home_stop").performClick()
        // Issue #93: "stop" asks first.
        waitForTag("home_stop_confirm")
        compose.onNodeWithTag("home_stop_confirm").performClick()
        compose.waitUntil(10_000) { MonitorMode.state == WatchdogState.OFF }
        waitForTag("home_start")

        // A new start is audible again: the mute of the last run does not carry over.
        compose.onNodeWithTag("home_start").performClick()
        compose.waitUntil(30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        waitForTag("home_mute")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("home_muted_hint").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("home_stop").performClick()
        // Issue #93: "stop" asks first.
        waitForTag("home_stop_confirm")
        compose.onNodeWithTag("home_stop_confirm").performClick()
        compose.waitUntil(10_000) { MonitorMode.state == WatchdogState.OFF }
    }

    @Test
    fun aCameraWithoutNameOrWithAWrongAddressIsNotSaved() {
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCameraByHand()
        typeSettled("camera_main_url", "http://192.0.2.10/")
        // As a user taps on: with the keyboard open for the field just typed into, which Android
        // keeps in view.
        val keyboard = waitForKeyboard()
        compose.onNodeWithTag("camera_signin_next").inReach().performClick()

        // The screen goes back to the first field in error by itself and gives it the focus, and
        // the button says why.
        val nameMissing = context.getString(R.string.camera_problem_name)
        try {
            compose.waitUntil(UI_WAIT_MS) { runCatching { compose.onNodeWithText(nameMissing).assertIsDisplayed() }.isSuccess }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("the message about the name is out of view: ${whereIs(nameMissing)}", timeout)
        }
        compose.onNodeWithTag("camera_name").assertIsFocused()
        if (keyboard) assertTrue("the keyboard stays open for the field in error", keyboardShown())
        compose.onNodeWithTag("camera_check_fields").assertExists()
        compose.onNodeWithText(context.getString(R.string.camera_problem_name)).performScrollTo().assertIsDisplayed()
        val address = compose.onNodeWithTag("camera_main_url").fetchSemanticsNode().config
        assertTrue(
            "the address is in error: ${address.getOrNull(SemanticsProperties.EditableText)} ${address.getOrNull(SemanticsProperties.Error)}",
            address.getOrNull(SemanticsProperties.Error) != null,
        )
        compose.onNodeWithText(context.getString(R.string.camera_problem_main_url), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        assertTrue(CameraStore(context).isEmpty())
        // Nothing was checked: the page stays.
        assertTrue(compose.onAllNodesWithTag("camera_check").fetchSemanticsNodes().isEmpty())
    }

    /**
     * F3, issue #114: the check names the tracks of the stream, or the reason why it failed and what
     * to do. f1: a refused password leads back to the sign-in, with the field in error.
     */
    @Test
    fun theCheckShowsTracksOrTheReasonForAFailure() {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        // It checks what is typed, and nothing is saved by it.
        compose.enterCamera("Test camera", RtspUrl.redacted(cameraUrl), user, password)
        compose.waitUntil(CHECK_WAIT_MS) { compose.hasCameraTag("camera_check_passed") }
        waitForText("H.264")
        waitForText("G.711 A-law")
        assertTrue(CameraStore(context).isEmpty())

        // Back to the sign-in, with everything kept.
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_signin_next")
        compose.waitUntil(10_000) { LivePreview.open.get() == 0 }
        compose.onNodeWithTag("camera_main_url").assertTextContains(RtspUrl.redacted(cameraUrl))
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("wrong")
        compose.tapAfterTyping("camera_signin_next") { compose.hasCameraTag("camera_sign_in_refused") || compose.hasCameraTag("camera_check") }
        // f1: back on the sign-in, the password in error, the hint about the account still there.
        waitForTag("camera_sign_in_refused")
        compose.onNodeWithTag("camera_account_hint").assertExists()
        waitForText(context.getString(R.string.camera_sign_in_refused))
        // The technical line is folded away behind "Details", and it holds no credentials (F4).
        assertTrue(compose.onAllNodesWithTag("camera_test_technical").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("camera_test_details").performScrollTo().performClick()
        compose.onNodeWithTag("camera_test_technical").performScrollTo().assertIsDisplayed()
        val technical = compose.onNodeWithTag("camera_test_technical").fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString()
        assertTrue("the refusal is named: $technical", "401" in technical)
        assertFalse(technical, "wrong" in technical || user in technical)

        // A path the camera does not know is named as such: the test camera answers it with 404.
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement(password)
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://10.0.2.2:8554/empty")
        compose.tapAfterTyping("camera_signin_next") { compose.hasCameraTag("camera_check") }
        waitForText(context.getString(R.string.camera_check_not_found_by_hand))
        // The camera says the path does not exist: saving it unchecked is not offered, it would not work.
        assertTrue(compose.onAllNodesWithTag("camera_save_unchecked").fetchSemanticsNodes().isEmpty())

        // An address where nothing listens is "no answer", not an unreadable stream.
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_signin_next")
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://10.0.2.2:1/cam")
        compose.tapAfterTyping("camera_signin_next") { compose.hasCameraTag("camera_check") }
        waitForText(context.getString(R.string.camera_check_not_reached_text))
        // Whoever cannot wait (the camera is off) saves without the check, as before #114.
        compose.onNodeWithTag("camera_save_unchecked").performScrollTo().assertIsEnabled()
        assertTrue(CameraStore(context).isEmpty())
    }

    /** F10b: the switch tests the camera, is stored with it, and the background then asks for sound alone. */
    @Test
    fun audioOnlyInTheBackgroundIsTestedStoredAndUsed() {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCamera("Test camera", RtspUrl.redacted(cameraUrl), user, password)
        compose.saveCheckedCamera()
        // Issue #114: the switch is on the page of the stored camera.
        waitForTag("home_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_audio_only")

        // With a wrong password the test fails, and the switch stays off.
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("wrong")
        compose.tapAfterTyping("camera_audio_only", tryMs = AUDIO_ONLY_TRY_MS) { compose.hasCameraTag("camera_audio_only_note") }
        waitForText(context.getString(R.string.camera_test_auth_failed))
        compose.onNodeWithTag("camera_audio_only").assertIsOff()

        // The test camera sends sound alone: the switch goes on and says what the limit is.
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement(password)
        compose.tapAfterTyping("camera_audio_only", tryMs = AUDIO_ONLY_TRY_MS) { compose.hasCameraTag("camera_audio_only_note") }
        waitForText(context.getString(R.string.camera_audio_only_passed))
        compose.onNodeWithTag("camera_audio_only").assertIsOn()

        compose.onNodeWithTag("camera_save").inReach().performClick()
        waitForTag("home_start")
        assertTrue(checkNotNull(CameraStore(context).selected()).settings.audioOnlyInBackground)

        DiagnosticLog.clear()
        compose.onNodeWithTag("home_start").performClick()
        compose.waitUntil(30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        val startLog = DiagnosticLog.text()
        assertTrue("the start is in the log: $startLog", "connecting to main stream" in startLog)
        assertFalse("in the foreground both tracks are requested: $startLog", "(audio only)" in startLog)

        // The app leaves the screen: after the delay the service reconnects for the sound alone,
        // and the sound keeps coming, so the watchdog stays content.
        instrumentation.runOnMainSync { MonitorMode.set(false) }
        try {
            compose.waitUntil(30_000) { "stream (audio only)" in DiagnosticLog.text() }
            // The change of mode connects anew; then the sound has to stay for longer than the
            // watchdog needs to notice that it is missing.
            compose.waitUntil(30_000) { MonitorMode.state == WatchdogState.CONNECTED }
            Thread.sleep(AUDIO_ONLY_SETTLE_MS)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse(MonitorMode.alarmSounding)
            assertFalse("the app stayed in the background for the whole time", MonitorMode.foreground)
            // The player itself reports that the picture is no longer requested.
            val log = DiagnosticLog.text()
            assertTrue("video is not selected: $log", "video/avc selected=false" in log)
        } finally {
            instrumentation.runOnMainSync { MonitorMode.set(true) }
        }
    }

    /** F6: two fingers zoom into the picture, and one tap brings the whole picture back. */
    @Test
    fun thePictureZoomsAndResets() {
        waitForTag("video")
        assertTrue(compose.onAllNodesWithTag("video_zoom_reset").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("video").performTouchInput {
            pinch(
                start0 = center - Offset(40f, 0f),
                end0 = center - Offset(200f, 0f),
                start1 = center + Offset(40f, 0f),
                end1 = center + Offset(200f, 0f),
            )
        }
        waitForTag("video_zoom_reset")
        compose.onNodeWithTag("video_zoom_reset").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("video_zoom_reset").fetchSemanticsNodes().isEmpty() }

        // F8: with one hand, a double tap zooms in and the next one shows the whole picture.
        compose.onNodeWithTag("video").performTouchInput { doubleClick() }
        waitForTag("video_zoom_reset")
        compose.onNodeWithTag("video").performTouchInput { doubleClick() }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("video_zoom_reset").fetchSemanticsNodes().isEmpty() }
    }

    /** F27, F29, N5a: the checks before a start warn, offer the way out and block only where they must. */
    @Test
    fun theChecksBeforeAStartWarnAndBlock() {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCamera("Test camera", RtspUrl.redacted(cameraUrl), user, password)
        compose.saveCheckedCamera()
        waitForTag("home_start")

        // Without access to the local network there is no way to start.
        DeviceChecks.fixedForTests = READY.copy(localNetworkAllowed = false, batteryOptimized = true)
        compose.onNodeWithTag("home_start").performClick()
        waitForTag("start_check")
        waitForText(context.getString(R.string.start_problem_local_network_title))
        waitForText(context.getString(R.string.start_problem_optimized_title))
        compose.onNodeWithTag("start_check_start").assertIsNotEnabled()
        compose.onNodeWithTag("start_check_start").performClick()
        compose.waitForIdle()
        assertEquals(WatchdogState.OFF, MonitorMode.state)

        // The permission arrives while the dialog is open: the list follows, and the rest only warns.
        DeviceChecks.fixedForTests = READY.copy(batteryOptimized = true, mediaVolumePercent = 5)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(context.getString(R.string.start_problem_local_network_title))
                .fetchSemanticsNodes().isEmpty()
        }
        waitForText(context.getString(R.string.start_problem_volume_title))
        compose.onNodeWithTag("start_check_start").assertIsEnabled()
        compose.onNodeWithTag("start_check_cancel").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty() }
        assertEquals(WatchdogState.OFF, MonitorMode.state)

        // "Start anyway" starts.
        compose.onNodeWithTag("home_start").performClick()
        waitForTag("start_check")
        compose.onNodeWithTag("start_check_start").performClick()
        compose.waitUntil(30_000) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /**
     * F35, F39, issue #114 a, b, d, e: the search of a new camera starts at once and finds the test
     * camera by its RTSP port. Picked, it is signed in to and asked for its streams; the test camera
     * names none (no ONVIF, no usual path), and the way by hand starts with its address and port.
     */
    @Test
    fun theSearchFindsTheTestCamera() {
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        waitForTag("camera_find")

        // The emulator reaches the machine it runs on, and with it the test camera, at 10.0.2.2.
        compose.waitUntil(15_000) { compose.hasCameraTag("camera_search_result_10.0.2.2") }
        // "Enter by hand" is offered during the search as well.
        compose.onNodeWithTag("camera_by_hand").assertExists()
        // F39: it ends by itself.
        compose.waitUntil(15_000) { compose.hasCameraTag("camera_find_again") }
        compose.onNodeWithTag("camera_search_result_10.0.2.2").performScrollTo().performClick()
        compose.onNodeWithTag("camera_find_next").inReach().performClick()

        waitForTag("camera_signin_found")
        compose.onNodeWithTag("camera_signin_found").assert(hasMergedText(context.getString(R.string.camera_found_here, "10.0.2.2")))
        compose.onNodeWithTag("camera_account_hint").assertExists()
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        compose.tapAfterTyping("camera_signin_next") { compose.hasCameraTag("camera_check") }

        compose.waitUntil(CHECK_WAIT_MS) { compose.hasCameraTag("camera_check_no_streams") }
        compose.onNodeWithTag("camera_check_by_hand").inReach().performClick()
        waitForTag("camera_host")
        compose.onNodeWithTag("camera_host").assertTextContains("10.0.2.2")
        compose.onNodeWithTag("camera_port").assertTextContains("8554")
        compose.onNodeWithTag("camera_maker_Other").performScrollTo().performClick()
        compose.onNodeWithTag("camera_path").performScrollTo().performTextReplacement("/cam")
        compose.tapAfterTyping("camera_signin_next") { compose.hasCameraTag("camera_check") }
        compose.waitUntil(CHECK_WAIT_MS) { compose.hasCameraTag("camera_check_passed") }
        compose.onNodeWithTag("camera_save").inReach().performClick()
        waitForTag("home_start")
        assertEquals("rtsp://10.0.2.2:8554/cam", checkNotNull(CameraStore(context).selected()).settings.mainUrl)
    }

    /**
     * F37: a camera without ONVIF, like the test camera, leaves the typed address as it is. On the
     * page of a stored camera (issue #114, g), where the streams are asked for.
     */
    @Test
    fun aCameraWithoutOnvifSaysSoAndKeepsTheAddress() {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCamera("Test camera", RtspUrl.redacted(cameraUrl), user, password)
        compose.saveCheckedCamera()
        waitForTag("home_camera")
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_main_url")
        // Without an address there is nobody to ask.
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("")
        compose.onNodeWithTag("camera_streams_start").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://10.0.2.2:8554/cam")
        compose.onNodeWithTag("camera_streams_start").performScrollTo().assertIsEnabled()

        // Without a user name nothing is asked.
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("")
        compose.tapAfterTyping("camera_streams_start") { compose.hasCameraTag("camera_streams") }
        waitForTag("camera_streams_sign_in_missing")
        compose.onNodeWithTag("camera_streams_close").performClick()

        // The sign-in does not leave the home network.
        compose.onNodeWithTag("camera_user").performScrollTo().performTextReplacement("tester")
        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://192.0.2.10:554/cam")
        compose.tapAfterTyping("camera_streams_start") { compose.hasCameraTag("camera_streams") }
        waitForTag("camera_streams_outside")
        compose.onNodeWithTag("camera_streams_close").performClick()

        compose.onNodeWithTag("camera_main_url").performScrollTo().performTextReplacement("rtsp://10.0.2.2:8554/cam")
        compose.onNodeWithTag("camera_password").performScrollTo().performTextReplacement("secret")
        compose.tapAfterTyping("camera_streams_start") { compose.hasCameraTag("camera_streams") }
        waitForTag("camera_streams")
        // The test camera has no ONVIF, and it wants the password itself: it is not asked further.
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag("camera_streams_none").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("camera_streams_close").performClick()
        compose.onNodeWithTag("camera_main_url").performScrollTo().assertTextContains("rtsp://10.0.2.2:8554/cam")
    }

    /**
     * Issue #93: leaving the camera screen with changes that are not saved asks first, on Android's
     * back as on the arrow at the top; without changes both lead straight back.
     */
    @Test
    fun leavingWithUnsavedChangesAsksFirst() {
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        waitForTag("camera_find")

        // Nothing changed: Android's back leaves without a question.
        systemBack()
        waitForTag("home_setup_camera")
        assertTrue(compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty())

        // Something typed: Android's back goes one page back, then asks, and "keep editing" keeps it.
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCameraByHand()
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement("Test camera")
        systemBack()
        waitForTag("camera_find")
        assertTrue(compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty())
        systemBack()
        waitForTag("camera_discard")
        compose.onNodeWithText(context.getString(R.string.camera_discard_title)).assertIsDisplayed()
        compose.onNodeWithTag("camera_discard_keep").assertTextContains(context.getString(R.string.action_keep_editing))
        compose.onNodeWithTag("camera_discard_keep").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty() }
        compose.enterCameraByHand()
        compose.onNodeWithTag("camera_name").performScrollTo().assertTextContains("Test camera")

        // The arrow at the top asks the same, and "discard" leaves without saving.
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_find")
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_discard")
        compose.onNodeWithTag("camera_discard_confirm").assertTextContains(context.getString(R.string.action_discard))
        compose.onNodeWithTag("camera_discard_confirm").performClick()
        waitForTag("home_setup_camera")
        assertTrue(CameraStore(context).isEmpty())

        // Typed and taken back again is no change.
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCameraByHand()
        // The search may have found the test camera by now, and its address stands in the field.
        typeSettled("camera_main_url", "")
        typeSettled("camera_name", "Test camera")
        typeSettled("camera_name", "")
        compose.tapAfterTyping("camera_back") { compose.hasCameraTag("camera_find") }
        compose.tapAfterTyping("camera_back") {
            compose.hasCameraTag("home_setup_camera") || compose.hasCameraTag("camera_discard")
        }
        assertTrue("no question without a change", compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty())
        waitForTag("home_setup_camera")
    }

    /** The code that really reads the phone runs without failing and answers with sensible values. */
    @Test
    fun thePhoneIsReadWithoutTheTestValues() {
        DeviceChecks.fixedForTests = null
        val checks = DeviceChecks(context)
        val state = checks.state()
        assertTrue("media volume ${state.mediaVolumePercent}", state.mediaVolumePercent in 0..100)
        assertTrue("alarm volume ${state.alarmVolumePercent}", state.alarmVolumePercent in 0..100)
        assertTrue("battery ${state.batteryPercent}", state.batteryPercent?.let { it in 0..100 } ?: true)
        assertTrue("the permissions of the rule are seen", state.notificationsAllowed && state.localNetworkAllowed)
        checks.raiseMediaVolumeTo(30)
        checks.raiseAlarmVolume()
        assertTrue(checks.state().alarmVolumePercent > 0)
    }

    private fun hasMergedText(text: String) = SemanticsMatcher("has the text \"$text\"") { node ->
        node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == text }
    }

    private fun systemBack() {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTag(tag: String) {
        // While a system window covers the app for a moment there is no screen to look at; that is
        // "not yet", not a failure. If the screen never comes back, the wait still runs out.
        compose.waitUntil(10_000) {
            runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    /**
     * Types [text] into the field [tag] once its keyboard is there. Text put in while the keyboard
     * is still connecting can be overwritten by what the keyboard last knew of the field: a field
     * the app had filled (the address of a camera the search found) then got its old text back.
     * A person types through the keyboard and never meets this.
     */
    private fun typeSettled(tag: String, text: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        waitForKeyboard()
        compose.onNodeWithTag(tag).performTextReplacement(text)
        compose.waitUntil(UI_WAIT_MS) { fieldText(tag) == text }
        compose.waitForIdle()
        assertEquals("the field $tag keeps what was typed", text, fieldText(tag))
    }

    private fun fieldText(tag: String): String? =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    /**
     * Waits until the keyboard is shown and has slid in; true if it is. An emulator without a
     * keyboard shows none; then there is nothing to wait for.
     */
    private fun waitForKeyboard(): Boolean {
        val deadline = SystemClock.elapsedRealtime() + KEYBOARD_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline && !keyboardShown()) SystemClock.sleep(POLL_MS)
        SystemClock.sleep(KEYBOARD_SETTLE_MS)
        compose.waitForIdle()
        return keyboardShown()
    }

    /** Where a text stands, what is visible of the window, and which field has the focus. */
    private fun whereIs(text: String): String {
        val nodes = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes()
        val focused = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
            .fetchSemanticsNodes()
            .map { it.config.getOrNull(SemanticsProperties.TestTag) }
        val visible = Rect()
        var location = IntArray(2)
        instrumentation.runOnMainSync {
            val view = compose.activity.window.decorView
            view.getGlobalVisibleRect(visible)
            location = IntArray(2).also { view.getLocationOnScreen(it) }
        }
        return "text at ${nodes.map { it.boundsInWindow }}, window visible $visible at ${location.toList()}, " +
            "focused $focused, keyboard ${keyboardShown()}"
    }

    private fun keyboardShown(): Boolean {
        var shown = false
        instrumentation.runOnMainSync {
            shown = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return shown
    }

    private fun preferences() = context.getSharedPreferences(CAMERA_PREFERENCES, Context.MODE_PRIVATE)

    private fun clearCameras() {
        preferences().edit().clear().commit()
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val CAMERA_PREFERENCES = "cameras"
        const val KEYBOARD_WAIT_MS = 3_000L

        /** The keyboard slides in for a few hundred milliseconds after it is shown. */
        const val KEYBOARD_SETTLE_MS = 1_000L
        const val POLL_MS = 50L
        const val UI_WAIT_MS = 5_000L

        /** A test of "audio only" takes up to the time of a connection test. */
        const val AUDIO_ONLY_TRY_MS = 20_000L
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
        // Longer than the watchdog needs to notice missing sound.
        val AUDIO_ONLY_SETTLE_MS = (SettingsSpec.detectionTimeSeconds.default + 3) * 1_000L
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
