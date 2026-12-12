package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.session.CommandButton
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
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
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
            Cleanup.stopMonitoring(context)
        } finally {
            scenario?.close()
            Cleanup.clearStores(context)
            MonitorMode.notice = ""
        }
        Cleanup.waitUntilServiceIsGone(context)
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
            // Issue #93: the sound button shows the state, waves while the sound plays; its name
            // says the state and what a tap does. "Stop" stays an action.
            assertEquals(listOf(context.getString(R.string.card_sound_on), context.getString(R.string.action_stop)), card.buttonNames)
            assertEquals(listOf(CommandButton.ICON_VOLUME_UP, CommandButton.ICON_STOP), card.buttonIcons)

            val askedAt = SystemClock.elapsedRealtime()
            card.tap(MonitorService.ACTION_MUTE)
            val askMute = context.getString(R.string.card_confirm_mute)
            waitUntil("the card asks whether to mute", UI_MS) { card.subtitle == askMute }
            assertEquals("confirm stands to the right of where mute was", listOf(CANCEL, CONFIRM), card.buttons)
            assertEquals(context.getString(R.string.watchdog_connected), card.title)

            waitUntil("the question runs out", MonitorService.CARD_QUESTION_MS + SLOW_MARGIN_MS) { card.buttons == NORMAL }
            assertTrue(
                "the question stood for its five seconds",
                SystemClock.elapsedRealtime() - askedAt >= MonitorService.CARD_QUESTION_MS - CLOCK_TOLERANCE_MS,
            )
            waitUntil("the card no longer asks", UI_MS) { card.subtitle != askMute }
            assertEquals("nobody confirmed, the sound stays on", 1f, MonitorMode.volume)

            card.tap(MonitorService.ACTION_STOP)
            waitUntil("the card asks whether to stop", UI_MS) { card.subtitle == context.getString(R.string.card_confirm_stop) }
            assertEquals("confirm stands where stop was not", listOf(CONFIRM, CANCEL), card.buttons)
            card.tap(MonitorService.ACTION_CANCEL)
            waitUntil("cancel brings the buttons back at once", UI_MS) { card.buttons == NORMAL }
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

            // Muted, the same button shows the crossed-out speaker and unmutes; the state says so.
            card.tap(MonitorService.ACTION_MUTE)
            card.tap(MonitorService.ACTION_CONFIRM)
            waitUntil("the monitor is muted", UI_MS) { MonitorMode.volume == 0f }
            waitUntil("the button says the sound is off", UI_MS) {
                card.buttons == NORMAL && card.buttonNames.first() == context.getString(R.string.card_sound_off)
            }
            assertEquals(listOf(CommandButton.ICON_VOLUME_OFF, CommandButton.ICON_STOP), card.buttonIcons)
            waitUntil("the card says muted", UI_MS) { card.title == context.getString(R.string.watchdog_connected_muted) }
            assertFalse(MonitorMode.alarm)
        }
    }

    /**
     * F33, 14.3 "Verhalten bei Anrufen": turned down during a call, the monitor is quieter, not
     * silent. Android may still silence it during a phone call, so the state no longer says that
     * sound arrives, but names the call (issue #93). After the call all is as before.
     */
    @Test
    fun aCallThatTurnsTheMonitorDownSaysSoOnTheCard() {
        SettingsStore(context).save(AppSettings(callBehavior = CallBehavior.DUCK))
        start()
        MediaCard(instrumentation).use { card ->
            MonitorService.callForTests = true
            waitUntil("the monitor is turned down", UI_MS) { MonitorMode.volume == MonitorVolume.DUCKED }
            assertNotHeard(card, R.string.watchdog_connected_call_quieter, R.string.notification_call_quieter)
            assertTrue("the app says so as well", MonitorMode.callText.isNotEmpty())
            // The sound plays, quieter: the button shows that it is not muted.
            assertEquals(context.getString(R.string.card_sound_on), card.buttonNames.first())

            MonitorService.callForTests = false
            waitUntil("the sound is back", UI_MS) { MonitorMode.volume == 1f }
            assertHeard(card)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse(MonitorMode.alarm)
        }
    }

    /**
     * Issue #93, decision of 12.12.: while the connection stands, card, notification and home
     * screen say "receiving sound" only while the user hears it. Muted, paused for a call, or
     * switched on during a call (which Android may keep silent), the state names it in the same
     * words everywhere, and the line below does not say it again.
     */
    @Test
    fun theStateNamesWhyTheMonitorIsNotHeard() {
        start()
        MediaCard(instrumentation).use { card ->
            assertHeard(card)

            card.tap(MonitorService.ACTION_MUTE)
            card.tap(MonitorService.ACTION_CONFIRM)
            waitUntil("the monitor is muted", UI_MS) { MonitorMode.volume == 0f }
            assertNotHeard(card, R.string.watchdog_connected_muted, R.string.notification_muted)
            card.tap(MonitorService.ACTION_MUTE)
            waitUntil("the sound is back", UI_MS) { MonitorMode.volume == 1f }
            assertHeard(card)

            try {
                MonitorService.callForTests = true
                waitUntil("the call pauses the sound", UI_MS) { MonitorMode.volume == 0f }
                assertNotHeard(card, R.string.watchdog_connected_call_paused, R.string.notification_call_paused)

                // The user asks for the sound during the call: it plays, but Android may keep it
                // silent, so the state does not promise it.
                card.tap(MonitorService.ACTION_MUTE)
                waitUntil("the sound plays during the call", UI_MS) { MonitorMode.volume == 1f }
                assertNotHeard(card, R.string.watchdog_connected_call_sound_on, R.string.notification_call_sound_on)
                assertEquals(context.getString(R.string.card_sound_on), card.buttonNames.first())
            } finally {
                MonitorService.callForTests = false
            }
            waitUntil("the call is over", UI_MS) { MonitorMode.callText.isEmpty() }
            assertHeard(card)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse(MonitorMode.alarm)
        }
    }

    /** The calm state on the card, in the notification and on the home screen. */
    private fun assertHeard(card: MediaCard) {
        val receiving = context.getString(R.string.watchdog_connected)
        waitUntil("card and notification say that sound arrives", UI_MS) {
            card.title == receiving && ongoingTitle() == receiving
        }
        assertEquals(receiving, MonitorMode.watchdogText)
        assertFalse("the home screen shows the calm state", MonitorMode.hearingInState)
    }

    /**
     * [state] stands on the card, in the notification and on the home screen, in the warning
     * colour there; [hearing], the short form of the line below, is not said again. A noise
     * vibrates in all these states with the default settings, and the line says so first.
     */
    private fun assertNotHeard(card: MediaCard, state: Int, hearing: Int) {
        val title = context.getString(state)
        val vibrates = context.getString(R.string.notification_noise_vibrates)
        waitUntil("card and notification say \"$title\"", UI_MS) {
            card.title == title && ongoingTitle() == title && card.subtitle.startsWith(vibrates)
        }
        val short = context.getString(hearing)
        assertFalse("the card does not say it twice: ${card.subtitle}", short in card.subtitle)
        waitUntil("the notification says the same below its title", UI_MS) { ongoingText().startsWith(vibrates) }
        assertFalse("the notification does not say it twice: ${ongoingText()}", short in ongoingText())
        assertEquals(title, MonitorMode.watchdogText)
        assertTrue("the home screen warns", MonitorMode.hearingInState)
    }

    private fun ongoing(): Notification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.id == NOTIFICATION_ONGOING }?.notification

    private fun ongoingTitle(): String = ongoing()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

    private fun ongoingText(): String = ongoing()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    /**
     * 14.3, "Pegelanzeige in der Benachrichtigung": switched off, the card shows no level. That
     * nothing shows is only worth something against the time the level takes with the setting on,
     * so that time is measured first, on the same camera, and the card is then watched for twice
     * as long.
     */
    @Test
    fun withoutTheLevelSettingTheCardShowsNoLevel() {
        val level = context.getString(R.string.notification_level, "")
        start()
        val connectedAt = SystemClock.elapsedRealtime()
        val levelTookMs = MediaCard(instrumentation).use { card ->
            waitUntil("with the setting on, the card shows the level", LEVEL_SHOWN_MS) { level in card.subtitle }
            SystemClock.elapsedRealtime() - connectedAt
        }
        // The service itself stays: the open app holds a controller of its own.
        Cleanup.stopMonitoring(context)

        SettingsStore(context).save(AppSettings(levelInNotification = false))
        start()
        val connectedAgainAt = SystemClock.elapsedRealtime()
        MediaCard(instrumentation).use { card ->
            val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
            meter.probeHz = TEST_TONE_HZ
            waitUntil("the test tone arrives", UI_MS) { meter.probeDbfs > TONE_HEARD_DBFS }
            val watchMs = 2 * maxOf(levelTookMs, MIN_LEVEL_MS)
            // Watched, not slept: a level that shows up fails the test at once.
            while (SystemClock.elapsedRealtime() - connectedAgainAt < watchMs) {
                assertFalse("no level on the card: ${card.subtitle}", level in card.subtitle)
                assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
                SystemClock.sleep(POLL_MS)
            }
            assertEquals(context.getString(R.string.watchdog_connected), card.title)
        }
    }

    private fun start() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, cameraUrl, ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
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

        /** The id the service posts its ongoing notification with. */
        const val NOTIFICATION_ONGOING = 1
        const val TEST_TONE_HZ = 1000.0
        const val TONE_HEARD_DBFS = -30.0
        const val POLL_MS = 100L
        const val CLOCK_TOLERANCE_MS = 100L
        const val SLOW_MARGIN_MS = 10_000L

        /** The level is written every five seconds (F30); this waits for it with room to spare. */
        const val LEVEL_SHOWN_MS = 30_000L
        const val MIN_LEVEL_MS = 5_000L

        /** What the service and the card need to follow a change; generous for slow runners. */
        const val UI_MS = 15_000L
        val NORMAL = listOf(MonitorService.ACTION_MUTE, MonitorService.ACTION_STOP)
        const val CONFIRM = MonitorService.ACTION_CONFIRM
        const val CANCEL = MonitorService.ACTION_CANCEL
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
