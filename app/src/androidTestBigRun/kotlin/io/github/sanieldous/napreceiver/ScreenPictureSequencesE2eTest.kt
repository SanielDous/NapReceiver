package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * F5, F8: the picture of the camera reaches the screen of the app on every way a user can take
 * within one run of the app: start, stop and start again, a turn, a change of language, home and
 * back, the small window and back, Back and open again, monitoring ended from the notification and
 * started again, the app opened right as the service ended, and the start by intent right after
 * the app opened, and monitoring ended from the notification while the app stays in front and
 * started again. The steps run in this order in one process, so that what one leaves behind meets
 * the next. Each step waits for frames on the screen and, where a new surface or decoder comes,
 * for "first video frame on the screen".
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ScreenPictureSequencesE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String = InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        SettingsStore(context).save(SETTINGS)
        DeviceChecks.fixedForTests = READY
        MonitorService.backgroundDelayForTestsMs = BACKGROUND_DELAY_MS
        MonitorService.screenLockedForTests = false
        MonitorMode.notice = ""
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        DiagnosticLog.clear()
        note("begins: ${ScreenSurfaceDump.describe()}")
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
            runCatching { AppLanguage.reset() }
            // The scenario's activity may be gone already (Back).
            runCatching { scenario?.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } }
            runCatching { scenario?.close() }
            Phone.finishAll(MainActivity::class.java)
        } finally {
            try {
                relay?.close()
            } finally {
                Cleanup.clearStores(context)
                DeviceChecks.fixedForTests = null
                MonitorService.backgroundDelayForTestsMs = null
                MonitorService.screenLockedForTests = null
                MonitorMode.notice = ""
                DiagnosticLog.verbose = false
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    @Test
    fun s01_startWithTheButton() {
        storeCamera()
        open()
        val mark = mark()
        startWithTheButton()
        assertNewPictureOnScreen("start with the button", mark)
    }

    @Test
    fun s02_stopAndStartAgainInTheApp() {
        storeCamera()
        open()
        startWithTheButton()
        assertNewPictureOnScreen("first start", 0)
        stopWithTheButton()
        val mark = mark()
        startWithTheButton()
        assertNewPictureOnScreen("started again in the app", mark)
        stopWithTheButton()
        val again = mark()
        startWithTheButton()
        assertNewPictureOnScreen("started a third time in the app", again)
    }

    @Test
    fun s03_turnThePhone() {
        storeCamera()
        open()
        startWithTheButton()
        assertNewPictureOnScreen("start", 0)
        scenario().onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        settle(SETTLE_MS)
        assertFramesOnScreen("turned to landscape")
        scenario().onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        settle(SETTLE_MS)
        assertFramesOnScreen("turned back upright")
    }

    @Test
    fun s04_changeTheLanguage() {
        storeCamera()
        open()
        startWithTheButton()
        assertNewPictureOnScreen("start", 0)
        AppLanguage.use(AppLanguage.others().first())
        settle(SETTLE_MS)
        assertFramesOnScreen("another language")
        AppLanguage.reset()
        settle(SETTLE_MS)
        assertFramesOnScreen("the language of the phone again")
    }

    @Test
    fun s05_homeAndBack() {
        storeCamera()
        open()
        startWithTheButton()
        assertNewPictureOnScreen("start", 0)
        shell("input keyevent KEYCODE_HOME")
        waitUntil("the app is out of sight", UI_MS) { !MonitorMode.foreground }
        waitUntil("the background stream", MODE_MS) { "mode change to the background stream" in DiagnosticLog.text() }
        val mark = mark()
        bringBack()
        assertNewPictureOnScreen("back from the home screen", mark)
    }

    @Test
    fun s06_smallWindowAndBack() {
        SettingsStore(context).save(SETTINGS.copy(pictureInPicture = true))
        storeCamera()
        open()
        startWithTheButton()
        assertNewPictureOnScreen("start", 0)
        val activity = activity()
        instrumentation.runOnMainSync {
            activity.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
        waitUntil("the small window", UI_MS) { runCatching { activity.isInPictureInPictureMode }.getOrDefault(false) }
        assertFramesOnScreen("in the small window")
        bringBack()
        waitUntil("out of the small window", UI_MS) { !activity.isInPictureInPictureMode }
        settle(SETTLE_MS)
        assertFramesOnScreen("back from the small window")
    }

    @Test
    fun s07_backAndOpenAgain() {
        storeCamera()
        open()
        startWithTheButton()
        assertNewPictureOnScreen("start", 0)
        shell("input keyevent KEYCODE_BACK")
        waitUntil("the app is closed", UI_MS) { Phone.activitiesIn(Stage.RESUMED).none { it is MainActivity } && !MonitorMode.foreground }
        waitUntil("the background stream", MODE_MS) { "mode change to the background stream" in DiagnosticLog.text() }
        val mark = mark()
        bringBack()
        assertNewPictureOnScreen("opened again after Back", mark)
    }

    @Test
    fun s08_endedFromTheNotificationAndStartedAgain() {
        storeCamera()
        open()
        startWithTheButton()
        assertNewPictureOnScreen("start", 0)
        shell("input keyevent KEYCODE_BACK")
        waitUntil("the app is closed", UI_MS) { Phone.activitiesIn(Stage.RESUMED).none { it is MainActivity } && !MonitorMode.foreground }
        scenario?.close()
        scenario = null
        Phone.finishAll(MainActivity::class.java)
        context.startService(MonitorService.stopIntent(context))
        waitUntil("monitoring is off", UI_MS) { MonitorMode.state == WatchdogState.OFF }
        Cleanup.waitUntilServiceIsGone(context)
        val mark = mark()
        open()
        startWithTheButton()
        assertNewPictureOnScreen("started again after the end from the notification", mark)
    }

    @Test
    fun s09_openedRightAsTheServiceEnds() {
        storeCamera()
        open()
        startWithTheButton()
        assertNewPictureOnScreen("start", 0)
        shell("input keyevent KEYCODE_BACK")
        waitUntil("the app is closed", UI_MS) { Phone.activitiesIn(Stage.RESUMED).none { it is MainActivity } && !MonitorMode.foreground }
        scenario?.close()
        scenario = null
        Phone.finishAll(MainActivity::class.java)
        context.startService(MonitorService.stopIntent(context))
        val mark = mark()
        // No wait for the end of the service: the app is opened while it ends.
        open()
        waitUntil("monitoring is off", UI_MS) { MonitorMode.state == WatchdogState.OFF }
        startWithTheButton()
        assertNewPictureOnScreen("started in an app opened as the service ended", mark)
    }

    @Test
    fun s10_startByIntentRightAfterTheAppOpened() {
        // The old start of CameraRestartE2eTest: no stored camera, the service by intent at once.
        open()
        val mark = mark()
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertNewPictureOnScreen("start by intent right after the app opened", mark)
    }

    /**
     * Monitoring ended from the notification while the app stays in front: the activity's
     * controller keeps the service and its session alive (MainActivity connects it once and never
     * again), so the start that follows must bring the picture through that same controller.
     */
    @Test
    fun s11_endedFromTheNotificationWhileTheAppIsInFront() {
        storeCamera()
        open()
        startWithTheButton()
        assertNewPictureOnScreen("start", 0)
        context.startService(MonitorService.stopIntent(context))
        waitUntil("monitoring is off", UI_MS) { MonitorMode.state == WatchdogState.OFF }
        val mark = mark()
        startWithTheButton()
        assertNewPictureOnScreen("started again after the end from the notification, the app in front", mark)
    }

    private fun storeCamera() {
        val routed = relay().route(cameraUrl)
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(routed)) { "the test camera has credentials" }
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            // A background stream of its own, so that leaving the app changes the stream (F10).
            settings = CameraSettings(
                name = "Test camera",
                mainUrl = RtspUrl.redacted(routed),
                backgroundUrl = RtspUrl.redacted(relay().route(cameraUrl.substringBeforeLast('/') + "/aac")),
            ),
            credentials = Credentials(user, password),
        )
        store.save(camera)
        store.selectedId = camera.id
    }

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun bringBack() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitUntil("the app is back in front", UI_MS) { MonitorMode.foreground && Phone.resumed<MainActivity>() != null }
    }

    private fun startWithTheButton() {
        waitUntil("the start button", UI_MS) { has("home_start") }
        compose.onNodeWithTag("home_start").performClick()
        waitUntil("monitoring starts or a hint asks first", UI_MS) { MonitorMode.state != WatchdogState.OFF || has("start_check_start") }
        if (MonitorMode.state == WatchdogState.OFF) compose.onNodeWithTag("start_check_start").performClick()
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    private fun stopWithTheButton() {
        waitUntil("the stop button", UI_MS) { has("home_stop") }
        compose.onNodeWithTag("home_stop").performClick()
        waitUntil("the question", UI_MS) { has("home_stop_confirm") }
        compose.onNodeWithTag("home_stop_confirm").performClick()
        waitUntil("monitoring is off", UI_MS) { MonitorMode.state == WatchdogState.OFF }
    }

    /** Where the log stands now; what follows is the step's. */
    private fun mark(): Int = DiagnosticLog.text().length

    private fun since(mark: Int): String = DiagnosticLog.text().let { if (it.length >= mark) it.substring(mark) else it }

    /** A new decoder or surface: "first video frame on the screen" after [mark], and frames after it. */
    private fun assertNewPictureOnScreen(step: String, mark: Int) {
        waitUntil("$step: the picture is on the screen", PICTURE_MS) { FIRST_FRAME_ON_SCREEN in since(mark) }
        assertFramesOnScreen(step)
        note("$step: ok")
    }

    /** The same surface: the screen has the video, and frames keep coming to it. */
    private fun assertFramesOnScreen(step: String) {
        val frames = MonitorService.shownVideoFrames
        waitUntil("$step: frames keep coming to the screen", PICTURE_MS) {
            MonitorMode.foreground && MonitorService.shownVideoFrames >= frames + MIN_FRAMES &&
                DiagnosticLog.text().lines().lastOrNull { "first video frame on" in it }?.endsWith(FIRST_FRAME_ON_SCREEN) == true &&
                DiagnosticLog.text().lines().lastOrNull { SURFACE_LINE.containsMatchIn(it) }?.contains("took its surface back") != true
        }
        note("$step: frames on the screen")
    }

    private fun has(tag: String): Boolean =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun settle(ms: Long) {
        val end = SystemClock.elapsedRealtime() + ms
        runCatching { compose.waitUntil(ms) { false } }
        val left = end - SystemClock.elapsedRealtime()
        if (left > 0) SystemClock.sleep(left)
    }

    private fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).close()
    }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            settle(POLL_MS)
        }
        val dump = ScreenSurfaceDump.describe()
        Log.i(LOG_TAG, "timed out waiting until $what\n$dump")
        DiagnosticLog.text().lines().chunked(LOG_CHUNK).forEach { Log.i(LOG_TAG, "app log:\n" + it.joinToString("\n")) }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}\n$dump\n" +
                DiagnosticLog.text().lines().filter { SURFACE_LINE.containsMatchIn(it) || "first video frame" in it || "MediaController" in it || "Media" in it }
                    .takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private fun note(what: String) = Log.i(LOG_TAG, what)

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun scenario(): ActivityScenario<MainActivity> = checkNotNull(scenario)

    private fun activity(): MainActivity {
        var found: MainActivity? = null
        scenario().onActivity { found = it }
        return checkNotNull(found)
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val LOG_TAG = "ScreenPicture"
        const val FIRST_FRAME_ON_SCREEN = "first video frame on the screen"
        val SURFACE_LINE = Regex("the screen (gave the video a|gave the video a new|took its) surface")
        val SETTINGS = AppSettings(
            detectionTimeSeconds = 3,
            gracePeriodSeconds = 30,
            maxReconnectDelaySeconds = 5,
            pictureInPicture = false,
            diagnosticLog = true,
        )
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
        const val BACKGROUND_DELAY_MS = 2_000L
        const val CONNECT_MS = 30_000L
        const val PICTURE_MS = 15_000L
        const val MODE_MS = 20_000L
        const val UI_MS = 15_000L
        const val SETTLE_MS = 1_500L
        const val MIN_FRAMES = 10L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
        const val LOG_CHUNK = 60
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
