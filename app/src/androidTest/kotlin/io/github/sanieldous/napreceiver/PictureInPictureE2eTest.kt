package io.github.sanieldous.napreceiver

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.view.LeaveHint
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F8a, issue #242, in the real small window of picture-in-picture, where the emulator has one.
 * In the window the session goes on as it was: the same connection, no new decoder, the picture
 * keeps coming, no change to the background stream, no hint. Leaving from the home screen while
 * monitoring runs opens the window by itself; switched off, on another screen or without
 * monitoring, leaving is leaving as before. Closing the window is leaving: the hint, and after the
 * delay the background stream with the sound. An alarm shows in the window, a change of language
 * keeps the activity and the window. Against the test camera of `e2e/start-camera.sh` behind a
 * [TcpRelay], which counts the connections.
 */
@RunWith(AndroidJUnit4::class)
class PictureInPictureE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val aacUrl: String = cameraUrl.substringBeforeLast('/') + "/aac"
    private val hints = CopyOnWriteArrayList<LeaveHint>()
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The test opens the activity itself, after it has prepared what the activity finds. */
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    fun setUp() {
        // The pipeline's emulator (API 36) has the window: there a missing one fails, so that the
        // class is never skipped unseen. Elsewhere the class is skipped without it.
        val offered = context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        if (Build.VERSION.SDK_INT == PIPELINE_API) {
            assertTrue("the emulator of the pipeline offers picture-in-picture", offered)
        } else {
            assumeTrue("the emulator offers picture-in-picture", offered)
        }
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        SettingsStore(context).save(SHORT)
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        MonitorService.backgroundDelayForTestsMs = BACKGROUND_DELAY_MS
        MonitorService.screenLockedForTests = false
        instrumentation.runOnMainSync {
            LeaveNotice.lastShownMs = null
            LeaveNotice.forTests = { hints.add(it) }
        }
        MonitorMode.notice = ""
        DiagnosticLog.clear()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        if (relay == null) return
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                runCatching { AppLanguage.reset() }
                scenario?.close()
                // An activity opened anew after the window was closed is not the scenario's.
                instrumentation.runOnMainSync {
                    val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                    Stage.values().flatMap { monitor.getActivitiesInStage(it) }.filterIsInstance<MainActivity>().forEach { it.finish() }
                }
                instrumentation.runOnMainSync {
                    LeaveNotice.forTests = null
                    LeaveNotice.lastShownMs = null
                }
                MonitorService.backgroundDelayForTestsMs = null
                MonitorService.screenLockedForTests = null
                Cleanup.clearStores(context)
                MonitorMode.notice = ""
                DiagnosticLog.verbose = false
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * Opened from the app itself: the same connection and decoder, the picture keeps coming past
     * the delay of the change to the background, no hint, nothing in the window to tap. A change
     * of language keeps the activity and the window. Brought back, nothing connects anew and the
     * tone goes on; opened again, an alarm shows its word in the window. Brought back, the home
     * screen is whole again. The test rule of Compose sees only a resumed activity,
     * so in the window the test reads what Android's accessibility reads of it; the layout inside
     * the window, the red border with it, is HomeLayoutUiTest's.
     */
    @Test
    fun theWindowKeepsTheSessionShowsAnAlarmAndComesBackWhole() {
        startAndShowThePicture()
        val connections = relay().openedConnections.get()
        val decoders = firstFrames()
        val frames = MonitorService.shownVideoFrames
        val before = activity()
        val sound = SoundWatch(checkNotNull(MonitorMode.levelMeter), relay())

        enterTheWindow(before)
        holdsFor("the app stays in front in the window", BACKGROUND_DELAY_MS + PAST_DELAY_MS) {
            sound.check("in the window")
            inWindow() && MonitorMode.foreground && MonitorMode.state == WatchdogState.CONNECTED
        }
        assertTrue("the picture goes on in the window", MonitorService.shownVideoFrames > frames + MIN_FRAMES)
        assertEquals("the same connection", connections, relay().openedConnections.get())
        assertEquals("no new decoder: ${DiagnosticLog.text()}", decoders, firstFrames())
        assertFalse("no change of stream", "mode change" in DiagnosticLog.text())
        assertEquals("no hint for the window", emptyList<LeaveHint>(), hints.toList())
        val shown = windowNodes()
        assertTrue("the window is among the windows Android names", shown != null)
        assertTrue("accessibility reads something in the window", shown.orEmpty().isNotEmpty())
        // No button: nothing with words can be tapped. Media3's PlayerView marks itself clickable
        // without a name; Android does not pass a tap in the window to the app (it opens its menu).
        assertEquals("no button in the window: $shown", emptyList<String>(), shown.orEmpty().filter { it.clickable && it.name.isNotEmpty() }.map { it.name })
        Log.i(LOG_TAG, "accessibility reads in the window: $shown")
        val stop = context.getString(R.string.action_stop)
        assertFalse("no button to stop in the window: $shown", shown.orEmpty().any { it.name == stop })

        // A change of language: the same activity, still in the window.
        val language = AppLanguage.others().first()
        AppLanguage.use(language)
        settle(SETTLE_MS)
        assertTrue("the same activity after the change of language", before === activity())
        assertTrue("still in the window after the change of language", inWindow())

        // Brought back: the same session, the tone without a gap, the output never dry.
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitUntil("the window is closed into the app", PIP_MS) { !inWindow() }
        holdsFor("the sound goes on back in the app", SETTLE_MS) {
            sound.check("back in the app")
            true
        }
        sound.assertNeverRanDry("into the window and back")
        assertEquals("the same connection back in the app", connections, relay().openedConnections.get())
        assertEquals("no new decoder back in the app: ${DiagnosticLog.text()}", decoders, firstFrames())
        assertFalse("no change of stream back in the app", "mode change" in DiagnosticLog.text())
        compose.waitUntil(UI_MS) { has("home_stop") && !has("home_pip") }

        // An alarm shows in the window: the red border and its word.
        enterTheWindow(before)
        relay().cut()
        waitUntil("the alarm", ALARM_MS) { MonitorMode.alarm }
        val alarmWord = AppLanguage.words(language).getString(R.string.home_icon_alarm)
        waitUntil("the window says $alarmWord", UI_MS) { windowNodes().orEmpty().any { it.name == alarmWord } }
        assertTrue("the alarm does not open the window by itself", inWindow())
        relay().pass()

        // Brought back by the app's own icon: the home screen is whole, the button to acknowledge with it.
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitUntil("the window is closed into the app", PIP_MS) { !inWindow() }
        assertTrue("the same activity back in the app", before === activity())
        compose.waitUntil(UI_MS) { has("home_settings") && !has("home_pip") }
        compose.waitUntil(UI_MS) { has("home_acknowledge") || !MonitorMode.alarm && has("home_stop") }
    }

    /**
     * Leaving from the home screen while monitoring runs opens the window by itself, without a
     * hint and without a change of stream. Closing it is leaving: the hint, and after the delay the
     * background stream with the sound, no alarm. On the way, what the menu of the window offers is
     * written to the log of the test (Android may take buttons from the media session there).
     */
    @Test
    fun leavingFromTheHomeScreenOpensTheWindowAndClosingItIsLeaving() {
        startAndShowThePicture()
        waitUntil("Android knows to open the window", UI_MS) { WISH_ON in DiagnosticLog.text() }
        val connections = relay().openedConnections.get()
        val decoders = firstFrames()

        pressHome()
        waitUntil("the window opens by itself", PIP_MS) { inWindow() }
        holdsFor("the app stays in front in the window", BACKGROUND_DELAY_MS + PAST_DELAY_MS) {
            inWindow() && MonitorMode.foreground && MonitorMode.state == WatchdogState.CONNECTED
        }
        assertEquals("the same connection", connections, relay().openedConnections.get())
        assertEquals("no new decoder: ${DiagnosticLog.text()}", decoders, firstFrames())
        assertEquals("no hint for the window", emptyList<LeaveHint>(), hints.toList())
        probeTheMenuOfTheWindow()

        // Closed with the menu's own button, which the probe left open.
        DiagnosticLog.clear()
        val closedAt = SystemClock.elapsedRealtime()
        closeThroughTheMenu()
        waitUntil("the hint", UI_MS) { hints.isNotEmpty() }
        assertEquals(listOf(LeaveHint.SOUND_PLAYS), hints.toList())
        while (SystemClock.elapsedRealtime() < closedAt + BACKGROUND_DELAY_MS - DELAY_SLACK_MS) {
            assertFalse("nothing changes within the delay: ${DiagnosticLog.text()}", "mode change" in DiagnosticLog.text())
            settle(POLL_MS)
        }
        waitUntil("the background stream", MODE_CHANGE_MS) {
            "mode change to the background stream: " in DiagnosticLog.text() && MonitorMode.state == WatchdogState.CONNECTED
        }
        val meter = checkNotNull(MonitorMode.levelMeter)
        meter.probeHz = TEST_TONE_HZ
        val buffers = meter.totalBuffers
        waitUntil("the sound in the background", UI_MS) { meter.totalBuffers > buffers + FRESH_BUFFERS && meter.probeDbfs in TONE_LEVEL_DBFS }
        assertFalse("no alarm: ${DiagnosticLog.text()}", MonitorMode.alarm || "-> ALARM" in DiagnosticLog.text())

        // Opened again from the app's icon: the home screen, not the layout of the window.
        comeBack()
        compose.waitUntil(UI_MS) { has("home_stop") && has("home_settings") && !has("home_pip") }
    }

    /**
     * Issue #267: on a fresh install, with nothing stored, the setting is on, and once monitoring
     * runs on the home screen Android knows to open the window; the home key opens it.
     */
    @Test
    fun aFreshInstallHasTheWindowOnAndArmedOnTheHomeScreen() {
        scenario?.close()
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        assertTrue("nothing stored: the setting is on", SettingsStore(context).load().pictureInPicture)
        DiagnosticLog.clear()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(UI_MS) { has("home_settings") }

        startAndShowThePicture()
        waitUntil("Android knows to open the window", UI_MS) { DiagnosticLog.text().endsWithWish(off = false) }
        pressHome()
        waitUntil("the window opens by itself", PIP_MS) { inWindow() }
        assertEquals("no hint for the window", emptyList<LeaveHint>(), hints.toList())
    }

    /**
     * F8a: the screen goes off with the window open. Android stops the activity as with an open
     * app: no hint (nobody would see it), the background stream after the usual delay, the sound
     * on without an outage and no alarm. Woken and unlocked, the app is in sight again and changes
     * back to the main stream. The real screen state counts here, not the one the tests set.
     */
    @Test
    fun theScreenGoingOffWithTheWindowOpenChangesToTheBackgroundStreamAndBack() {
        MonitorService.screenLockedForTests = null
        startAndShowThePicture()
        waitUntil("Android knows to open the window", UI_MS) { WISH_ON in DiagnosticLog.text() }
        pressHome()
        waitUntil("the window opens by itself", PIP_MS) { inWindow() }
        try {
            DiagnosticLog.clear()
            val offAt = SystemClock.elapsedRealtime()
            shell("input keyevent KEYCODE_SLEEP")
            waitUntil("the app is stopped with the screen off", PIP_MS) { !MonitorMode.foreground }
            waitUntil("the background stream", MODE_CHANGE_MS) {
                "mode change to the background stream: " in DiagnosticLog.text() && MonitorMode.state == WatchdogState.CONNECTED
            }
            assertTrue("not before the delay", SystemClock.elapsedRealtime() - offAt >= BACKGROUND_DELAY_MS - DELAY_SLACK_MS)
            val meter = checkNotNull(MonitorMode.levelMeter)
            meter.probeHz = TEST_TONE_HZ
            val buffers = meter.totalBuffers
            waitUntil("the sound with the screen off", UI_MS) { meter.totalBuffers > buffers + FRESH_BUFFERS && meter.probeDbfs in TONE_LEVEL_DBFS }
            assertEquals("no hint with the screen off", emptyList<LeaveHint>(), hints.toList())

            DiagnosticLog.clear()
            wakeAndUnlock()
            waitUntil("the app is in sight again", PIP_MS) { MonitorMode.foreground }
            waitUntil("the main stream again", MODE_CHANGE_MS) {
                "mode change to the foreground stream: " in DiagnosticLog.text() && MonitorMode.state == WatchdogState.CONNECTED
            }
            Log.i(LOG_TAG, "after unlocking, in the window: ${inWindow()}")
            val log = DiagnosticLog.text()
            assertFalse("no alarm: $log", "-> ALARM" in log || MonitorMode.alarm)
            assertEquals("no hint after unlocking", emptyList<LeaveHint>(), hints.toList())
        } finally {
            wakeAndUnlock()
        }
    }

    /**
     * F7, F8a (device test 7j of issue #183): in the app the picture keeps the screen on, in the
     * window it does not. Left alone with the window open, the screen goes off by itself after the
     * phone's own time, and it does so again after unlocking with the window still open. What
     * counts is what Android holds for the app's window, not only what the view asks for.
     */
    @Test
    fun leftAloneWithTheWindowOpenTheScreenGoesOffByItself() {
        MonitorService.screenLockedForTests = null
        val timeout = output("settings get system screen_off_timeout").trim()
        val stayOn = output("settings get global stay_on_while_plugged_in").trim()
        try {
            // The emulator is always plugged in.
            output("settings put global stay_on_while_plugged_in 0")
            startAndShowThePicture()
            waitUntil("Android knows to open the window", UI_MS) { WISH_ON in DiagnosticLog.text() }
            waitUntil("in the app the picture keeps the screen on", UI_MS) { screenHolders().isNotEmpty() }
            pressHome()
            waitUntil("the window opens by itself", PIP_MS) { inWindow() }
            output("settings put system screen_off_timeout $SCREEN_TIMEOUT_MS")
            theScreenGoesOffByItself("in the window")

            wakeAndUnlock()
            waitUntil("the app is in sight again", PIP_MS) { MonitorMode.foreground }
            assertTrue("the window is still open after unlocking", inWindow())
            theScreenGoesOffByItself("in the window after unlocking")
        } finally {
            output("settings put system screen_off_timeout ${timeout.toLongOrNull() ?: DEFAULT_SCREEN_TIMEOUT_MS}")
            output("settings put global stay_on_while_plugged_in ${stayOn.toIntOrNull() ?: 0}")
            wakeAndUnlock()
        }
    }

    private fun theScreenGoesOffByItself(case: String) {
        val power = checkNotNull(context.getSystemService(PowerManager::class.java))
        val deadline = SystemClock.elapsedRealtime() + SCREEN_OFF_MS
        while (power.isInteractive) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw AssertionError(
                    "$case: the screen is still on after $SCREEN_OFF_MS ms. In the window ${inWindow()}, held by ${screenHolders()}\n" +
                        output("dumpsys power").lines().filter { line -> POWER_LINES.any { it in line } }.joinToString("\n") + "\n" +
                        output("dumpsys window").lines().filter { "HoldScreen" in it || "KEEP_SCREEN_ON" in it }.joinToString("\n"),
                )
            }
            settle(POLL_MS)
        }
    }

    /** The locks Android's window manager holds to keep the screen on for a window that asks for it. */
    private fun screenHolders(): List<String> =
        output("dumpsys power").lines().filter { "SCREEN_BRIGHT_WAKE_LOCK" in it && "WindowManager" in it }.map { it.trim() }

    /**
     * Issue #267, the owner's decision: Back on the home screen closes the app, also with the
     * setting on. No window; the hint says the sound plays on, and after the delay the background
     * stream brings it.
     */
    @Test
    fun backOnTheHomeScreenOpensNoWindowAndTheSoundPlaysOn() {
        startAndShowThePicture()
        waitUntil("Android knows to open the window", UI_MS) { WISH_ON in DiagnosticLog.text() }
        DiagnosticLog.clear()
        val leftAt = SystemClock.elapsedRealtime()
        shell("input keyevent KEYCODE_BACK")
        waitUntil("the app is out of sight", PIP_MS) { !MonitorMode.foreground }
        settle(SETTLE_MS)
        assertFalse("no window after Back", inWindow())
        assertFalse("no window after Back: ${DiagnosticLog.text()}", "picture-in-picture on" in DiagnosticLog.text())
        waitUntil("the hint", UI_MS) { hints.isNotEmpty() }
        assertEquals(listOf(LeaveHint.SOUND_PLAYS), hints.toList())
        waitUntil("the background stream", MODE_CHANGE_MS) {
            "mode change to the background stream: " in DiagnosticLog.text() && MonitorMode.state == WatchdogState.CONNECTED
        }
        assertTrue("not before the delay", SystemClock.elapsedRealtime() - leftAt >= BACKGROUND_DELAY_MS - DELAY_SLACK_MS)
        val meter = checkNotNull(MonitorMode.levelMeter)
        meter.probeHz = TEST_TONE_HZ
        val buffers = meter.totalBuffers
        waitUntil("the sound in the background", UI_MS) { meter.totalBuffers > buffers + FRESH_BUFFERS && meter.probeDbfs in TONE_LEVEL_DBFS }
        assertFalse("no alarm: ${DiagnosticLog.text()}", MonitorMode.alarm || "-> ALARM" in DiagnosticLog.text())
    }

    /**
     * No window without monitoring, none from another screen than the home screen, none once the
     * setting is switched off: leaving is leaving as before, and with monitoring the background
     * stream follows after the delay.
     */
    @Test
    fun noWindowWithoutMonitoringFromAnotherScreenOrSwitchedOff() {
        // Without monitoring.
        compose.waitUntil(UI_MS) { compose.onAllNodesWithTag("home_settings").fetchSemanticsNodes().isNotEmpty() }
        leavesWithoutWindow("without monitoring")
        comeBack()

        // From the settings, while monitoring runs.
        startAndShowThePicture()
        waitUntil("Android knows to open the window", UI_MS) { WISH_ON in DiagnosticLog.text() }
        compose.onNodeWithTag("home_settings").performClick()
        waitUntil("Android knows not to open the window from the settings", UI_MS) { DiagnosticLog.text().endsWithWish(off = true) }
        leavesWithoutWindow("from the settings")
        comeBack()

        // Back on the home screen; the app opens a page of Android's settings itself: no window
        // for that, and on the home screen again Android knows to open it once more.
        compose.onNodeWithTag("settings_back").performClick()
        waitUntil("Android knows to open the window on the home screen", UI_MS) { DiagnosticLog.text().endsWithWish(off = false) }
        instrumentation.runOnMainSync {
            activity().startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        waitUntil("the app is out of sight behind Android's settings", PIP_MS) { !MonitorMode.foreground }
        settle(SETTLE_MS)
        assertFalse("no window when the app opened something itself", inWindow())
        assertTrue("Android was told not to open it: ${DiagnosticLog.text()}", DiagnosticLog.text().endsWithWish(off = true))
        comeBack()
        waitUntil("Android knows to open the window again", UI_MS) { DiagnosticLog.text().endsWithWish(off = false) }
        compose.onNodeWithTag("home_settings").performClick()
        compose.waitUntil(UI_MS) { has("settings_back") }

        // Switched off, back on the home screen.
        compose.openSetting("settings_picture_in_picture").performClick()
        repeat(2) {
            if (compose.onAllNodesWithTag("settings_page_back").fetchSemanticsNodes().isNotEmpty()) {
                compose.onNodeWithTag("settings_page_back").performClick()
            }
        }
        compose.onNodeWithTag("settings_back").performClick()
        compose.waitUntil(UI_MS) { compose.onAllNodesWithTag("home_stop").fetchSemanticsNodes().isNotEmpty() }
        settle(SETTLE_MS)
        assertTrue("the setting is off: ${DiagnosticLog.text()}", DiagnosticLog.text().endsWithWish(off = true))
        DiagnosticLog.clear()
        val leftAt = SystemClock.elapsedRealtime()
        leavesWithoutWindow("switched off")
        waitUntil("the background stream", MODE_CHANGE_MS) { "mode change to the background stream: " in DiagnosticLog.text() }
        assertTrue("not before the delay", SystemClock.elapsedRealtime() - leftAt >= BACKGROUND_DELAY_MS - DELAY_SLACK_MS)
    }

    private fun startAndShowThePicture() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), relay().route(aacUrl)))
        waitUntil("state is CONNECTED", CONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the picture is on the screen", UI_MS) { "first video frame on the screen" in DiagnosticLog.text() }
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        meter.probeHz = TEST_TONE_HZ
        waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs in TONE_LEVEL_DBFS }
    }

    private fun enterTheWindow(activity: MainActivity) {
        instrumentation.runOnMainSync {
            assertTrue(
                "Android takes the activity into the window",
                activity.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()),
            )
        }
        waitUntil("the window is open", PIP_MS) { inWindow() }
    }

    /**
     * Taps "Close" in the menu of the window, which [probeTheMenuOfTheWindow] opened. System UI
     * hides the menu again after a few seconds, so on a slow runner it may be gone by now: where no
     * button to close is read, a tap on the window opens the menu again, until the window is closed.
     */
    private fun closeThroughTheMenu() {
        val deadline = SystemClock.elapsedRealtime() + PIP_MS
        var tries = 0
        while (MonitorMode.foreground) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw AssertionError("the window is not closed through its menu after $tries taps on Close: ${menuButtons()}")
            }
            val close = systemUiNodes().firstOrNull { it.isClickable && it.isEnabled && it.name() == CLOSE }
            if (close == null) {
                if (!tapTheWindow()) {
                    settle(POLL_MS)
                    continue
                }
                waitUntil("the menu of the window is open again", PIP_MS) { CLOSE in menuButtons() || !MonitorMode.foreground }
                continue
            }
            val bounds = Rect().also { close.getBoundsInScreen(it) }
            instrumentation.uiAutomation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}").close()
            tries++
            val closing = SystemClock.elapsedRealtime() + CLOSE_MS
            while (MonitorMode.foreground && SystemClock.elapsedRealtime() < closing) settle(POLL_MS)
        }
    }

    /** The names of the buttons of System UI that can be used now, where the menu of the window lives. */
    private fun menuButtons(): List<String?> = systemUiNodes().filter { it.isClickable && it.isEnabled }.map { it.name() }

    private fun AccessibilityNodeInfo.name(): String? = (contentDescription ?: text)?.toString()

    /**
     * Taps the middle of the app's window of picture-in-picture, which opens or hides its menu;
     * false where Android names no such window.
     */
    private fun tapTheWindow(): Boolean {
        val automation = instrumentation.uiAutomation
        val window = automation.windows.firstOrNull { it.isInPictureInPictureMode } ?: return false
        val bounds = Rect().also { window.getBoundsInScreen(it) }
        automation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}").close()
        return true
    }

    /** Every node of the windows of System UI, where the menu of the window lives. */
    private fun systemUiNodes(): List<AccessibilityNodeInfo> {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        for (each in instrumentation.uiAutomation.windows) {
            val root = each.root ?: continue
            if (root.packageName?.toString() != SYSTEM_UI) continue
            visit(root) { nodes += it }
        }
        return nodes
    }

    /** Leaves with the home key and checks that the activity stops without a window. */
    private fun leavesWithoutWindow(case: String) {
        pressHome()
        waitUntil("$case: the app is out of sight", PIP_MS) { !MonitorMode.foreground }
        settle(SETTLE_MS)
        assertFalse("$case: no window", inWindow())
        assertFalse("$case: no window: ${DiagnosticLog.text()}", "picture-in-picture on" in DiagnosticLog.text())
    }

    private fun comeBack() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitUntil("the app is back in front", PIP_MS) { MonitorMode.foreground }
        compose.waitForIdle()
    }

    /**
     * Opens the menu of the window with a tap and writes what it offers to the log of the test.
     * Android takes play, pause and skip from the media session of the app when the app gives the
     * window no actions of its own (it gives none, by decision). The session allows neither pausing
     * nor skipping, so an enabled button to play or pause would be a fault; skip buttons Android may
     * show greyed. The test fails where it cannot read the window or the menu.
     */
    private fun probeTheMenuOfTheWindow() {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        assertTrue("the window is among the windows Android names", tapTheWindow())
        // One walk over every window, taken once the menu is read: what it offers then is what the
        // assertions below look at, even if System UI hides the menu again right after.
        val found = mutableListOf<String>()
        val media = mutableListOf<AccessibilityNodeInfo>()
        waitUntil("the menu of the window is open and read (Expand and Close)", PIP_MS) {
            found.clear()
            media.clear()
            val menu = mutableListOf<String>()
            for (each in automation.windows) {
                val root = each.root ?: continue
                val systemUi = root.packageName?.toString() == SYSTEM_UI
                visit(root) { node ->
                    val name = node.name() ?: return@visit
                    if (node.isClickable) found += "$name (enabled ${node.isEnabled})"
                    if (systemUi && node.isClickable && node.isEnabled) menu += name
                    if (MEDIA_NAMES.any { it.equals(name, ignoreCase = true) }) media += node
                }
            }
            EXPAND in menu && CLOSE in menu
        }
        Log.i(LOG_TAG, "menu of the window offers: $found")
        Log.i(
            LOG_TAG,
            "media buttons in the menu of the window: " +
                media.map { "${it.contentDescription ?: it.text} (enabled ${it.isEnabled}, clickable ${it.isClickable})" },
        )
        // Seen on API 36: "Skip to previous" and "Skip to next", greyed (the session allows no
        // skipping); no button to play or pause. Taking them away would need actions of the app.
        assertEquals("no media button in the menu can be used: $found", emptyList<AccessibilityNodeInfo>(), media.filter { it.isEnabled || it.isClickable })
        val playing = media.filter { PLAY_PAUSE.any { name -> name.equals((it.contentDescription ?: it.text)?.toString(), ignoreCase = true) } }
        assertEquals("no button to play or pause in the window: $found", emptyList<AccessibilityNodeInfo>(), playing)
    }

    /** A node Android's accessibility reads in a window: its words, and whether it can be tapped. */
    private data class Shown(val name: String, val clickable: Boolean)

    /** What accessibility reads in the app's window of picture-in-picture; null without one. */
    private fun windowNodes(): List<Shown>? {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val window = automation.windows.firstOrNull { it.isInPictureInPictureMode } ?: return null
        val root = window.root ?: return null
        val nodes = mutableListOf<Shown>()
        visit(root) { node ->
            val name = (node.contentDescription ?: node.text)?.toString().orEmpty()
            if (name.isNotEmpty() || node.isClickable) nodes += Shown(name, node.isClickable)
        }
        return nodes
    }

    /** Whether the screen of Compose shows [tag]; false while the rule cannot see it. */
    private fun has(tag: String): Boolean =
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun visit(node: AccessibilityNodeInfo, action: (AccessibilityNodeInfo) -> Unit) {
        action(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, action) }
    }

    /**
     * Lets time pass while the screens keep working: the test clock of Compose moves only while
     * the rule waits, so a plain sleep would hold every recomposition (as FullScreenE2eTest does).
     * Without a screen of Compose (the activity ended), it sleeps.
     */
    private fun settle(ms: Long) {
        val end = SystemClock.elapsedRealtime() + ms
        runCatching { compose.waitUntil(ms) { false } }
        val left = end - SystemClock.elapsedRealtime()
        if (left > 0) SystemClock.sleep(left)
    }

    private fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).close()
    }

    /** Runs [command] to its end and returns what it writes. */
    private fun output(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes().decodeToString() }

    /** Turns the screen on and takes the lock screen away (the emulator has no secure lock). */
    private fun wakeAndUnlock() {
        shell("input keyevent KEYCODE_WAKEUP")
        settle(POLL_MS * 5)
        shell("wm dismiss-keyguard")
        settle(POLL_MS * 5)
    }

    private fun pressHome() {
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun activity(): MainActivity {
        var found: MainActivity? = null
        checkNotNull(scenario).onActivity { found = it }
        return checkNotNull(found)
    }

    private fun inWindow(): Boolean = runCatching { activity().isInPictureInPictureMode }.getOrDefault(false)

    private fun firstFrames(): Int = DiagnosticLog.text().lines().count { "first video frame on" in it }

    /** Whether the last word of the activity about the window when leaving was "off" ([off]) or "on". */
    private fun String.endsWithWish(off: Boolean): Boolean {
        val last = lines().lastOrNull { WISH in it } ?: return false
        return last.endsWith(if (off) "off" else "on")
    }

    private fun holdsFor(what: String, durationMs: Long, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + durationMs
        while (SystemClock.elapsedRealtime() < end) {
            if (!condition()) {
                throw AssertionError(
                    "$what did not hold: in the window ${inWindow()}, state ${MonitorMode.state}, " +
                        "foreground ${MonitorMode.foreground}\n${DiagnosticLog.text()}",
                )
            }
            settle(POLL_MS)
        }
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            settle(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. In the window ${inWindow()}, state ${MonitorMode.state}, " +
                "hints $hints\n" + DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554
        const val LOG_TAG = "PictureInPictureE2e"
        const val PIPELINE_API = 36
        const val SYSTEM_UI = "com.android.systemui"

        /** The words of the menu's own buttons, as System UI of the English emulator has them. */
        const val EXPAND = "Expand"
        const val CLOSE = "Close"

        /** The window on, an alarm soon after the camera is cut. */
        val SHORT = AppSettings(
            detectionTimeSeconds = 3,
            gracePeriodSeconds = 10,
            maxReconnectDelaySeconds = 5,
            pictureInPicture = true,
            // The detailed log says when the sound output runs dry.
            diagnosticLog = true,
        )
        const val WISH = "picture-in-picture when leaving the app: "
        const val WISH_ON = WISH + "on"
        const val BACKGROUND_DELAY_MS = 4_000L
        const val DELAY_SLACK_MS = 1_000L
        const val PAST_DELAY_MS = 3_000L
        const val MIN_FRAMES = 10L
        const val FRESH_BUFFERS = 20
        const val TEST_TONE_HZ = 1000.0
        val TONE_LEVEL_DBFS = -24.0..-12.0
        const val CONNECT_MS = 30_000L
        const val MODE_CHANGE_MS = 30_000L
        const val ALARM_MS = 45_000L
        const val PIP_MS = 10_000L
        const val UI_MS = 15_000L
        const val SETTLE_MS = 1_500L

        /** Android's least time until the screen goes off, and how long the test gives it. */
        const val SCREEN_TIMEOUT_MS = 10_000L
        const val SCREEN_OFF_MS = 45_000L
        const val DEFAULT_SCREEN_TIMEOUT_MS = 60_000L
        val POWER_LINES = listOf("WAKE_LOCK", "mWakefulness", "ScreenOffTimeout", "StayOn", "serActivity")

        /** How long a tap on Close may take to close the window before the menu is looked at again. */
        const val CLOSE_MS = 2_000L
        const val POLL_MS = 100L
        const val LOG_LINES = 40
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** The words of SystemUI for the media buttons of the window, as the English emulator has them. */
        val PLAY_PAUSE = listOf("Play", "Pause")
        val MEDIA_NAMES = PLAY_PAUSE + listOf("Previous", "Next", "Skip to previous", "Skip to next")
    }
}
