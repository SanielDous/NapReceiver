package io.github.sanieldous.napreceiver

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.audio.MonitorVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CallBehavior
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Section 8.1, "Medienkarte", F11 and F33: what the media card shows and offers while the
 * connection stands, against the test camera of `e2e/start-camera.sh`. The texts are compared
 * with the string resources, never with their wording.
 */
@RunWith(AndroidJUnit4::class)
class MediaCardTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        clearSettings()
        // O8: these tests begin on the home screen, past the guided first start.
        SetupMarker(context).finished = true
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
    }

    @After
    fun tearDown() {
        try {
            MonitorService.callForTests = null
            if (MonitorMode.state != WatchdogState.OFF) {
                context.startService(MonitorService.stopIntent(context))
                waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
            }
        } finally {
            scenario.close()
            clearSettings()
        }
    }

    /**
     * F11, F12: a question on the card shows its answers in words and as buttons, "confirm" never
     * where the first tap went. Nobody answers, and after five seconds the card is as before.
     */
    @Test
    fun aQuestionOnTheCardRunsOutAndItsButtonsComeBack() {
        start()
        MediaCard(instrumentation).use { card ->
            waitUntil("the card offers mute and stop", 10_000) { card.buttons == NORMAL }
            assertEquals(listOf(context.getString(R.string.action_mute), context.getString(R.string.action_stop)), card.buttonNames)

            val askedAt = SystemClock.elapsedRealtime()
            card.tap(MonitorService.ACTION_MUTE)
            val askMute = context.getString(R.string.card_confirm_mute)
            waitUntil("the card asks whether to mute", 5_000) { card.subtitle == askMute }
            assertEquals("confirm stands to the right of where mute was", listOf(CANCEL, CONFIRM), card.buttons)
            assertEquals(context.getString(R.string.watchdog_connected), card.title)

            waitUntil("the question runs out", MonitorService.CARD_QUESTION_MS + SLOW_MARGIN_MS) { card.buttons == NORMAL }
            assertTrue(
                "the question stood for its five seconds",
                SystemClock.elapsedRealtime() - askedAt >= MonitorService.CARD_QUESTION_MS - CLOCK_TOLERANCE_MS,
            )
            waitUntil("the card no longer asks", 5_000) { card.subtitle != askMute }
            assertEquals("nobody confirmed, the sound stays on", 1f, MonitorMode.volume)

            card.tap(MonitorService.ACTION_STOP)
            waitUntil("the card asks whether to stop", 5_000) { card.subtitle == context.getString(R.string.card_confirm_stop) }
            assertEquals("confirm stands where stop was not", listOf(CONFIRM, CANCEL), card.buttons)
            card.tap(MonitorService.ACTION_CANCEL)
            waitUntil("cancel brings the buttons back at once", 5_000) { card.buttons == NORMAL }
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

            // Muted, the same button unmutes and says so.
            card.tap(MonitorService.ACTION_MUTE)
            card.tap(MonitorService.ACTION_CONFIRM)
            waitUntil("the monitor is muted", 5_000) { MonitorMode.volume == 0f }
            waitUntil("the button says unmute", 5_000) {
                card.buttons == NORMAL && card.buttonNames.first() == context.getString(R.string.action_unmute)
            }
            assertTrue(card.subtitle, context.getString(R.string.notification_muted) in card.subtitle)
            assertFalse(MonitorMode.alarm)
        }
    }

    /**
     * F33, 14.3 "Verhalten bei Anrufen": turned down during a call, the monitor is quieter, not
     * silent, and the card says so below the unchanged title. After the call all is as before.
     */
    @Test
    fun aCallThatTurnsTheMonitorDownSaysSoOnTheCard() {
        SettingsStore(context).save(AppSettings(callBehavior = CallBehavior.DUCK))
        start()
        MediaCard(instrumentation).use { card ->
            val quieter = context.getString(R.string.notification_call_quieter)
            MonitorService.callForTests = true
            waitUntil("the monitor is turned down", 5_000) { MonitorMode.volume == MonitorVolume.DUCKED }
            waitUntil("the card says the call turns it down", 5_000) { quieter in card.subtitle }
            assertEquals(context.getString(R.string.watchdog_connected), card.title)
            assertTrue("the app says so as well", MonitorMode.callText.isNotEmpty())

            MonitorService.callForTests = false
            waitUntil("the sound is back", 5_000) { MonitorMode.volume == 1f }
            waitUntil("the card no longer speaks of the call", 5_000) { quieter !in card.subtitle }
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse(MonitorMode.alarm)
        }
    }

    /** 14.3, "Pegelanzeige in der Benachrichtigung": switched off, the card shows no level. */
    @Test
    fun withoutTheLevelSettingTheCardShowsNoLevel() {
        SettingsStore(context).save(AppSettings(levelInNotification = false))
        start()
        MediaCard(instrumentation).use { card ->
            val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
            meter.probeHz = TEST_TONE_HZ
            waitUntil("the test tone arrives", 10_000) { meter.probeDbfs > TONE_HEARD_DBFS }
            // The level is written at most every five seconds; with the setting on it stands by now.
            SystemClock.sleep(LEVEL_WINDOW_MS)
            val level = context.getString(R.string.notification_level, "")
            assertFalse("no level on the card: ${card.subtitle}", level in card.subtitle)
            assertEquals(context.getString(R.string.watchdog_connected), card.title)
        }
    }

    private fun start() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    private fun clearSettings() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. " +
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\"",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val TEST_TONE_HZ = 1000.0
        const val TONE_HEARD_DBFS = -30.0
        const val POLL_MS = 100L
        const val CLOCK_TOLERANCE_MS = 100L
        const val SLOW_MARGIN_MS = 10_000L

        /** Five seconds of level, and room for a slow runner. */
        const val LEVEL_WINDOW_MS = 8_000L
        val NORMAL = listOf(MonitorService.ACTION_MUTE, MonitorService.ACTION_STOP)
        const val CONFIRM = MonitorService.ACTION_CONFIRM
        const val CANCEL = MonitorService.ACTION_CANCEL
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
