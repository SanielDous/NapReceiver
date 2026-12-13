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
     * for the run and the decoder with it; the connection comes back as after any player error.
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

            MonitorService.failVideoDecoderForTests = true
            waitUntil("the picture is off for the run", UI_MS + SLOW_MARGIN_MS) {
                "picture in the notification off for this run: error of the video decoder" in DiagnosticLog.text()
            }
            waitUntil("the picture goes", UI_MS) { card.artwork == null }
            waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
            waitUntil("the video decoder stops", UI_MS) { "video decoder switched off" in DiagnosticLog.text() }
            SystemClock.sleep(OFF_WATCH_MS)
            assertNull("no picture for the rest of the run", card.artwork)
            assertFalse(MonitorMode.alarm)
        }
    }

    /**
     * The player waits for the network now and then. Such a wait must not end the picture: one
     * outside the window after a picture, and one that ends by itself inside it.
     */
    @Test
    fun aWaitOfThePlayerThatIsNotThePicturesKeepsThePicture() {
        MonitorService.pictureIntervalForTestsMs = 60_000
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        DiagnosticLog.verbose = true
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val pictureAt = SystemClock.elapsedRealtime()
            val waitsBefore = waits()

            // Inside the window, but the wait ends by itself before it is looked at again.
            sleepUntil(pictureAt + INSIDE_WINDOW_MS)
            holdTheVideo(SHORT_WAIT_MS)
            // Outside the window, long enough to be looked at.
            sleepUntil(pictureAt + OUTSIDE_WINDOW_MS)
            holdTheVideo(LONG_WAIT_MS)
            SystemClock.sleep(CHECK_SETTLE_MS)

            val log = DiagnosticLog.text()
            assertTrue("the player waited twice: $log", waits() >= waitsBefore + 2)
            assertFalse("the picture stays on: $log", "off for this run" in log)
            waitUntil("the player plays again", UI_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        }
    }

    /** A wait that begins when the joining time after a picture runs out, and stays, ends the picture. */
    @Test
    fun aWaitForTheVideoAfterAPictureEndsThePicture() {
        MonitorService.pictureIntervalForTestsMs = 60_000
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val pictureAt = SystemClock.elapsedRealtime()

            sleepUntil(pictureAt + INSIDE_WINDOW_MS)
            MonitorService.videoNotReadyForTests = true
            try {
                waitUntil("the picture is off for the run", UI_MS) {
                    "picture in the notification off for this run: the player waited for the video" in DiagnosticLog.text()
                }
            } finally {
                MonitorService.videoNotReadyForTests = false
            }
            waitUntil("the picture goes", UI_MS) { card.artwork == null }
            waitUntil("the video decoder stops", UI_MS) { "video decoder switched off" in DiagnosticLog.text() }
            waitUntil("the sound is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        }
    }

    /** The player's returns to buffering in the detailed log. */
    private fun waits(): Int = Regex("playback state 2").findAll(DiagnosticLog.text()).count()

    private fun holdTheVideo(ms: Long) {
        MonitorService.videoNotReadyForTests = true
        try {
            SystemClock.sleep(ms)
        } finally {
            MonitorService.videoNotReadyForTests = false
        }
    }

    private fun sleepUntil(elapsedRealtimeMs: Long) {
        val rest = elapsedRealtimeMs - SystemClock.elapsedRealtime()
        if (rest > 0) SystemClock.sleep(rest)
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

        /**
         * After a picture shows on the card: inside the window of 4 to 7 s after its frames went
         * back (shortly before the card shows it), and outside it.
         */
        const val INSIDE_WINDOW_MS = 4_400L
        const val OUTSIDE_WINDOW_MS = 9_000L

        /** A wait that ends before it is looked at again, 1 s after it began. */
        const val SHORT_WAIT_MS = 300L

        /** Long enough to be looked at, shorter than the detection time of 3 s. */
        const val LONG_WAIT_MS = 1_600L
        const val CHECK_SETTLE_MS = 1_500L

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
