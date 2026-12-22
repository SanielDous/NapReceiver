package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.discovery.FoundCamera
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.theme.NapPalette
import io.github.sanieldous.napreceiver.core.view.WindowShape
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.device.DeviceChecks
import io.github.sanieldous.napreceiver.discovery.CameraSearch
import io.github.sanieldous.napreceiver.discovery.SearchState
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.ui.Accessibility
import java.io.File
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #161: the phone and tablet screenshots of the store listing, taken of the real app against
 * the test camera of `e2e/store/` (a drawn nursery and a soft steady tone), in one language per
 * run. Run by `.github/workflows/store-screenshots.yml` only, with the instrumentation arguments
 * `storeScreenshots=true` and `storeLocale` (de-DE, en-US, es-ES, fr-FR, it-IT, nl-NL, pl-PL or
 * pt-BR); in the normal test runs it is skipped.
 *
 * Each picture is the whole screen as Android shows it (status bar in demo mode, set by the
 * workflow), saved as `store/<n>-<name>.png` with the other extra output of the run. The workflow
 * puts them under `fastlane/metadata/android/<language>/images/phoneScreenshots/<n>.png`, those of
 * the tablet (in landscape, where picture 3 is not turned) under `tenInchScreenshots`. Nothing
 * here is drawn by the test: the app shows what it shows with that camera, apart from three states
 * the test fixes (spec R5a): the device checks, no accessibility service, and the search for
 * cameras in the setup, which reports one camera with a documentation address (RFC 5737) instead of searching
 * the emulator's network ([CameraSearch.resultsForTests]); the camera that streams is reached
 * through a [TcpRelay], whose address is never on screen.
 *
 * It must not share an emulator with other tests: it and `e2e/store/take-screenshots.sh` leave
 * the phone changed (system language, clock, snoozed notifications, dark mode, status bar demo
 * mode, heads-up notifications off, mobile data off), which the other tests do not expect.
 */
@RunWith(AndroidJUnit4::class)
class StoreScreenshotsTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val cameraUrl: String = arguments.getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val languageTag: String = arguments.getString("storeLocale") ?: "en-US"
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        assumeTrue("store screenshots are taken by store-screenshots.yml only", arguments.getString("storeScreenshots") == "true")
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        // A phone that is ready for the night: no checks before the start stand in the way.
        DeviceChecks.fixedForTests = READY
        // Only sooner: the picture of the notification comes after seconds instead of a minute.
        MonitorService.backgroundDelayForTestsMs = BACKGROUND_DELAY_MS
        MonitorService.pictureIntervalForTestsMs = PICTURE_INTERVAL_MS
        // The test's own connection to Android (UiAutomation, for the screenshots) counts as an
        // accessibility service, which would keep the controls of the full screen; a phone at
        // night has none.
        Accessibility.forTests = false
        // F9a: closing the app for picture 4 would show the hint that the sound keeps playing, a
        // toast that may still stand in the picture of the notification shade.
        LeaveNotice.forTests = {}
        // The search of the setup would find the test camera under the emulator's own address,
        // which no store picture shows: it finds a camera at a documentation address, and goes on.
        CameraSearch.resultsForTests = flow {
            emit(SearchState(cameras = listOf(FOUND_CAMERA)))
            awaitCancellation()
        }
        MonitorMode.notice = ""
        DiagnosticLog.clear()
        useLanguage()
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
    }

    @After
    fun tearDown() {
        if (arguments.getString("storeScreenshots") != "true") return
        try {
            shell("cmd statusbar collapse")
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
                scenario?.close()
                Cleanup.clearStores(context)
            } finally {
                // The hooks go back whatever failed above, so that no later test inherits them.
                DeviceChecks.fixedForTests = null
                Accessibility.forTests = null
                LeaveNotice.forTests = null
                CameraSearch.resultsForTests = null
                MonitorService.backgroundDelayForTestsMs = null
                MonitorService.pictureIntervalForTestsMs = null
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * The seven pictures, in the order of the store: the home screen while monitoring, the alarm
     * when the camera is gone, the full screen in landscape, the notification with its picture,
     * the settings, the setup of a camera and the small window of picture-in-picture above another
     * page. Taken in another order, so that one monitoring run serves them all: the setup first,
     * before any camera exists, the settings before the start (while monitoring runs they say that
     * changes apply at the next start), and the alarm last.
     */
    @Test
    fun theStorePictures() {
        // 6: the setup of a camera, at its page "find": the search runs and has found one camera.
        // The arcs and the spinner of the search move while animations are on; with them off (as
        // the workflow starts the emulator) they stand still, so the picture is the same each run.
        checkPageColours()
        val animations = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        check(animations == 0f) { "animations are on (animator duration scale $animations); the search would be caught half way" }
        open()
        waitForTag("home_setup_camera")
        compose.onNodeWithTag("home_setup_camera").performClick()
        waitForTag("camera_find_radar")
        waitForTag("camera_search_result_${FOUND_CAMERA.host}")
        settle(CALM_MS)
        shoot(6, "search")
        close()

        // The camera that streams, stored as the setup would store it, and the picture in the
        // notification and picture-in-picture switched on, as in the settings (picture 5 names
        // both under "Display").
        storeCamera()
        SettingsStore(context).save(AppSettings(notificationPicture = true, pictureInPicture = true))

        // 5: the list of the settings.
        open()
        waitForTag("home_settings")
        compose.onNodeWithTag("home_settings").performClick()
        waitForTag("settings_back")
        waitUntilCount("screen_area", 1)
        settle(CALM_MS)
        shoot(5, "settings")
        compose.onNodeWithTag("settings_back").performClick()

        // 1: the home screen while monitoring: picture, state and level.
        waitForTag("home_start")
        compose.onNodeWithTag("home_start").performClick()
        waitUntil("monitoring is connected", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the first frame is on the screen", FRAME_MS) { FIRST_FRAME_ON_SCREEN in DiagnosticLog.text() }
        waitForTag("home_level_bar")
        settle(CALM_MS)
        shoot(1, "home")

        // 3: the full screen, turned to landscape, once its controls have gone.
        waitForTag("home_fullscreen")
        compose.onNodeWithTag("home_fullscreen").performClick()
        waitForTag("home_fullscreen_state_line")
        turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) { width, height -> width > height }
        waitForTag("home_fullscreen_state_line")
        hideFullScreenControls()
        settle(CALM_MS)
        shoot(3, "fullscreen-landscape", statusBar = false)
        turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) { width, height -> width < height }
        checkNotNull(scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitUntilGone("home_fullscreen_state_line")
        checkNotNull(scenario).onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        waitForTag("home_state")

        // 4: the app closed, the notification shade with the media card and its picture.
        MediaCard(instrumentation).use { card ->
            checkNotNull(scenario).moveToState(Lifecycle.State.DESTROYED)
            scenario = null
            waitUntil("a picture on the media card", PICTURE_MS) { card.artwork != null }
            snoozeOtherNotifications()
            fixClock()
            // Wait for a picture taken at the fixed time, so that its time below the state is that.
            // (The camera sends a still: a newer picture can be the same bytes, its time not.)
            waitUntil("a picture at the fixed time: ${card.subtitle}", PICTURE_MS) { FIXED_TIME in card.subtitle }
            shell("cmd statusbar expand-notifications")
            SystemClock.sleep(SYSTEM_UI_MS)
            shoot(4, "notification", statusBar = false)
            shell("cmd statusbar collapse")
            SystemClock.sleep(SHADE_MS)
        }

        // 7: the small window of picture-in-picture above a plain page of notes, in its usual
        // corner: the app opened again from the home screen, left with the home key as a user
        // leaves it, and the page brought to the front over the launcher.
        DiagnosticLog.clear()
        open()
        waitForTag("home_state")
        waitUntil("monitoring is connected again", CONNECT_MS) { MonitorMode.foreground && MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("Android knows to open the window", UI_WAIT_MS) { PIP_WISH_ON in DiagnosticLog.text() }
        val frames = MonitorService.shownVideoFrames
        waitUntil("the picture is on the screen again", FRAME_MS) { MonitorService.shownVideoFrames > frames + MIN_FRAMES }
        settle(CALM_MS)
        shell("input keyevent KEYCODE_HOME")
        waitUntil("the window of picture-in-picture is open", PIP_MS) { inWindow() }
        shell(
            "am start -n ${instrumentation.context.packageName}/${NeutralPageActivity::class.java.name} " +
                "--es ${NeutralPageActivity.EXTRA_LANGUAGE} $languageTag",
        )
        waitUntil("the page of notes is in front", PIP_MS) { NeutralPageActivity::class.java.name in focusedWindow() }
        val inWindowFrames = MonitorService.shownVideoFrames
        waitUntil("the picture goes on in the window", FRAME_MS) { MonitorService.shownVideoFrames > inWindowFrames + MIN_FRAMES }
        check(inWindow() && MonitorMode.foreground && MonitorMode.state == WatchdogState.CONNECTED) {
            "the window shows the monitoring: in the window ${inWindow()}, state ${MonitorMode.state}"
        }
        demo("notifications -e visible false")
        settle(SYSTEM_UI_MS)
        shoot(7, "picture-in-picture", waitForCompose = false)
        // Back into the app from the window, as a tap on the app's icon brings it.
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitUntil("the window is closed into the app", PIP_MS) { !inWindow() && MonitorMode.foreground }

        // 2: the camera is gone: after the detection time and the grace period, the alarm.
        waitForTag("home_state")
        checkNotNull(relay).cut()
        waitUntil("the alarm", ALARM_MS) { MonitorMode.state == WatchdogState.ALARM }
        waitForTag("home_acknowledge")
        // The app's notification, posted after the workflow set demo mode, stood as an icon next to
        // the clock; demo mode hides notification icons again only when told once more. Picture 2
        // is the last, so nothing taken after it sees System UI redraw for this.
        demo("notifications -e visible false")
        settle(SYSTEM_UI_MS)
        shoot(2, "alarm")
    }

    /**
     * Sets the language of the app the way a user does for one app (per-app language, Android 13),
     * and waits until the app has it. The phone itself is started in the same language by the
     * workflow, so that what Android draws around the app (status bar, notification shade) matches.
     */
    private fun useLanguage() {
        val wanted = LocaleList.forLanguageTags(languageTag)
        instrumentation.runOnMainSync { context.getSystemService(LocaleManager::class.java).applicationLocales = wanted }
        waitUntil("the app speaks $languageTag", LANGUAGE_MS) { context.resources.configuration.locales[0].language == wanted[0].language }
        val system = Resources.getSystem().configuration.locales[0]
        if (system.language != wanted[0].language) {
            Log.w(LOG_TAG, "the phone speaks $system, not $languageTag: Android's own words around the app are in that language")
        }
    }

    /** The page behind picture 7 has the colours of the app's dark scheme. */
    private fun checkPageColours() {
        val dark = NapPalette.dark
        check(NeutralPageActivity.BACKGROUND == dark.background.toInt()) { "the page's background is not NapPalette.dark.background" }
        check(NeutralPageActivity.ON_BACKGROUND == dark.onBackground.toInt()) { "the page's text is not NapPalette.dark.onBackground" }
        check(NeutralPageActivity.SURFACE_CONTAINER == dark.surfaceContainer.toInt()) { "the page's cards are not NapPalette.dark.surfaceContainer" }
        check(NeutralPageActivity.TERTIARY == dark.tertiary.toInt()) { "the page's headings are not NapPalette.dark.tertiary" }
    }

    /** A camera name as anybody might give it, in the language of the app; not a household's. */
    private fun cameraName(): String = CAMERA_NAMES[context.resources.configuration.locales[0].language] ?: CAMERA_NAMES.getValue("en")

    private fun storeCamera() {
        val route = checkNotNull(relay).route(cameraUrl)
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(route)) { "the test camera has credentials" }
        val store = CameraStore(context)
        val camera = Camera(
            id = store.newId(),
            settings = CameraSettings(name = cameraName(), mainUrl = RtspUrl.redacted(route)),
            credentials = Credentials(user, password),
        )
        store.save(camera)
        store.selectedId = camera.id
    }

    /** Whether the app's activity is in the small window of picture-in-picture. */
    private fun inWindow(): Boolean {
        var shown = false
        runCatching { checkNotNull(scenario).onActivity { shown = it.isInPictureInPictureMode } }
        return shown
    }

    /** The window that has the focus, as Android names it ("mCurrentFocus=Window{... package/class}"). */
    private fun focusedWindow(): String = shell("dumpsys window").lines().firstOrNull { "mCurrentFocus=" in it }.orEmpty()

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun close() {
        scenario?.close()
        scenario = null
    }

    /**
     * What the emulator itself shows in the notification shade (a keyboard set up, the serial
     * console) is snoozed for a day: a phone in use has none of that. The app's own stay.
     */
    private fun snoozeOtherNotifications() {
        val keys = shell("cmd notification list").lines().map { it.trim() }.filter { it.isNotEmpty() && "|${context.packageName}|" !in it }
        for (key in keys) {
            Log.i(LOG_TAG, "snooze $key: ${shell("cmd notification snooze --for $DAY_MS $key").trim()}")
        }
    }

    /**
     * The clock of the phone at the time the status bar shows in demo mode (set by the workflow),
     * so that a time the app writes (the picture in the notification) is the same in every run.
     * Needs root, which the emulator images of the pipeline give; without it the time is today's.
     */
    private fun fixClock() {
        shell("settings put global auto_time 0")
        val answer = shell("su 0 date $FIXED_DATE")
        Log.i(LOG_TAG, "clock set: $answer")
    }

    /**
     * Saves the whole screen, as Android composes it, without an alpha channel (Play wants none).
     * The clock is set first, so that a time Android or the app writes is that of the status bar.
     */
    private fun shoot(number: Int, name: String, statusBar: Boolean = true, waitForCompose: Boolean = true) {
        fixClock()
        for (attempt in 1..STATUS_BAR_TRIES) {
            if (scenario != null) settle(POLL_MS)
            // In the window of picture-in-picture the activity is not resumed, which the rule of
            // Compose waits for in vain.
            if (waitForCompose) compose.waitForIdle()
            val opaque = save("store/$number-$name.png")
            Log.i(LOG_TAG, "store picture $number ($name): ${opaque.width}x${opaque.height}")
            if (!statusBar || wifiShown(opaque)) return
            Log.w(LOG_TAG, "store picture $number ($name), try $attempt: no Wi-Fi icon left of the battery")
            refreshWifi()
        }
        error("store picture $number ($name): the status bar shows no Wi-Fi icon after $STATUS_BAR_TRIES tries")
    }

    /**
     * In some runs the collapsed status bar lost its Wi-Fi icon although demo mode was set (issue
     * #161, PR 177); sending the same values again changed nothing, so the icon is hidden and
     * shown, a real change System UI redraws. Only after a picture without it: sent before every
     * picture, these commands also changed how System UI drew the notification shade of picture 4.
     */
    private fun refreshWifi() {
        demo("network -e wifi hide")
        SystemClock.sleep(STATUS_BAR_MS)
        demo("network -e wifi show -e level 4 -e fully true")
        demo("network -e mobile hide")
        SystemClock.sleep(STATUS_BAR_MS)
    }

    private fun demo(command: String) {
        shell("am broadcast -a com.android.systemui.demo -e command $command")
    }

    /**
     * Whether the status bar of [picture] shows two icons at its right end, the Wi-Fi icon left of
     * the battery: groups of light columns in its last [STATUS_ICONS_DP], apart by a gap.
     */
    private fun wifiShown(picture: Bitmap): Boolean {
        val system = Resources.getSystem()
        val id = system.getIdentifier("status_bar_height", "dimen", "android")
        val height = if (id != 0) system.getDimensionPixelSize(id) else (STATUS_BAR_FALLBACK_DP * system.displayMetrics.density).toInt()
        val density = system.displayMetrics.density
        val from = picture.width - (STATUS_ICONS_DP * density).toInt()
        val gap = (ICON_GAP_DP * density).toInt().coerceAtLeast(1)
        var groups = 0
        var empty = gap
        for (x in from until picture.width) {
            val light = (0 until height).any { y -> lightness(picture.getPixel(x, y)) > LIGHT }
            if (light) {
                if (empty >= gap) groups++
                empty = 0
            } else {
                empty++
            }
        }
        Log.i(LOG_TAG, "status bar: $groups groups of icons at its right end")
        return groups >= 2
    }

    private fun lightness(color: Int): Int = maxOf(color shr 16 and 0xff, color shr 8 and 0xff, color and 0xff)

    /** The whole screen, without alpha, into the extra output of the run. */
    private fun save(path: String): Bitmap {
        val dir = checkNotNull(arguments.getString("additionalTestOutputDir")) { "the runner names no folder for extra output" }
        val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot for $path" }
        val opaque = screen.copy(Bitmap.Config.ARGB_8888, true)
        opaque.setHasAlpha(false)
        val file = File(dir, path)
        file.parentFile?.mkdirs()
        file.outputStream().use { check(opaque.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it)) { "$path not written" } }
        return opaque
    }

    /**
     * The controls of the full screen go by themselves 5 seconds after the last touch, with nobody
     * touching anything here either. The rule drives the app's effects with its test clock, which
     * moves on by itself only frame by frame while Compose has work; on the calm full screen it
     * hardly does, and the 5 seconds outlasted 15 seconds of real time in some runs (issue #172).
     * So the test lets the time pass on that clock; on a phone it is Android's clock.
     */
    private fun hideFullScreenControls() {
        compose.mainClock.advanceTimeBy(CONTROLS_MS)
        waitUntil("the controls of the full screen have gone by themselves", UI_WAIT_MS) { count("home_fullscreen_controls") == 0 }
    }

    /**
     * Turns the activity and waits until its window has turned. Not on a tablet: Android 16
     * ignores the orientation an app asks for on a large screen (smallest width from 600 dp) when
     * it targets API 36 or later, as this one does, so the tablet stays as it stands, in landscape.
     */
    private fun turn(orientation: Int, turned: (Int, Int) -> Boolean) {
        if (WindowShape.isLarge(context.resources.configuration.smallestScreenWidthDp)) return
        checkNotNull(scenario).onActivity { it.requestedOrientation = orientation }
        waitUntil("the screen has turned", TURN_MS) {
            var done = false
            checkNotNull(scenario).onActivity { activity ->
                val root = activity.window.decorView
                done = turned(root.width, root.height)
            }
            done
        }
        settle(CALM_MS)
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    private fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun waitForTag(tag: String) {
        compose.waitUntil(UI_WAIT_MS) { count(tag) > 0 }
    }

    private fun waitUntilGone(tag: String) {
        compose.waitUntil(UI_WAIT_MS) { count(tag) == 0 }
    }

    private fun waitUntilCount(tag: String, expected: Int) {
        compose.waitUntil(UI_WAIT_MS) { count(tag) == expected }
    }

    /** Lets time pass while the screens keep working. */
    private fun settle(ms: Long) {
        runCatching { compose.waitUntil(ms) { false } }
    }

    /** Waits against the clock of the device, while the screens keep working (see FullScreenE2eTest). */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            if (scenario != null) settle(POLL_MS) else SystemClock.sleep(POLL_MS)
        }
        // What the screen showed then, next to the pictures (not among them), for the reason.
        runCatching { save("failed.png") }
        throw AssertionError("Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}. Log: ${DiagnosticLog.text()}")
    }

    private companion object {
        const val LOG_TAG = "StoreScreenshotsTest"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /**
         * What the search of the setup finds: a camera that answers ONVIF and RTSP, as many do,
         * with a name and model as such a camera reports them, at a documentation address
         * (RFC 5737), no real camera.
         */
        /** The name of the camera per language of the app (the language of the tag, "pt" for pt-BR). */
        val CAMERA_NAMES = mapOf(
            "en" to "Nursery",
            "de" to "Kinderzimmer",
            "es" to "Cuarto del bebé",
            "fr" to "Chambre de bébé",
            "it" to "Cameretta",
            "nl" to "Babykamer",
            "pl" to "Pokój dziecka",
            "pt" to "Quarto do bebê",
        )

        val FOUND_CAMERA = FoundCamera(host = "192.0.2.10", name = "IPC", model = "HD Camera", rtspPorts = listOf(RTSP_PORT), onvif = true)

        /** 16 June 2026, 07:30:00, as MMDDhhmmCCYY.ss for toybox date; the status bar says 07:30 as well. */
        const val FIXED_DATE = "061607302026.00"

        /** How the picture's time reads in every language ("07:30", "7:30"). */
        const val FIXED_TIME = "7:30"

        /** What the service writes once the picture is on the screen (MonitorService). */
        const val FIRST_FRAME_ON_SCREEN = "first video frame on the screen"

        /** What the activity writes once Android knows to open the window when the user leaves (MainActivity). */
        const val PIP_WISH_ON = "picture-in-picture when leaving the app: on"

        /** Frames shown before a picture counts as running (the camera sends a still). */
        const val MIN_FRAMES = 10L
        const val PIP_MS = 10_000L
        const val BACKGROUND_DELAY_MS = 500L
        const val PICTURE_INTERVAL_MS = 2_000L
        const val LANGUAGE_MS = 10_000L
        const val CONNECT_MS = 30_000L
        const val FRAME_MS = 20_000L
        const val PICTURE_MS = 30_000L

        /** The default detection time and grace period (5 s and 30 s), and room for a slow runner. */
        const val ALARM_MS = 90_000L
        const val TURN_MS = 10_000L

        /** How often a picture is taken again when its status bar lost the Wi-Fi icon. */
        const val STATUS_BAR_TRIES = 3

        /** Time for System UI to redraw its icons after a command of demo mode. */
        const val STATUS_BAR_MS = 1_000L

        /** The right end of the status bar that holds the Wi-Fi icon and the battery. */
        const val STATUS_ICONS_DP = 96
        const val ICON_GAP_DP = 2
        const val STATUS_BAR_FALLBACK_DP = 24
        const val LIGHT = 160
        const val UI_WAIT_MS = 10_000L
        const val POLL_MS = 100L

        /** Long enough for transitions, the level bar and a new frame of the picture. */
        const val CALM_MS = 3_000L

        /** The controls of the full screen go 5 seconds after the last touch; a little more. */
        const val CONTROLS_MS = 6_000L
        const val DAY_MS = 86_400_000L
        const val SHADE_MS = 2_000L

        /**
         * System UI animates what changes in it (the chip of the alarm notification in the status
         * bar, the icons of the tiles above the shade); a picture taken before the end caught them
         * half way, differently in each run.
         */
        const val SYSTEM_UI_MS = 6_000L
        const val PNG_QUALITY = 100

        val READY = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = false,
            batteryPercent = 100,
            charging = false,
            localNetworkAllowed = true,
            notificationsAllowed = true,
        )
    }
}
