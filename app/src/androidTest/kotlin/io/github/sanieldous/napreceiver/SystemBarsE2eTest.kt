package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.WindowInsetsController
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.Theme
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.ui.Accessibility
import io.github.sanieldous.napreceiver.ui.ThemeChoice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #171: the symbols of the status and the navigation bar follow the look of the app (section
 * 14.2, "Design"), not that of the phone: light on the dark app, dark on the light one. On every
 * screen, after turning the phone, after a change of the phone's dark mode while the app is open,
 * and after the full screen, which hides the bars and brings them back. The activity handles turns
 * and the dark mode itself, so it is not built anew then.
 *
 * Both choices of the app with the phone light and dark. The phone's dark mode is set with
 * `cmd uimode night` and set back afterwards.
 */
@RunWith(AndroidJUnit4::class)
class SystemBarsE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private var scenario: ActivityScenario<MainActivity>? = null
    /** The word the phone had for its dark mode ("yes", "no", "auto", "custom"), set back afterwards. */
    private var nightBefore: String? = null

    /** The tests open the activity themselves, after they have prepared what it finds. */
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
        SetupMarker(context).finished = true
        // The controls of the full screen stay: the test looks at the bars, not at them.
        Accessibility.forTests = true
        MonitorMode.notice = ""
        nightBefore = Regex("Night mode: (\\w+)").find(shell("cmd uimode night"))?.groupValues?.get(1)
    }

    @After
    fun tearDown() {
        try {
            close()
            Cleanup.stopMonitoring(context)
        } finally {
            nightBefore?.let { shell("cmd uimode night $it") }
            Accessibility.forTests = null
            Cleanup.clearStores(context)
            SetupMarker(context).finished = true
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /** The setup, the home screen and the settings, upright and in landscape, in each look. */
    @Test
    fun theBarsFollowTheAppOnEveryScreenAndThroughTurns() {
        for (look in LOOKS) {
            phone(dark = look.phoneDark)
            SettingsStore(context).save(AppSettings(theme = look.theme))

            SetupMarker(context).finished = false
            open(look)
            waitForTag("safety_note")
            assertBars(look, "setup")
            turnAround(look, "setup")
            close()

            SetupMarker(context).finished = true
            open(look)
            waitForTag("home_settings")
            assertBars(look, "home")
            turnAround(look, "home")
            compose.onNodeWithTag("home_settings").performClick()
            waitForTag("settings_back")
            assertBars(look, "settings")
            turnAround(look, "settings")
            compose.onNodeWithTag("settings_back").performClick()
            waitForTag("home_settings")
            assertBars(look, "home, back from the settings")
            close()
        }
    }

    /** The phone changes its dark mode while the app is open: "dark" stays dark, "like the phone" follows. */
    @Test
    fun theBarsFollowTheAppWhenThePhoneChangesItsDarkMode() {
        for (theme in Theme.entries) {
            phone(dark = true)
            SettingsStore(context).save(AppSettings(theme = theme))
            open(Look(theme, phoneDark = true))
            waitForTag("home_settings")
            assertBars(Look(theme, phoneDark = true), "home")
            phone(dark = false)
            assertBars(Look(theme, phoneDark = false), "home, the phone turned light")
            phone(dark = true)
            assertBars(Look(theme, phoneDark = true), "home, the phone turned dark again")
            close()
        }
    }

    /**
     * The way of the issue: monitoring runs, the full screen opens, the phone turns to landscape
     * and back, the full screen closes, then the settings open. The phone is light.
     */
    @Test
    fun theBarsAreRightAfterTheFullScreenAndTurning() {
        for (theme in Theme.entries) {
            val look = Look(theme, phoneDark = false)
            phone(dark = false)
            SettingsStore(context).save(AppSettings(theme = theme))
            open(look)
            waitForTag("home_settings")
            DiagnosticLog.clear()
            // The app is on screen, so Android lets it start the service.
            ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
            waitUntil("monitoring is connected", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
            waitForTag("home_fullscreen")
            assertBars(look, "home while monitoring")

            compose.onNodeWithTag("home_fullscreen").performClick()
            waitForTag("home_fullscreen_state_line")
            turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) { width, height -> width > height }
            waitForTag("home_fullscreen_state_line")
            turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) { width, height -> width < height }
            waitForTag("home_fullscreen_state_line")
            checkNotNull(scenario).onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitUntilGone("home_fullscreen_state_line")
            waitForTag("home_settings")
            assertBars(look, "home after the full screen")

            compose.onNodeWithTag("home_settings").performClick()
            waitForTag("settings_back")
            assertBars(look, "settings after the full screen")
            compose.onNodeWithTag("settings_back").performClick()
            waitForTag("home_settings")
            Cleanup.stopMonitoring(context)
            close()
            Cleanup.waitUntilServiceIsGone(context)
        }
    }

    /** A choice of the app and the phone's dark mode, and what the app looks like then. */
    private data class Look(val theme: Theme, val phoneDark: Boolean) {
        val appDark: Boolean get() = theme == Theme.DARK || phoneDark
    }

    /**
     * What the bars say about their symbols: dark ("light bars") only on the light app.
     *
     * Read from the window's own controller, which holds the appearance the window gives Android.
     * Not through `WindowInsetsControllerCompat`: up to Android 14 (API 34) its getters read the old
     * flags of the decor view (`SYSTEM_UI_FLAG_LIGHT_STATUS_BAR`), which Android ignores once the
     * app sets the appearance on the controller, as [io.github.sanieldous.napreceiver.ui.NapTheme]
     * does. On Android 13 they said "light symbols" while the screen showed dark ones (big run
     * 51206797252, recording of API 33).
     */
    private fun assertBars(look: Look, where: String) {
        settle(SETTLE_MS)
        var lightStatus = false
        var lightNavigation = false
        checkNotNull(scenario).onActivity { activity ->
            val appearance = checkNotNull(activity.window.insetsController).systemBarsAppearance
            lightStatus = (appearance and WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS) != 0
            lightNavigation = (appearance and WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS) != 0
        }
        val wanted = !look.appDark
        assertEquals("$look, $where: dark symbols in the status bar", wanted, lightStatus)
        assertEquals("$look, $where: dark symbols in the navigation bar", wanted, lightNavigation)
    }

    /** To landscape and upright again, with a look at the bars in each. */
    private fun turnAround(look: Look, where: String) {
        turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) { width, height -> width > height }
        assertBars(look, "$where in landscape")
        turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) { width, height -> width < height }
        assertBars(look, "$where upright again")
    }

    /** Sets the phone's dark mode and waits until the app's resources have it. */
    private fun phone(dark: Boolean) {
        shell("cmd uimode night ${if (dark) "yes" else "no"}")
        waitUntil("the phone is ${if (dark) "dark" else "light"}", TURN_MS) {
            val night = if (scenario == null) {
                context.resources.configuration.uiMode
            } else {
                var mode = 0
                checkNotNull(scenario).onActivity { mode = it.resources.configuration.uiMode }
                mode
            }
            (night and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) == dark
        }
    }

    /** Opens the app and waits until it has read its choice of the look from the settings. */
    private fun open(look: Look) {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitUntil("the app has read its look", UI_WAIT_MS) { ThemeChoice.followSystem == (look.theme == Theme.FOLLOW_SYSTEM) }
    }

    private fun close() {
        scenario?.let { open ->
            open.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            open.close()
        }
        scenario = null
        // As at the start of the app, until it has read the settings.
        instrumentation.runOnMainSync { ThemeChoice.followSystem = false }
    }

    /** Turns the activity, which handles the change itself, and waits until its window has turned. */
    private fun turn(orientation: Int, turned: (Int, Int) -> Boolean) {
        checkNotNull(scenario).onActivity { it.requestedOrientation = orientation }
        waitUntil("the screen has turned", TURN_MS) {
            var done = false
            checkNotNull(scenario).onActivity { activity ->
                val root = activity.window.decorView
                done = turned(root.width, root.height)
            }
            done
        }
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
        throw AssertionError("Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}. Log: ${DiagnosticLog.text()}")
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val CONNECT_MS = 30_000L
        const val TURN_MS = 10_000L
        const val UI_WAIT_MS = 10_000L
        const val SETTLE_MS = 1_000L
        const val POLL_MS = 100L

        val LOOKS = Theme.entries.flatMap { theme -> listOf(false, true).map { Look(theme, phoneDark = it) } }
    }
}
