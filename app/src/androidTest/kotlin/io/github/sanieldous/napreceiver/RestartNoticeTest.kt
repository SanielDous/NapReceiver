package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.ActivityOptions
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.StartTicket
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.RestartNotice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Section 14.3: the notification after a restart of the phone and the tap on it, against the test
 * camera of `e2e/start-camera.sh`. The restart itself cannot be tested here: the receiver is
 * called the way Android calls it once the phone has started.
 */
@RunWith(AndroidJUnit4::class)
class RestartNoticeTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val marker = MonitoringMarker(context)
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The tests open the activity themselves, some of them with the intent of the tap. */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        clear()
        // Some tests post first thing.
        Cleanup.waitUntilRemovalsEnd(context)
        // The emulator is no phone on a bedside table: the tests say what the checks see.
        DeviceChecks.fixedForTests = READY
        MonitorMode.notice = ""
        // O8: these tests begin on the home screen, past the guided first start.
        SetupMarker(context).finished = true
    }

    @After
    fun tearDown() {
        try {
            if (MonitorMode.state != WatchdogState.OFF) {
                context.startService(MonitorService.stopIntent(context))
                waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
            }
        } finally {
            scenario?.close()
            clear()
            DeviceChecks.fixedForTests = null
        }
        // Issue #183: the next class may start the service in its first second; it must not reach
        // the instance that is still being destroyed.
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** The receiver shows the notification only if monitoring was running, the setting is on and a camera is stored. */
    @Test
    fun theNoticeNeedsTheMarkerTheSettingAndACamera() {
        // Everything but the setting.
        storeCamera()
        marker.wasMonitoring = true
        boot()
        // Everything but the marker.
        SettingsStore(context).save(AppSettings(startAfterBoot = true))
        marker.wasMonitoring = false
        boot()
        // Everything but a camera.
        marker.wasMonitoring = true
        clearCameras()
        boot()
        // Everything, but not the broadcast of a restart.
        storeCamera()
        BootReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        settle(1_500)
        assertFalse("nothing is shown while something is missing", noticeShown())

        boot()
        waitUntil("the notification is shown", 10_000) { noticeShown() }
        // The receiver only reads: a second restart before anyone taps shows the hint again.
        assertTrue(marker.wasMonitoring)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /**
     * Since Android 15 an app that leaves the stopped state (after "Force stop") gets the broadcast
     * of a restart as well, although the phone did not restart (run 51191354763). A run of this
     * start of the phone gives no notice; a flag without run data still does (above).
     */
    @Test
    fun aRunOfThisStartOfThePhoneGivesNoNotice() {
        storeCamera()
        SettingsStore(context).save(AppSettings(startAfterBoot = true))
        marker.startRun("", SystemClock.elapsedRealtime() - 3_000)
        DiagnosticLog.clear()
        instrumentation.runOnMainSync { boot() }

        assertTrue(DiagnosticLog.text(), "the phone did not restart since the run: no notice" in DiagnosticLog.text())
        settle(1_500)
        assertFalse("no notice without a restart", noticeShown())
        // Only reads: the run is left for the hint of F42.
        assertTrue(marker.wasMonitoring)
    }

    /**
     * What a real restart leaves behind: a full run of an earlier start of the phone, with its
     * count of the starts. That path through the stored run must always give the notice.
     */
    @Test
    fun aRunOfAnEarlierStartOfThePhoneGivesTheNotice() {
        storeCamera()
        SettingsStore(context).save(AppSettings(startAfterBoot = true))
        val bootCount = checkNotNull(marker.bootCount()) { "the emulator counts the starts of the phone" }
        val heartbeat = SystemClock.elapsedRealtime() - 60_000
        context.getSharedPreferences("monitoring", Context.MODE_PRIVATE).edit()
            .clear()
            .putBoolean("wasMonitoring", true)
            .putString("cameraId", "")
            .putInt("bootCount", bootCount - 1)
            .putLong("heartbeatMs", heartbeat)
            .putLong("startedMs", heartbeat)
            .commit()
        check(marker.record().heartbeatMs > 0) { "the run data is stored" }

        boot()
        waitUntil("the notification is shown", 10_000) { noticeShown() }
    }

    /** A start sets the marker and takes the notification away, a stop by the user clears the marker. */
    @Test
    fun aStartSetsTheMarkerAndAStopClearsIt() {
        open()
        storeCamera()
        SettingsStore(context).save(AppSettings(startAfterBoot = true))
        marker.wasMonitoring = true
        boot()
        waitUntil("the notification is shown", 10_000) { noticeShown() }
        marker.wasMonitoring = false

        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue("the marker is set while monitoring runs", marker.wasMonitoring)
        waitUntil("the notification is gone", 10_000) { !noticeShown() }

        // Android may tell late about the restart. Then monitoring runs, and nothing is "off".
        DiagnosticLog.clear()
        boot()
        assertTrue(DiagnosticLog.text(), "monitoring already runs: no notice" in DiagnosticLog.text())
        settle(1_500)
        assertFalse("no notice while monitoring runs", noticeShown())

        context.startService(MonitorService.stopIntent(context))
        waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
        waitUntil("the marker is cleared", 5_000) { !marker.wasMonitoring }
    }

    /** F22a: a start that fails for good leaves nothing to offer after a restart. */
    @Test
    fun aStartThatFailsClearsTheMarker() {
        open()
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        val address = RtspUrl.redacted(cameraUrl)
        check("://" in address && "@" !in address) { "the address of the test camera is not understood" }
        val wrong = address.replaceFirst("://", "://$user:not-$password@")
        DiagnosticLog.clear()

        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, wrong, ""))
        waitUntil("the app reports the failed start", 20_000) { MonitorMode.notice.isNotEmpty() }
        // The service reports first and ends monitoring right after.
        waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
        waitUntil("the marker is cleared", 10_000) { !marker.wasMonitoring }
        assertEquals("the marker was set by the start", 1, starts())
    }

    /** Opening the app with monitoring off ends the hint: the user sees the state. */
    @Test
    fun openingTheAppTakesTheNoticeAndTheMarkerAway() {
        storeCamera()
        SettingsStore(context).save(AppSettings(startAfterBoot = true))
        marker.wasMonitoring = true
        boot()
        waitUntil("the notification is shown", 10_000) { noticeShown() }

        open()
        waitForTag("home_start")
        waitUntil("the notification is gone", 10_000) { !noticeShown() }
        assertFalse(marker.wasMonitoring)
        // Opening is not tapping: nothing starts.
        settle(2_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /** A tap opens the app and starts monitoring of the stored camera, once. */
    @Test
    fun aTapStartsMonitoringOnce() {
        storeCamera()
        DiagnosticLog.clear()
        scenario = ActivityScenario.launch(RestartNotice.tapIntent(context))

        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        waitForTag("home_stop")
        compose.onNodeWithTag("home_stop").performClick()
        // Issue #93: "stop" asks first.
        waitForTag("home_stop_confirm")
        compose.onNodeWithTag("home_stop_confirm").performClick()
        waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }

        // Android builds the activity anew and hands over the same intent: no second start.
        checkNotNull(scenario).recreate()
        waitForTag("home_start")
        settle(3_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertEquals(1, starts())
        assertTrue(compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty())
    }

    /**
     * Opened again from the list of recent apps, Android hands over the intent of the tap once
     * more and marks it as coming from the history. That is no tap.
     */
    @Test
    fun theIntentOfATapFromTheHistoryStartsNothing() {
        storeCamera()
        DiagnosticLog.clear()
        scenario = ActivityScenario.launch(
            RestartNotice.tapIntent(context).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY),
        )
        // The test only proves something if Android has left the mark on the intent.
        checkNotNull(scenario).onActivity {
            assertTrue(it.intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0)
        }

        waitForTag("home_start")
        settle(3_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertEquals(0, starts())
        assertTrue(compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty())

        // Nothing else logs the history tap. A real tap in the same app shows that a start would
        // have been counted, so that none counted above means none happened.
        tap()
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertEquals(1, starts())
    }

    /** A tap while the app is open starts monitoring as well; one more while it runs changes nothing. */
    @Test
    fun aTapWhileTheAppIsOpenStartsMonitoring() {
        storeCamera()
        open()
        waitForTag("home_start")
        DiagnosticLog.clear()

        tap()
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }

        tap()
        settle(3_000)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertEquals(1, starts())
    }

    /**
     * Issue #261 (10): the activity is open to every app on the phone. What another app can send,
     * the extra of the reminder as earlier versions read it ("true") or a guessed ticket, opens
     * the app and starts nothing, also while a reminder is due; the log says so without naming
     * anything.
     */
    @Test
    fun aStartRequestOfAnotherAppOnlyOpensTheApp() {
        storeCamera()
        DiagnosticLog.clear()
        scenario = ActivityScenario.launch(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(RestartNotice.EXTRA_START, true),
        )

        waitForTag("home_start")
        settle(3_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertEquals(0, starts())
        assertTrue(compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty())
        assertEquals(DiagnosticLog.text(), 1, refusals())

        // A reminder is due now, with its ticket; a guess while the app is open is still no tap.
        SettingsStore(context).save(AppSettings(startAfterBoot = true))
        marker.wasMonitoring = true
        boot()
        waitUntil("the notification is shown", 10_000) { noticeShown() }
        checkNotNull(scenario).onActivity {
            it.startActivity(
                Intent(it, MainActivity::class.java).putExtra(RestartNotice.EXTRA_START, "0".repeat(StartTicket.LENGTH)),
            )
        }
        waitUntil("the request is refused", 10_000) { refusals() == 2 }
        settle(3_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertEquals(0, starts())
        assertTrue(compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty())
        // At most one line a minute: another app in front cannot fill the log.
        assertEquals(DiagnosticLog.text(), 1, DiagnosticLog.text().split(REFUSED).size - 1)
        val line = DiagnosticLog.text().lineSequence().first { REFUSED in it }
        assertFalse(line, "Test camera" in line || "10.0.2.2" in line)
    }

    /**
     * Issue #261 (10): the tap of the notification itself, as Android shows it after a restart,
     * starts monitoring, once: the same tap again only opens the app.
     */
    @Test
    fun theTapOfTheShownReminderStartsMonitoringOnce() {
        storeCamera()
        SettingsStore(context).save(AppSettings(startAfterBoot = true))
        marker.wasMonitoring = true
        boot()
        waitUntil("the notification is shown", 10_000) { noticeShown() }
        AppGroups.assertOnlyTheAlarmUngrouped(notifications)
        val tap = checkNotNull(
            notifications.activeNotifications.single { it.id == RestartNotice.NOTIFICATION_ID }.notification.contentIntent,
        ) { "the notification has a tap" }
        // In front first, so that Android lets the test send the tap; opening takes the notice away.
        open()
        waitForTag("home_start")
        DiagnosticLog.clear()

        send(tap)
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertEquals(1, starts())
        assertEquals(0, refusals())

        context.startService(MonitorService.stopIntent(context))
        waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
        send(tap)
        waitUntil("the used ticket is refused", 10_000) { refusals() == 1 }
        settle(3_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertEquals(1, starts())
    }

    /** The tap does not go around the checks before a start (F27 to F29). */
    @Test
    fun aTapGoesThroughTheChecksBeforeAStart() {
        storeCamera()
        DeviceChecks.fixedForTests = READY.copy(localNetworkAllowed = false)
        scenario = ActivityScenario.launch(RestartNotice.tapIntent(context))

        waitForTag("start_check")
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        compose.onNodeWithTag("start_check_cancel").performClick()
    }

    /** Without a camera a tap opens the app, which offers to set one up. */
    @Test
    fun aTapWithoutACameraOnlyOpensTheApp() {
        scenario = ActivityScenario.launch(RestartNotice.tapIntent(context))

        waitForTag("home_setup_camera")
        settle(2_000)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /**
     * Issue #93: a tap while the camera screen holds unsaved edits asks first, the way back does,
     * and says that the start follows. "Keep editing" keeps the screen and the edits; the start
     * follows once the screen is left, here by saving.
     */
    @Test
    fun aTapOnTheCameraScreenWithEditsAsksFirstAndStartsAfterSaving() {
        storeCamera()
        // Something to say before the start, so that the checks show and nothing starts.
        DeviceChecks.fixedForTests = READY.copy(batteryOptimized = true)
        open()
        editCameraName()

        tap()
        waitForTag("camera_discard")
        waitForTag("camera_discard_restart")
        compose.onNodeWithTag("camera_discard_keep").performClick()
        waitUntilGone("camera_discard")
        settle(1_500)
        assertTrue("still on the camera screen", compose.onAllNodesWithTag("home_title").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty())
        assertEquals(EDITED_NAME, fieldText("camera_name"))

        compose.onNodeWithTag("camera_save").inReach().performClick()
        waitForTag("start_check")
        compose.onNodeWithTag("home_title").assertExists()
        assertEquals(EDITED_NAME, CameraStore(context).selected()?.settings?.name)
        compose.onNodeWithTag("start_check_cancel").performClick()
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /** "Discard" in the question leaves the edits behind, and the start follows on the home screen. */
    @Test
    fun aTapOnTheCameraScreenWithEditsStartsAfterDiscarding() {
        storeCamera()
        DeviceChecks.fixedForTests = READY.copy(batteryOptimized = true)
        open()
        editCameraName()

        tap()
        waitForTag("camera_discard_restart")
        compose.onNodeWithTag("camera_discard_confirm").performClick()
        waitForTag("start_check")
        compose.onNodeWithTag("home_title").assertExists()
        assertEquals("Test camera", CameraStore(context).selected()?.settings?.name)
        compose.onNodeWithTag("start_check_cancel").performClick()
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /** Without a camera that can be started the tap has nothing to start: the camera screen stays as it is. */
    @Test
    fun aTapWithNothingToStartKeepsTheCameraScreen() {
        open()
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        compose.enterCameraByHand()
        typeCameraName()

        tap()
        settle(3_000)
        assertTrue(compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("home_title").fetchSemanticsNodes().isEmpty())
        assertEquals(EDITED_NAME, fieldText("camera_name"))
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /**
     * "Keep editing", then the way back: the question comes again, still says that the start
     * follows, and "Discard" starts on the home screen.
     */
    @Test
    fun keepEditingThenBackAsksAgainAndStartsAfterDiscarding() {
        storeCamera()
        DeviceChecks.fixedForTests = READY.copy(batteryOptimized = true)
        open()
        editCameraName()

        tap()
        waitForTag("camera_discard_restart")
        compose.onNodeWithTag("camera_discard_keep").performClick()
        waitUntilGone("camera_discard")

        // "Keep editing" gives the name field its focus back, and the keyboard slides in again.
        compose.tapWhenAtRest("camera_back")
        waitForTag("camera_discard_restart")
        compose.onNodeWithTag("camera_discard_confirm").performClick()
        waitForTag("start_check")
        compose.onNodeWithTag("home_title").assertExists()
        compose.onNodeWithTag("start_check_cancel").performClick()
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /**
     * "Keep editing", then "Delete": the camera the tap meant is gone, and nothing starts, not even
     * the other camera that is now the one in use.
     */
    @Test
    fun keepEditingThenDeleteStartsNothing() {
        storeCamera(OTHER_NAME)
        storeCamera()
        DeviceChecks.fixedForTests = READY.copy(batteryOptimized = true)
        open()
        editCameraName()

        tap()
        waitForTag("camera_discard_restart")
        compose.onNodeWithTag("camera_discard_keep").performClick()
        waitUntilGone("camera_discard")

        // "Keep editing" gives the name field its focus back, and the keyboard slides in again: a
        // tap meanwhile can miss the button (run 49696862363), so it is tapped again if needed.
        compose.tapAfterTyping("camera_delete") { compose.hasCameraTag("camera_delete_confirm") }
        compose.onNodeWithTag("camera_delete_confirm").performClick()
        waitForTag("home_title")
        waitUntil("the other camera is in use", 10_000) { CameraStore(context).selected()?.settings?.name == OTHER_NAME }
        settle(3_000)
        assertTrue("no start, no checks", compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty())
        assertEquals(WatchdogState.OFF, MonitorMode.state)

        // And the camera screen opens as usual afterwards.
        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_screen")
        settle(1_500)
        assertTrue("still on the camera screen", compose.onAllNodesWithTag("home_title").fetchSemanticsNodes().isEmpty())
    }

    /**
     * A start that waits for the camera screen is dropped when monitoring runs meanwhile: there is
     * nothing left to start, and the camera screen opens as usual afterwards instead of closing at once.
     */
    @Test
    fun aWaitingStartIsDroppedOnceMonitoringRuns() {
        storeCamera()
        DeviceChecks.fixedForTests = READY.copy(batteryOptimized = true)
        open()
        editCameraName()
        DiagnosticLog.clear()

        tap()
        waitForTag("camera_discard_restart")
        compose.onNodeWithTag("camera_discard_keep").performClick()
        waitUntilGone("camera_discard")

        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        settle(1_500)
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_discard")
        compose.onNodeWithTag("camera_discard_confirm").performClick()
        waitForTag("home_title")

        compose.onNodeWithTag("home_camera").performClick()
        waitForTag("camera_screen")
        settle(2_000)
        assertTrue("still on the camera screen", compose.onAllNodesWithTag("home_title").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty())
        assertEquals("only the start of the test", 1, starts())
    }

    /**
     * Issue #93: while an alarm sounds, a tap on the camera screen with unsaved edits opens no
     * question in front of the button to acknowledge it, and its start is dropped: after the alarm
     * the way back asks without the sentence about a start, and nothing starts.
     */
    @Test
    fun aTapDuringAnAlarmAsksNothingAndStartsNothing() {
        storeCamera()
        DeviceChecks.fixedForTests = READY.copy(batteryOptimized = true)
        open()
        editCameraName()

        instrumentation.runOnMainSync { MonitorMode.alarmSounding = true }
        try {
            waitForTag("camera_acknowledge")
            tap()
            settle(2_000)
            assertTrue("no question", compose.onAllNodesWithTag("camera_discard").fetchSemanticsNodes().isEmpty())
            compose.onNodeWithTag("camera_acknowledge").assertExists()
            assertEquals(EDITED_NAME, fieldText("camera_name"))
        } finally {
            instrumentation.runOnMainSync { MonitorMode.alarmSounding = false }
        }
        waitUntilGone("camera_acknowledge")
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_discard")
        assertTrue(compose.onAllNodesWithTag("camera_discard_restart").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("camera_discard_confirm").performClick()
        waitForTag("home_title")
        settle(2_000)
        assertTrue(compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty())
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    /**
     * A start that already waits for the camera screen is dropped as well when an alarm comes, so
     * that "Discard" after it does not start monitoring and end an alarm nobody acknowledged (F41).
     */
    @Test
    fun anAlarmDropsAStartThatWaits() {
        storeCamera()
        DeviceChecks.fixedForTests = READY.copy(batteryOptimized = true)
        open()
        editCameraName()

        tap()
        waitForTag("camera_discard_restart")
        instrumentation.runOnMainSync { MonitorMode.alarmSounding = true }
        try {
            waitForTag("camera_acknowledge")
            waitUntilGone("camera_discard")
        } finally {
            instrumentation.runOnMainSync { MonitorMode.alarmSounding = false }
        }
        waitUntilGone("camera_acknowledge")
        compose.onNodeWithTag("camera_back").performClick()
        waitForTag("camera_discard")
        assertTrue(compose.onAllNodesWithTag("camera_discard_restart").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("camera_discard_confirm").performClick()
        waitForTag("home_title")
        settle(2_000)
        assertTrue(compose.onAllNodesWithTag("start_check").fetchSemanticsNodes().isEmpty())
        assertEquals(WatchdogState.OFF, MonitorMode.state)
    }

    private fun editCameraName() {
        waitForTag("home_camera")
        compose.onNodeWithTag("home_camera").performClick()
        // Issue #250: with two cameras the symbol opens their list; the camera in use is edited.
        compose.waitUntil(10_000) { compose.hasCameraTag("camera_name") || compose.hasCameraTag("cameras_screen") }
        if (compose.hasCameraTag("cameras_screen")) {
            compose.onNodeWithTag("cameras_row_${CameraStore(context).selectedId}").performClick()
        }
        waitForTag("camera_name")
        typeCameraName()
    }

    /**
     * Types the new name and waits until the keyboard and the field have come to rest, before any
     * test sends the tap.
     *
     * The tap brings the activity to the front again and so restarts the keyboard's input. If that
     * restart comes within about 140 ms of the edit, the input connection Compose's legacy text
     * field hands the keyboard still holds the old text, and when the keyboard ends its batch edit
     * that connection writes the old name back. The form then has no change, and the tap leaves
     * the page without asking. A probe showed it on API 33 (run 51505871952): with the tap right
     * after typing 10 of 240 runs of these tests turned red, with this wait 0 of 240.
     *
     * So these tests no longer cover an input restart within about 140 ms of an edit; they cover
     * the tap on a page whose edit has settled.
     */
    private fun typeCameraName() {
        compose.onNodeWithTag("camera_name").performScrollTo().performTextReplacement(EDITED_NAME)
        compose.waitUntilAtRest("camera_name")
    }

    private fun fieldText(tag: String): String =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun waitUntilGone(tag: String) {
        compose.waitUntilNotShown(tag, hasTestTag(tag), 10_000)
    }

    /** S4: the switch is on the page "Display" of the settings and is stored. */
    @Test
    fun theSwitchIsInTheDisplaySettings() {
        open()
        compose.openSetting("settings_start_after_restart")
        assertFalse(SettingsStore(context).load().startAfterBoot)

        compose.onNodeWithTag("settings_start_after_restart").performScrollTo().performClick()
        waitUntil("the setting is stored", 10_000) { SettingsStore(context).load().startAfterBoot }
    }

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    /** What Android sends once the phone has started and has been unlocked. */
    private fun boot() {
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
    }

    /** What a tap on the notification does while the app is open. */
    private fun tap() {
        checkNotNull(scenario).onActivity { it.startActivity(RestartNotice.tapIntent(it)) }
    }

    /** Sends a tap of a notification the way Android does, from the app in front. */
    private fun send(tap: PendingIntent) {
        val options = ActivityOptions.makeBasic()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        }
        tap.send(context, 0, null, null, null, null, options.toBundle())
    }

    /** Refused requests, counted by the app whether its log line was held back or not. */
    private fun refusals(): Int = MainActivity.ForTests.refusals

    private fun noticeShown(): Boolean = notifications.activeNotifications.any { it.id == RestartNotice.NOTIFICATION_ID }

    private fun starts(): Int = DiagnosticLog.text().split("start monitoring,").size - 1

    private fun storeCamera(name: String = "Test camera") {
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(cameraUrl)) { "the test camera has credentials" }
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = name, mainUrl = RtspUrl.redacted(cameraUrl)),
            credentials = Credentials(user, password),
        )
        store.save(camera)
        store.selectedId = camera.id
    }

    private fun clear() {
        clearCameras()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        marker.wasMonitoring = false
        // Also what a failed start leaves behind.
        notifications.cancelAll()
        context.getSharedPreferences("start_ticket", Context.MODE_PRIVATE).edit().clear().commit()
        MainActivity.ForTests.resetRefusals()
        MonitorMode.notice = ""
    }

    private fun clearCameras() {
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** Also right after [tap], which pauses the activity for a moment (see [countOnScreen]). */
    private fun waitForTag(tag: String) {
        compose.waitUntilShown(tag, hasTestTag(tag), 10_000)
    }

    /**
     * Lets time pass. While the activity is open, the screens must keep working meanwhile: under
     * the rule of the test they only do so while the test waits through the rule.
     */
    private fun settle(ms: Long) {
        if (scenario == null) SystemClock.sleep(ms) else runCatching { compose.waitUntil(ms) { false } }
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            settle(100)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val EDITED_NAME = "Edited camera"
        const val OTHER_NAME = "Other camera"
        const val REFUSED = "request to start monitoring without the ticket of a notification"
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
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
