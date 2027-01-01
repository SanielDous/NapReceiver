package io.github.sanieldous.napreceiver

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.start.DeviceState
import io.github.sanieldous.napreceiver.core.start.FirstStart
import io.github.sanieldous.napreceiver.core.start.SetupSituation
import io.github.sanieldous.napreceiver.core.start.SetupStep
import io.github.sanieldous.napreceiver.ui.NapColors
import io.github.sanieldous.napreceiver.ui.SetupScreen
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Issue #114, setup B: every page of the setup once, its states refused, partial and test alarm
 * sounding, and the setup in landscape and with twice the font, in German, as pictures with the
 * results (see [save]). The owner sees the pages there without a phone. The walk checks that each
 * page is there, and each picture gets the checks of every screen ([ScreenChecks], issue #264): no
 * text cut off or overlapped, the safety note and "Acknowledge alarm" in view, touch targets of
 * 48 dp, a label on whatever can be tapped. A picture that cannot be saved fails nothing. Android
 * 17's page for the local network is shown as well: the pages themselves do not depend on the
 * version of the emulator.
 */
@RunWith(AndroidJUnit4::class)
class SetupPicturesTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    /** The v2 rule, like the other UI tests: the old rules crash (see `CameraSetupUiTest`). */
    @get:Rule
    val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<ComponentActivity>? = null
    private val host = Host()

    /** Issue #264: what the checks of each picture found; the test fails once with all of them. */
    private val checks = ScreenChecks(compose)
    private val findings = ScreenFindings()

    @After
    fun tearDown() {
        scenario?.close()
        findings.assertNone("the pictures of the setup")
    }

    /** Each step once, as at a first start: nothing allowed yet, no camera, then the camera stored. */
    @Test
    fun everyStepOnce() {
        host.device = NOTHING_YET
        app()
        val names = mapOf(
            SetupStep.SAFETY_NOTE to "1-safety-note",
            SetupStep.LOCAL_NETWORK to "2-local-network",
            SetupStep.CAMERA to "3-camera",
            SetupStep.CONNECTION_TEST to "4-connection-test",
            SetupStep.NOTIFICATIONS to "5-notifications",
            SetupStep.BATTERY to "6-battery",
            SetupStep.TEST_ALARM to "7-test-alarm",
        )
        for (step in FirstStart.steps(host.situation)) {
            // The connection test with the camera set up in the step before.
            if (step == SetupStep.CONNECTION_TEST) instrumentation.runOnMainSync { host.camera = CAMERA }
            instrumentation.runOnMainSync { host.step = step }
            waitForPage()
            save("setup-${names.getValue(step)}")
        }
    }

    /** A: notifications allowed, B: refused after Android's question, C: the alarm screen missing. */
    @Test
    fun theStatesOfAStep() {
        host.step = SetupStep.NOTIFICATIONS
        host.device = NOTHING_YET.copy(notificationsAllowed = true)
        app()
        waitForPage()
        save("setup-state-done")

        instrumentation.runOnMainSync { host.device = NOTHING_YET }
        waitForTag("setup_allow")
        compose.onNodeWithTag("setup_allow").performClick()
        // Android's question covers the app for a moment; it comes back to the front with the answer.
        checkNotNull(scenario).moveToState(Lifecycle.State.STARTED)
        checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
        waitForTag("setup_without_text")
        waitForPage()
        compose.onNodeWithTag("setup_state").performScrollTo()
        save("setup-state-refused")
        compose.onNodeWithTag("setup_without_text").performScrollTo()
        save("setup-state-refused-unfolded")

        instrumentation.runOnMainSync { host.device = NOTHING_YET.copy(notificationsAllowed = true, fullScreenAllowed = false) }
        waitForTag("setup_full_screen")
        waitForPage()
        compose.onNodeWithTag("setup_full_screen").performScrollTo()
        save("setup-state-partial")
    }

    /** D: the test alarm sounds; the service is not asked for a sound. */
    @Test
    fun theTestAlarmSounding() {
        host.step = SetupStep.TEST_ALARM
        app()
        waitForTag("setup_alarm_start")
        compose.onNodeWithTag("setup_alarm_start").performClick()
        waitForTag("setup_alarm_sounding")
        waitForPage()
        save("setup-state-test-alarm-sounding")
    }

    /** "What happens without it?" unfolded on the camera step. */
    @Test
    fun whatHappensWithoutItUnfolded() {
        host.step = SetupStep.CAMERA
        app()
        waitForTag("setup_without")
        compose.onNodeWithTag("setup_without").performScrollTo().performClick()
        waitForTag("setup_without_text")
        compose.onNodeWithTag("setup_without_text").performScrollTo()
        waitForPage()
        save("setup-without-unfolded")
    }

    /** A phone in landscape: the graphic goes, the buttons stay at the bottom. */
    @Test
    fun inLandscape() {
        host.step = SetupStep.NOTIFICATIONS
        host.device = NOTHING_YET
        app(widthDp = LANDSCAPE_WIDTH_DP, heightDp = LANDSCAPE_HEIGHT_DP)
        waitForPage()
        save("setup-landscape")
    }

    /** Twice the font on a phone 320 dp wide: the safety note and a step with its buttons. */
    @Test
    fun withALargeFontOnANarrowPhone() {
        host.device = NOTHING_YET
        app(widthDp = SMALL_WIDTH_DP, heightDp = SMALL_HEIGHT_DP, fontScale = 2f)
        waitForPage()
        save("setup-font2-safety-note")
        instrumentation.runOnMainSync { host.step = SetupStep.NOTIFICATIONS }
        waitForPage()
        save("setup-font2-notifications")
    }

    /** A phone 360 dp wide, its bars taken off: every statement of the safety note in view at once. */
    @Test
    fun theSafetyNoteOnAUsualPhone() {
        app(widthDp = USUAL_WIDTH_DP, heightDp = USUAL_HEIGHT_DP)
        waitForPage()
        save("setup-safety-note-usual-phone")
    }

    /** The safety note with its graphic on phones of usual sizes, their bars taken off: nothing scrolls. */
    @Test
    fun theSafetyNoteWithItsGraphic() {
        app(widthDp = 360, heightDp = 740)
        waitForPage()
        save("setup-safety-note-360x740")
        scenario?.close()
        app(widthDp = 412, heightDp = 860)
        waitForPage()
        save("setup-safety-note-412x860")
        scenario?.close()
        app(widthDp = 320, heightDp = 640)
        waitForPage()
        save("setup-safety-note-320x640")
    }

    /** The light theme: a page with steps done, the current one and those to come, and a missing part. */
    @Test
    fun inTheLightTheme() {
        host.step = SetupStep.NOTIFICATIONS
        host.device = NOTHING_YET.copy(notificationsAllowed = true, fullScreenAllowed = false)
        app(light = true)
        waitForTag("setup_full_screen")
        waitForPage()
        save("setup-light-notifications")
        instrumentation.runOnMainSync {
            host.sounding = true
            host.step = SetupStep.BATTERY
        }
        waitForTag("setup_test_alarm_bar")
        waitForPage()
        save("setup-light-test-alarm-bar")
    }

    /** Landscape with twice the font while the test alarm sounds, then the notifications there. */
    @Test
    fun aLowWindowWithALargeFont() {
        host.step = SetupStep.TEST_ALARM
        host.sounding = true
        app(widthDp = LANDSCAPE_FONT2_WIDTH_DP, heightDp = LANDSCAPE_HEIGHT_DP, fontScale = 2f)
        waitForTag("setup_alarm_acknowledge")
        waitForPage()
        save("setup-low-font2-test-alarm")
        instrumentation.runOnMainSync {
            host.sounding = false
            host.step = SetupStep.NOTIFICATIONS
        }
        waitForPage()
        save("setup-low-font2-notifications")
    }

    /** A window 400 by 300, as a phone split in two, while the test alarm sounds. */
    @Test
    fun aSmallWindow() {
        host.step = SetupStep.TEST_ALARM
        host.sounding = true
        app(widthDp = LOW_WIDTH_DP, heightDp = LOW_HEIGHT_DP)
        waitForTag("setup_alarm_acknowledge")
        waitForPage()
        save("setup-low-400x300-test-alarm")
    }

    /** A test alarm left by "back": the bar under the step indicator stops it. */
    @Test
    fun theBarOfATestAlarmOnAnotherPage() {
        host.step = SetupStep.BATTERY
        host.sounding = true
        app()
        waitForTag("setup_test_alarm_bar")
        waitForPage()
        save("setup-test-alarm-bar")
    }

    /**
     * The pages as the activity shows them, in German, with a size and a font size of their own
     * where given, at a density that fits them on the emulator.
     */
    private fun app(widthDp: Int? = null, heightDp: Int? = null, fontScale: Float = 1f, light: Boolean = false) {
        val launched = ActivityScenario.launch(ComponentActivity::class.java)
        scenario = launched
        launched.onActivity { activity -> activity.setContent { Content(widthDp, heightDp, fontScale, light) } }
        compose.waitForIdle()
    }

    @Composable
    private fun Content(widthDp: Int?, heightDp: Int?, fontScale: Float, light: Boolean) {
        val base = LocalContext.current
        val configuration = LocalConfiguration.current
        val resources = remember(configuration) { german(configuration) }
        val localized = remember(base, resources) {
            object : ContextWrapper(base) {
                override fun getResources(): Resources = resources
            }
        }
        val metrics = context.resources.displayMetrics
        val density = if (widthDp != null && heightDp != null) {
            minOf(metrics.density, metrics.widthPixels / widthDp.toFloat(), metrics.heightPixels * FIT / heightDp)
        } else {
            metrics.density
        }
        CompositionLocalProvider(
            LocalDensity provides Density(density, fontScale),
            LocalContext provides localized,
            LocalConfiguration provides resources.configuration,
            LocalResources provides resources,
        ) {
            val size = if (widthDp != null && heightDp != null) Modifier.size(widthDp.dp, heightDp.dp) else Modifier.fillMaxSize()
            NapColors(dark = !light) {
                // The bars of the emulator are not those of a phone of this size, and at another
                // density they would take a share of the screen no phone has: the pages show without.
                Box(size.consumeWindowInsets(WindowInsets.safeDrawing).testTag(SCREEN_TAG)) {
                    SetupScreen(
                        step = host.step,
                        situation = host.situation,
                        camera = host.camera,
                        settings = AppSettings(),
                        monitoring = false,
                        deviceState = { host.device },
                        onTest = { ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER) },
                        onFixStartProblem = { },
                        onOpenCamera = { },
                        onNext = { FirstStart.next(host.step, host.situation)?.let { host.step = it } },
                        onBack = FirstStart.previous(host.step, host.situation)?.let { previous -> { host.step = previous } },
                        testAlarmSounding = host.sounding,
                        onTestAlarm = { host.sounding = true },
                        onAcknowledgeTestAlarm = { host.sounding = false },
                    )
                }
            }
        }
    }

    private fun german(base: Configuration): Resources {
        val config = Configuration(base).apply { setLocale(Locale.GERMAN) }
        return context.createConfigurationContext(config).resources
    }

    /** The page has come, alone, and what it reads twice a second is current. */
    private fun waitForPage() {
        compose.waitUntil(UI_WAIT_MS) { count("setup_page") == 1 }
        runCatching { compose.waitUntil(SETTLE_MS) { false } }
        compose.waitForIdle()
    }

    /**
     * Saves what the screen shows as a PNG where the test runner collects extra output; Gradle
     * copies it next to the results, and the pipeline keeps it with them. The owner sees the
     * pages there without a phone. Nothing fails if that is not possible. Then the page gets the
     * checks of every screen ([ScreenChecks], issue #264), in German at the size of the picture.
     */
    private fun save(name: String) {
        picture(name)
        findings += checks.check("$name (de)", rules())
    }

    /**
     * Issue #264: the safety note must be readable whole, statement by statement; while the test
     * alarm sounds on its page, "Acknowledge alarm" stands whole in view.
     */
    private fun rules(): ScreenRules {
        val musts = mutableListOf<Must>()
        if (host.step == SetupStep.SAFETY_NOTE) musts += Must.tag("the safety note", "safety_note", Room.REACHABLE, eachText = true)
        if (host.step == SetupStep.TEST_ALARM && host.sounding) musts += Must.tag("acknowledge test alarm", "setup_alarm_acknowledge", Room.WHOLE_AT_REST)
        return ScreenRules(frameTag = SCREEN_TAG, musts = musts)
    }

    private fun picture(name: String) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        runCatching {
            val image = compose.onNodeWithTag(SCREEN_TAG).captureToImage().asAndroidBitmap()
            val file = File(dir, "$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        }.onFailure { Log.w(LOG_TAG, "picture $name not saved: ${it.javaClass.simpleName}") }
    }

    private fun count(tag: String): Int =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun waitForTag(tag: String) {
        compose.waitUntil(UI_WAIT_MS) { count(tag) > 0 }
    }

    /** What the pages show; the test changes it. Android 17's step for the local network included. */
    private class Host {
        var step by mutableStateOf(SetupStep.SAFETY_NOTE)
        val situation = SetupSituation(localNetworkPermission = true)
        var camera by mutableStateOf<Camera?>(null)
        var device by mutableStateOf(NOTHING_YET)
        var sounding by mutableStateOf(false)
    }

    private companion object {
        const val SCREEN_TAG = "test_screen"
        const val LOG_TAG = "SetupPicturesTest"
        const val UI_WAIT_MS = 10_000L

        /** Twice the reading of the phone state by the pages. */
        const val SETTLE_MS = 1_000L
        const val SMALL_WIDTH_DP = 320
        const val SMALL_HEIGHT_DP = 640
        const val LANDSCAPE_WIDTH_DP = 760
        const val LANDSCAPE_HEIGHT_DP = 360
        const val LANDSCAPE_FONT2_WIDTH_DP = 720
        const val LOW_WIDTH_DP = 400
        const val LOW_HEIGHT_DP = 300

        /** A phone of 360 by 640 dp without its status bar and its navigation bar. */
        const val USUAL_WIDTH_DP = 360
        const val USUAL_HEIGHT_DP = 568

        /** The share of the emulator's height the screen may take: the window is a little smaller. */
        const val FIT = 0.85f
        const val PNG_QUALITY = 100

        /** A made-up camera at a documentation address. */
        val CAMERA = Camera("setup-pictures-test", CameraSettings(name = "Kinderzimmer", mainUrl = "rtsp://192.0.2.10:554/stream1"), Credentials())

        /** A new phone: nothing allowed yet, battery optimisation on. */
        val NOTHING_YET = DeviceState(
            mediaVolumePercent = 80,
            alarmVolumePercent = 70,
            bluetoothOutput = false,
            batteryOptimized = true,
            batteryPercent = 90,
            charging = true,
            localNetworkAllowed = false,
            notificationsAllowed = false,
        )
    }
}
