package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.SetupMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F11a, issue #17: the picture in the notification, against the test camera of
 * `e2e/start-camera.sh` behind a [TcpRelay]. The picture comes every two seconds here instead of
 * every minute, and the tests say whether the screen is locked, in the place of the phone.
 */
@RunWith(AndroidJUnit4::class)
class NotificationPictureE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val cameraUrl: String =
        InstrumentationRegistry.getArguments().getString("cameraUrl") ?: DEFAULT_CAMERA_URL
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var relay: TcpRelay? = null
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        Cleanup.clearStores(context)
        SetupMarker(context).finished = true
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT)
        MonitorService.backgroundDelayForTestsMs = BACKGROUND_DELAY_MS
        MonitorService.pictureIntervalForTestsMs = INTERVAL_MS
        MonitorService.screenLockedForTests = false
        // The app must be on screen, otherwise Android does not let it start the service.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        MonitorMode.notice = ""
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        try {
            Cleanup.stopMonitoring(context)
        } finally {
            try {
                relay?.close()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                MonitorService.backgroundDelayForTestsMs = null
                MonitorService.pictureIntervalForTestsMs = null
                MonitorService.screenLockedForTests = null
                MonitorService.failVideoDecoderForTests = false
                MonitorService.videoNotReadyForTests = false
                MonitorService.videoHoldsPlayerForTests = false
                DiagnosticLog.verbose = false
                MonitorMode.notice = ""
            }
        }
        Cleanup.waitUntilServiceIsGone(context)
    }

    /**
     * With the setting on, a picture arrives once the app is closed, small and with its time below
     * the state; the sound stays connected all along. It goes on the lock screen, where none is
     * taken, and with an outage, and a fresh one follows the return.
     */
    @Test
    fun aPictureArrivesInTheBackgroundAndGoesWithTheLockScreenAndAnOutage() {
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        MediaCard(instrumentation).use { card ->
            assertNull("no picture while the app is in front", card.artwork)
            val meter = checkNotNull(MonitorMode.levelMeter)
            val buffersBefore = meter.totalBuffers

            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val first = checkNotNull(card.artwork)
            val bitmap = BitmapFactory.decodeByteArray(first, 0, first.size)
            assertNotNull("the picture is an image", bitmap)
            assertTrue("the picture is small: ${bitmap.width}", bitmap.width in 1..MAX_WIDTH)
            bitmap.recycle()
            val time = context.getString(R.string.notification_picture_time, "").trim()
            waitUntil("the time of the picture stands below the state", UI_MS) { time in card.subtitle }
            assertNotNull("the plain notification has the picture as well", ongoing()?.getLargeIcon())
            // What System UI reads: the session of the platform, behind the notification.
            waitUntil("the platform session has the picture", UI_MS) { platformArt() != null }
            waitUntil("a newer picture follows", PICTURE_MS) { card.artwork.let { it != null && !it.contentEquals(first) } }

            val log = DiagnosticLog.text()
            assertTrue("the log says the picture is on: $log", "picture in the notification on" in log)
            assertFalse("no picture failed: $log", "off for this run" in log)
            assertFalse("no outage for the picture: $log", "-> INTERRUPTED" in log || "player error" in log)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertTrue("the sound went on", meter.totalBuffers != buffersBefore)

            // Without the lock screen chosen, the picture goes when the phone is locked ...
            MonitorService.screenLockedForTests = true
            waitUntil("the picture goes on the lock screen", UI_MS) { card.artwork == null }
            assertNull("and the notification has none", ongoing()?.getLargeIcon())
            waitUntil("the platform session drops it as well", UI_MS) { platformArt() == null }
            // ... and no new one comes while it stays locked, nor a late one to the platform session.
            SystemClock.sleep(LOCKED_WATCH_MS)
            assertNull("no picture while locked", card.artwork)
            assertNull("the platform session stays without a picture", platformArt())
            MonitorService.screenLockedForTests = false
            waitUntil("a picture once unlocked", PICTURE_MS) { card.artwork != null }

            // An outage takes the picture away at once; an old one must not suggest that all is well.
            relay().cut()
            waitUntil("the outage is seen", DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
            waitUntil("the picture goes with the connection", UI_MS) { card.artwork == null && time !in card.subtitle }
            waitUntil("and from the platform session", UI_MS) { platformArt() == null }
            relay().pass()
            waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
            waitUntil("a fresh picture after the return", PICTURE_MS) { card.artwork != null }
            assertFalse(MonitorMode.alarm)
        }
    }

    /**
     * The case of the device test (Pixel, Android 17): the Home button only stops the app, and its
     * screen keeps the surface it gave the player. The picture comes all the same, from the
     * picture surface, and goes when the app is back in front, which then shows the live picture.
     */
    @Test
    fun aPictureArrivesWhileTheAppIsOnlyStopped() {
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        MediaCard(instrumentation).use { card ->
            val meter = checkNotNull(MonitorMode.levelMeter)
            val buffersBefore = meter.totalBuffers
            checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val log = DiagnosticLog.text()
            assertTrue("the decoder drew into the picture surface: $log", "picture surface for the background" in log)
            assertFalse("no picture failed: $log", "off for this run" in log)
            assertFalse("no outage for the picture: $log", "-> INTERRUPTED" in log || "player error" in log)
            assertTrue("the sound went on", meter.totalBuffers != buffersBefore)

            checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
            waitUntil("the picture goes with the app in front", UI_MS) { card.artwork == null }
            waitUntil("the picture surface ends", UI_MS) { "picture surface ended" in DiagnosticLog.text() }
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /** With the setting off, as by default, nothing changes: no picture, and the decoder stops. */
    @Test
    fun withTheSettingOffNoPictureIsTaken() {
        SettingsStore(context).save(QUICK)
        startConnected()
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("the video decoder stops in the background", BACKGROUND_SEEN_MS) {
                "video decoder switched off" in DiagnosticLog.text()
            }
            SystemClock.sleep(OFF_WATCH_MS)
            assertNull("no picture on the card", card.artwork)
            assertNull("no picture in the notification", ongoing()?.getLargeIcon())
            assertFalse("nothing about pictures: ${DiagnosticLog.text()}", "picture in the notification" in DiagnosticLog.text())
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /** Switched off during a run, the picture goes at once, none follows, and the decoder stops. */
    @Test
    fun switchedOffDuringARunThePictureGoesAtOnce() {
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }

            SettingsStore(context).save(QUICK)
            waitUntil("the picture goes", UI_MS) { card.artwork == null && platformArt() == null }
            waitUntil("the video decoder stops", UI_MS) { "video decoder switched off" in DiagnosticLog.text() }
            assertTrue(DiagnosticLog.text(), "picture in the notification switched off" in DiagnosticLog.text())
            SystemClock.sleep(OFF_WATCH_MS)
            assertNull("no new picture", card.artwork)
            assertNull("no picture in the notification", ongoing()?.getLargeIcon())
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /**
     * A failing video decoder, which runs in the background only for the picture, ends the picture
     * for the run and the decoder with it. The error never reaches the player: no player error, no
     * outage, no reconnect, and the sound plays on.
     */
    @Test
    fun anErrorOfTheVideoDecoderEndsThePictureForTheRun() {
        // One picture at once, the next only after a minute: the error comes between two pictures,
        // so it is the decoder's alone.
        MonitorService.pictureIntervalForTestsMs = 60_000
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val meter = checkNotNull(MonitorMode.levelMeter)

            MonitorService.failVideoDecoderForTests = true
            waitUntil("the picture is off for the run", UI_MS + SLOW_MARGIN_MS) {
                "picture in the notification off for this run: error of the video decoder" in DiagnosticLog.text()
            }
            waitUntil("the picture goes", UI_MS) { card.artwork == null }
            waitUntil("the video decoder stops", UI_MS) { "video decoder switched off" in DiagnosticLog.text() }
            val buffersAfterError = meter.totalBuffers
            SystemClock.sleep(OFF_WATCH_MS)
            val log = DiagnosticLog.text()
            assertFalse("the error did not reach the player: $log", "player error" in log)
            assertFalse("no outage: $log", "-> INTERRUPTED" in log || "-> CONNECTING" in log.substringAfter("off for this run"))
            assertTrue("the sound went on", meter.totalBuffers != buffersAfterError)
            assertNull("no picture for the rest of the run", card.artwork)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse(MonitorMode.alarm)
        }
    }

    /**
     * The design: in the background the video renderer never makes the player wait. A decoder that
     * gives no frame, which in front makes the player wait at once (checked first, so that the
     * hook is known to work), changes nothing for the sound in the background.
     */
    @Test
    fun aDecoderWithoutFramesNeverHoldsTheSoundInTheBackground() {
        MonitorService.pictureIntervalForTestsMs = 60_000
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        DiagnosticLog.verbose = true
        MediaCard(instrumentation).use { card ->
            // CONNECTED comes with the first sound; the player may still be buffering then.
            waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
            val inFront = waits()
            holdTheDecoder(SHORT_HOLD_MS)
            waitUntil("in front, the player waited for the video", UI_MS) { waits() > inFront }
            waitUntil("and plays again", UI_MS) { MonitorMode.state == WatchdogState.CONNECTED }

            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val meter = checkNotNull(MonitorMode.levelMeter)
            val waitsBefore = waits()
            val buffersBefore = meter.totalBuffers
            holdTheDecoder(LONG_HOLD_MS)
            SystemClock.sleep(CHECK_SETTLE_MS)

            val log = DiagnosticLog.text()
            assertEquals("the player did not wait in the background: $log", waitsBefore, waits())
            assertTrue("the sound went on", meter.totalBuffers != buffersBefore)
            assertFalse("the picture stays on: $log", "off for this run" in log)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /**
     * The second line of defence: should the video make the player wait in the background all the
     * same (a hook breaks the guarantee here), the picture goes at the first wait, not after many,
     * and the sound comes back.
     */
    @Test
    fun theFirstWaitForTheVideoEndsThePicture() {
        MonitorService.pictureIntervalForTestsMs = 60_000
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        DiagnosticLog.verbose = true
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val waitsBefore = waits()

            MonitorService.videoHoldsPlayerForTests = true
            try {
                waitUntil("the picture is off for the run", UI_MS) {
                    "picture in the notification off for this run: the player waited for the video" in DiagnosticLog.text()
                }
            } finally {
                MonitorService.videoHoldsPlayerForTests = false
            }
            assertEquals("off at the first wait: ${DiagnosticLog.text()}", waitsBefore + 1, waits())
            waitUntil("the picture goes", UI_MS) { card.artwork == null }
            waitUntil("the video decoder stops", UI_MS) { "video decoder switched off" in DiagnosticLog.text() }
            waitUntil("the sound is back", RECONNECT_MS) {
                MonitorMode.state == WatchdogState.CONNECTED && "playback state 3" in DiagnosticLog.text().substringAfter("off for this run")
            }
        }
    }

    /**
     * A wait for the network, with no data from the camera for a moment, is not the picture's: it
     * stays on. The relay withholds picture and sound for a little less than the detection time.
     */
    @Test
    fun aWaitForTheNetworkKeepsThePicture() {
        relay?.close()
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, filtering = true)
        MonitorService.pictureIntervalForTestsMs = 60_000
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        DiagnosticLog.verbose = true
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val waitsBefore = waits()

            relay().media = false
            SystemClock.sleep(NETWORK_GAP_MS)
            relay().media = true
            SystemClock.sleep(CHECK_SETTLE_MS)
            waitUntil("the player plays again", UI_MS) { MonitorMode.state == WatchdogState.CONNECTED }

            val log = DiagnosticLog.text()
            assumeTrue("the player waited for the network: $log", waits() > waitsBefore)
            assertFalse("the picture stays on: $log", "off for this run" in log)
        }
    }

    /** The player's returns to buffering in the detailed log. */
    private fun waits(): Int = Regex("playback state 2").findAll(DiagnosticLog.text()).count()

    private fun holdTheDecoder(ms: Long) {
        MonitorService.videoNotReadyForTests = true
        try {
            SystemClock.sleep(ms)
        } finally {
            MonitorService.videoNotReadyForTests = false
        }
    }

    /** A stream without video gives no picture; after 30 s the picture is off and the decoder too. */
    @Test
    fun withoutVideoThePictureEndsAfterThirtySeconds() {
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        val audioOnly = relay().route(cameraUrl).replaceAfterLast('/', "aac")
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, audioOnly, ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("the picture gives up", NO_VIDEO_MS) {
                "picture in the notification off for this run: no video" in DiagnosticLog.text()
            }
            waitUntil("the video decoder stops", UI_MS) { "video decoder switched off" in DiagnosticLog.text() }
            assertNull(card.artwork)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /** The picture of the platform's session, which System UI shows, found through the notification. */
    private fun platformArt(): Bitmap? {
        val token = ongoing()?.extras?.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
            ?: return null
        val metadata = MediaController(context, token).metadata ?: return null
        return ART_KEYS.firstNotNullOfOrNull { metadata.getBitmap(it) }
    }

    private fun relay(): TcpRelay = checkNotNull(relay)

    private fun startConnected() {
        ContextCompat.startForegroundService(context, MonitorService.startIntent(context, relay().route(cameraUrl), ""))
        waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
    }

    /** The app goes away for real, so that its screen no longer holds the frames. */
    private fun closeTheApp() {
        checkNotNull(scenario).moveToState(Lifecycle.State.DESTROYED)
    }

    /** The ongoing notification of the service (its id 1). */
    private fun ongoing(): Notification? =
        notifications.activeNotifications.firstOrNull { it.id == NOTIFICATION_ONGOING }?.notification

    /** T6: waits against the clock of the device, with a generous limit for slow runners. */
    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError(
            "Timed out after $timeoutMs ms waiting until $what. State ${MonitorMode.state}, " +
                "watchdog \"${MonitorMode.watchdogText}\", log: ${DiagnosticLog.text().takeLast(LOG_TAIL)}",
        )
    }

    private companion object {
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554

        /** A short detection time; the default grace period, so that a return needs no hurry. */
        val QUICK = AppSettings(detectionTimeSeconds = 3, maxReconnectDelaySeconds = 5)
        const val DETECTION_MS = 3_000L
        const val BACKGROUND_DELAY_MS = 500L
        const val INTERVAL_MS = 2_000L
        const val MAX_WIDTH = 640
        const val NOTIFICATION_ONGOING = 1

        /** The change to the background, a tick, at most five seconds for a frame, and a slow runner. */
        const val PICTURE_MS = 20_000L
        const val UI_MS = 5_000L
        const val LOCKED_WATCH_MS = 3 * INTERVAL_MS
        const val OFF_WATCH_MS = 3 * INTERVAL_MS
        const val BACKGROUND_SEEN_MS = 15_000L

        /** Long enough for the player to see it in front. */
        const val SHORT_HOLD_MS = 1_000L

        /** Longer than the second after which a wait is looked at again, shorter than the detection time of 3 s. */
        const val LONG_HOLD_MS = 2_500L
        const val CHECK_SETTLE_MS = 1_500L

        /** No data for a little less than the detection time of 3 s. */
        const val NETWORK_GAP_MS = 2_000L

        /** The 30 s without video, the change to the background, and a slow runner. */
        const val NO_VIDEO_MS = 50_000L

        /** Where a session of the platform may carry its picture. */
        val ART_KEYS = listOf(
            MediaMetadata.METADATA_KEY_ART,
            MediaMetadata.METADATA_KEY_ALBUM_ART,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON,
        )
        const val RECONNECT_MS = 60_000L
        const val SLOW_MARGIN_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_TAIL = 3_000
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
