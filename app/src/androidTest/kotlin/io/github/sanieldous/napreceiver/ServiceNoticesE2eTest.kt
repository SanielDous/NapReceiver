package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.audio.MonitorVolume
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.CallBehavior
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the service tells outside the app, against the test camera of `e2e/start-camera.sh`: the
 * media volume at zero while monitoring runs (F27, F33), the failed start (F22a), and the ongoing
 * notification with its title and its "stop" that asks first (F11).
 */
@RunWith(AndroidJUnit4::class)
class ServiceNoticesE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var mediaVolumeBefore = 0
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        mediaVolumeBefore = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        // The tests count on the default settings, whatever another test left behind.
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        // O8: these tests begin on the home screen, past the guided first start.
        SetupMarker(context).finished = true
        notifications.cancelAll()
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, mediaVolumeBefore, 0)
            if (MonitorMode.state != WatchdogState.OFF) {
                context.startService(MonitorService.stopIntent(context))
                waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
            }
        } finally {
            scenario.close()
            notifications.cancelAll()
            MonitorMode.notice = ""
        }
        // Issue #183: the next class may start the service in its first second; it must not reach
        // the instance that is still being destroyed.
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * F27, F33, F33a: the media volume goes to zero while monitoring runs. The app, the card and
     * the notification say so in the state (issue #93), and a noise vibrates. Turned up, all is as
     * before.
     */
    @Test
    fun aMediaVolumeOfZeroDuringMonitoringIsSaidEverywhere() {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        assertTrue("the media volume can be set", max > 0)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2 + 1, 0)
        start(cameraUrl)
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        val card = connectLikeTheCard()
        try {
            val receiving = context.getString(R.string.watchdog_connected)
            val zero = context.getString(R.string.notification_volume_zero)
            waitUntil("the card says that sound arrives", UI_MS) { titleOf(card) == receiving }
            assertFalse(subtitleOf(card), zero in subtitleOf(card))
            assertFalse(MonitorMode.mediaVolumeZero)

            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            assertEquals("the test may set the media volume to zero", 0, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
            // Issue #93: the state says it; below it what still tells of a noise, and not the
            // volume once more.
            val state = context.getString(R.string.watchdog_connected_volume_zero)
            val vibrates = context.getString(R.string.notification_noise_vibrates)
            waitUntil("the card says the volume is at zero", UI_MS) {
                titleOf(card) == state && subtitleOf(card).startsWith(vibrates)
            }
            assertFalse(subtitleOf(card), zero in subtitleOf(card))
            assertTrue("the home screen says so", MonitorMode.mediaVolumeZero)
            assertEquals("the home screen names it in the state", state, MonitorMode.watchdogText)
            assertTrue("in the warning colour", MonitorMode.hearingInState)
            assertEquals("the hint names the vibration", context.getString(R.string.home_call_noise_on), MonitorMode.noiseText)
            // The plain notification says the same as the card.
            waitUntil("the notification says so", UI_MS) { ongoingTitle() == state && ongoingText().startsWith(vibrates) }
            assertFalse(ongoingText(), zero in ongoingText())
            // The sound arrives, and nothing is muted by the app: only the phone is silent.
            assertEquals(1f, MonitorMode.volume)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            // F33a: the test tone is a noise as loud as a crying child.
            waitUntil("the noise is reported by a vibration", UI_MS) { "volume zero=true)" in DiagnosticLog.text() }

            audio.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2 + 1, 0)
            waitUntil("the card no longer says so", UI_MS) { titleOf(card) == receiving }
            waitUntil("the home screen no longer says so", UI_MS) { !MonitorMode.mediaVolumeZero && !MonitorMode.hearingInState }
            assertEquals(receiving, MonitorMode.watchdogText)
            waitUntil("the notification no longer says so", UI_MS) { ongoingTitle() == receiving }
            assertFalse(MonitorMode.alarm)
        } finally {
            instrumentation.runOnMainSync { card.release() }
        }
    }

    /**
     * F27, F33, issue #93: a call that only turns the monitor down, while the media volume of the
     * phone is at zero. Turned down from nothing is nothing: the state names the volume, not the
     * call, and the home screen offers to raise it. Once the volume is up, the call is said again.
     */
    @Test
    fun aMediaVolumeOfZeroComesBeforeACallThatTurnsTheMonitorDown() {
        SettingsStore(context).save(AppSettings(callBehavior = CallBehavior.DUCK))
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2 + 1, 0)
        start(cameraUrl)
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        val card = connectLikeTheCard()
        try {
            MonitorService.callForTests = true
            waitUntil("the monitor is turned down", UI_MS) { MonitorMode.volume == MonitorVolume.DUCKED }
            val quieter = context.getString(R.string.watchdog_connected_call_quieter)
            waitUntil("the card says the call turns it down", UI_MS) { titleOf(card) == quieter }

            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            val state = context.getString(R.string.watchdog_connected_volume_zero)
            waitUntil("the card names the volume", UI_MS) { titleOf(card) == state }
            waitUntil("the notification names the volume", UI_MS) { ongoingTitle() == state }
            assertEquals("the home screen names it in the state", state, MonitorMode.watchdogText)
            assertTrue("in the warning colour", MonitorMode.hearingInState)
            assertTrue("the home screen offers to raise the volume", MonitorMode.mediaVolumeZero)

            audio.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2 + 1, 0)
            waitUntil("the card says the call again", UI_MS) { titleOf(card) == quieter }
            waitUntil("the home screen no longer offers to raise it", UI_MS) { !MonitorMode.mediaVolumeZero }
            assertEquals(quieter, MonitorMode.watchdogText)
        } finally {
            MonitorService.callForTests = null
            instrumentation.runOnMainSync { card.release() }
        }
    }

    /**
     * F22a: a start that fails is said clearly, but quietly: whoever tapped start may still stand
     * in the child's room. A notification at the top of the screen that says what to do and opens
     * the app, and the notice in the app; no tone and no vibration.
     */
    @Test
    fun aFailedStartIsSaidQuietlyAndTheNotificationOpensTheApp() {
        start(cameraUrl.replace(":secret@", ":wrong@"))

        waitUntil("the app reports the failed start", 20_000) { MonitorMode.notice.isNotEmpty() }
        val cause = context.getString(R.string.cause_authentication_failed)
        assertEquals(context.getString(R.string.notice_start_failed_title) + ": " + cause, MonitorMode.notice)
        // The home screen shows "off" as a warning for this notice only.
        assertTrue("the notice says the start failed", MonitorMode.noticeStartFailed)
        assertEquals(WatchdogState.OFF, MonitorMode.state)
        assertFalse(MonitorMode.alarm)
        assertFalse(MonitorMode.alarmSounding)

        waitUntil("the notification is posted", UI_MS) { startFailure() != null }
        val notice = checkNotNull(startFailure())
        assertEquals(context.getString(R.string.notice_start_failed_title), notice.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(
            context.getString(R.string.notice_start_failed_text, cause),
            notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        val tap = notice.contentIntent
        assertNotNull("a tap does something", tap)
        assertTrue("a tap opens a screen of the app", tap.isActivity)
        assertEquals(context.packageName, tap.creatorPackage)
        // It stays until tapped or swiped away.
        assertEquals("not ongoing", 0, notice.flags and Notification.FLAG_ONGOING_EVENT)
        assertTrue("goes when tapped", (notice.flags and Notification.FLAG_AUTO_CANCEL) != 0)
        // Issue #93: on the channel of the notices, not on that of the alarm.
        assertEquals(NotificationChannels.NOTICES, notice.channelId)
        // At the top of the screen, without a sound and without a vibration of its own.
        val channel = checkNotNull(notifications.getNotificationChannel(notice.channelId))
        assertTrue("shown at the top of the screen", channel.importance >= NotificationManager.IMPORTANCE_HIGH)
        assertNull("the channel makes no sound", channel.sound)
        assertFalse("the channel does not vibrate", channel.shouldVibrate())

        // Nothing sounds on the alarm stream and nothing is said to vibrate, also a moment later.
        val deadline = SystemClock.elapsedRealtime() + QUIET_CHECK_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            assertFalse(
                "no tone on the alarm stream",
                audio.activePlaybackConfigurations.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM },
            )
            SystemClock.sleep(POLL_MS)
        }
        val log = DiagnosticLog.text()
        // The log holds the failed start, so that no vibration in it means none was asked for.
        assertTrue(log, "monitoring did not start, cause AUTHENTICATION_FAILED" in log)
        assertFalse(log, "vibrating" in log)
        // Still there for whoever opens the app later.
        assertEquals(context.getString(R.string.notice_start_failed_title) + ": " + cause, MonitorMode.notice)

        // A new start takes it away.
        start(cameraUrl)
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue("the notice of the failed start is gone", startFailure() == null)
        assertFalse(MonitorMode.noticeStartFailed)
    }

    /**
     * F11: the plain notification has the title of the card in every state, and its "stop" asks
     * first like the card: "cancel" where "stop" was, "confirm" beside it, and a question that
     * runs out leaves monitoring as it was.
     */
    @Test
    fun theNotificationHasTheTitleOfTheCardAndItsStopAsksFirst() {
        // A relay that takes the connection and passes nothing on: the start stays connecting
        // until the watchdog gives up waiting and sees an outage.
        val camera = Uri.parse(cameraUrl)
        val relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        relay.hang()
        start(relay.route(cameraUrl))
        val card = connectLikeTheCard()
        try {
            // The start reaches the service in its own time: Android may hand over the card's
            // connection before it (run 51212975189), and the loop below would take "off" for the end.
            waitUntil("the service took the start", UI_MS) { MonitorMode.state != WatchdogState.OFF }
            val seen = mutableSetOf<WatchdogState>()
            var interruptedText = ""
            var interruptedCause = ""
            var interruptedHome = ""
            var interruptedStarting = false
            val deadline = SystemClock.elapsedRealtime() + OUTAGE_SEEN_MS
            while (SystemClock.elapsedRealtime() < deadline && WatchdogState.INTERRUPTED !in seen) {
                if (MonitorMode.state == WatchdogState.OFF) break
                // Card and notification are written together; Android needs a moment to pass the
                // notification on. Longer than that they must not differ.
                val since = SystemClock.elapsedRealtime()
                var agreed = false
                while (!agreed && SystemClock.elapsedRealtime() - since < PROPAGATION_MS) {
                    val state = MonitorMode.state
                    val title = ongoingTitle()
                    agreed = state != WatchdogState.OFF && title == titleOf(card) && title == expectedTitle(state)
                    if (agreed) {
                        seen += state
                        if (state == WatchdogState.INTERRUPTED) {
                            interruptedText = ongoingText()
                            interruptedCause = MonitorMode.causeText
                            interruptedHome = MonitorMode.watchdogText
                            interruptedStarting = MonitorMode.starting
                        }
                    } else {
                        SystemClock.sleep(POLL_MS / 2)
                    }
                }
                if (!agreed && MonitorMode.state != WatchdogState.OFF) {
                    throw AssertionError(
                        "the notification \"${ongoingTitle()}\" and the card \"${titleOf(card)}\" " +
                            "do not show the state ${MonitorMode.state} after $PROPAGATION_MS ms",
                    )
                }
                SystemClock.sleep(POLL_MS)
            }
            assertTrue("connecting was shown: $seen", WatchdogState.CONNECTING in seen)
            assertTrue("the grace period of the start was shown: $seen", WatchdogState.INTERRUPTED in seen)
            // Never "interrupted" before the first connection; the cause stands first, as on the card.
            assertTrue("still starting", interruptedStarting)
            assertTrue(interruptedText, interruptedCause.isNotEmpty() && interruptedText.startsWith(interruptedCause))
            assertEquals(
                "the home screen says connecting, with the cause below",
                context.getString(R.string.watchdog_connecting_cause, interruptedCause),
                interruptedHome,
            )
        } finally {
            instrumentation.runOnMainSync { card.release() }
            if (MonitorMode.state != WatchdogState.OFF) context.startService(MonitorService.stopIntent(context))
            waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
            // Every socket of the relay closes: nothing of the hang lives on into the next start.
            relay.close()
        }

        start(cameraUrl)
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        waitUntil("the notification says that sound arrives", UI_MS) {
            ongoingTitle() == context.getString(R.string.watchdog_connected)
        }
        val stop = context.getString(R.string.action_stop)
        val cancel = context.getString(R.string.action_cancel)
        val confirm = context.getString(R.string.action_confirm)
        waitUntil("the notification offers stop", UI_MS) { actionNames() == listOf(stop) }

        // One tap only asks.
        tapAction(stop)
        waitUntil("the notification asks", UI_MS) { actionNames() == listOf(cancel, confirm) }
        assertEquals(context.getString(R.string.notification_confirm_stop), ongoingText())
        assertEquals(context.getString(R.string.watchdog_connected), ongoingTitle())
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        // "Cancel" stands where "stop" was, so a double tap cancels.
        tapAction(cancel)
        waitUntil("the question is gone", UI_MS) { actionNames() == listOf(stop) }
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        // Nobody answers: after five seconds all is as before.
        val askedAt = SystemClock.elapsedRealtime()
        tapAction(stop)
        waitUntil("the notification asks", UI_MS) { actionNames() == listOf(cancel, confirm) }
        waitUntil("the question runs out", MonitorService.CARD_QUESTION_MS + SLOW_MARGIN_MS) { actionNames() == listOf(stop) }
        assertTrue(SystemClock.elapsedRealtime() - askedAt >= MonitorService.CARD_QUESTION_MS - CLOCK_TOLERANCE_MS)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        // Asked and confirmed, monitoring ends.
        tapAction(stop)
        waitUntil("the notification asks", UI_MS) { actionNames() == listOf(cancel, confirm) }
        tapAction(confirm)
        waitUntil("monitoring is off", 10_000) { MonitorMode.state == WatchdogState.OFF }
        assertFalse(MonitorMode.alarm)
    }

    /**
     * F11: the short state the card and the notification both show. F22a, review item 4: a start
     * that has not connected yet still says "connecting" once the watchdog counts its grace period.
     */
    private fun expectedTitle(state: WatchdogState): String = context.getString(
        when (state) {
            WatchdogState.OFF -> R.string.app_name
            WatchdogState.CONNECTING -> R.string.watchdog_connecting
            WatchdogState.CONNECTED -> R.string.watchdog_connected
            WatchdogState.INTERRUPTED -> if (MonitorMode.starting) R.string.watchdog_connecting else R.string.card_interrupted
            WatchdogState.ALARM -> R.string.card_alarm
        },
    )

    private fun ongoing(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ONGOING }?.notification

    private fun ongoingTitle(): String = ongoing()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

    private fun ongoingText(): String = ongoing()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    private fun actionNames(): List<String> = ongoing()?.actions.orEmpty().map { it.title.toString() }

    /** Taps a button of the ongoing notification, as the user does where Android shows it. */
    private fun tapAction(name: String) {
        val action = checkNotNull(ongoing()?.actions?.firstOrNull { it.title.toString() == name }) { "no button $name: ${actionNames()}" }
        action.actionIntent.send()
    }

    private fun startFailure(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_START_FAILURE }?.notification

    private fun connectLikeTheCard(): MediaController {
        val token = SessionToken(context, ComponentName(context, MonitorService::class.java))
        val future = AtomicReference<com.google.common.util.concurrent.ListenableFuture<MediaController>>()
        instrumentation.runOnMainSync { future.set(MediaController.Builder(context, token).buildAsync()) }
        return future.get().get(10, TimeUnit.SECONDS)
    }

    private fun titleOf(card: MediaController): String = onMainValue { card.mediaMetadata.title?.toString().orEmpty() }

    private fun subtitleOf(card: MediaController): String = onMainValue { card.mediaMetadata.artist?.toString().orEmpty() }

    private fun <T> onMainValue(read: () -> T): T {
        val value = AtomicReference<T>()
        instrumentation.runOnMainSync { value.set(read()) }
        return value.get()
    }

    private fun start(url: String) {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, url, ""))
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
                "State ${MonitorMode.state}, watchdog \"${MonitorMode.watchdogText}\", notice \"${MonitorMode.notice}\", " +
                "notification \"${ongoingTitle()}\" / \"${ongoingText()}\" ${actionNames()}\n" +
                DiagnosticLog.text().lines().takeLast(LOG_LINES).joinToString("\n"),
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"

        /** The ids the service posts its notifications with. */
        const val NOTIFICATION_ONGOING = 1
        const val NOTIFICATION_START_FAILURE = 3

        /** What the service and the card need to follow a change; generous for slow runners. */
        const val UI_MS = 15_000L
        const val SLOW_MARGIN_MS = 10_000L

        const val RTSP_PORT = 554
        const val OUTAGE_SEEN_MS = 45_000L

        /**
         * How long the notification may lag behind the card. Android passes it on in its own time,
         * and a slow runner takes longer; a lag this long would still be one nobody notices.
         */
        const val PROPAGATION_MS = 5_000L
        const val CLOCK_TOLERANCE_MS = 100L
        const val POLL_MS = 100L

        /** How long nothing may sound after a failed start. */
        const val QUIET_CHECK_MS = 3_000L
        const val LOG_LINES = 40
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
