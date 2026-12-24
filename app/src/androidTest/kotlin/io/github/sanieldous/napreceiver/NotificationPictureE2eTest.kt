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
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.video.VideoStallWatch
import io.github.sanieldous.napreceiver.core.video.WaitBudget
import io.github.sanieldous.napreceiver.core.view.SavedZoom
import io.github.sanieldous.napreceiver.core.view.ZoomSection
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.PictureZoomStore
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

    /** The measure of the sound's lag behind the camera, open from [startWithALateKeyFrame] to the end. */
    private var liveLag: LiveLag? = null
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
        // Before the activity opens, which reads whether to open the small window (F8a, on by
        // default since issue #267): these tests stop it behind another activity, without a window.
        SettingsStore(context).save(QUICK)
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
                liveLag?.close()
                relay?.close()
            } finally {
                scenario?.close()
                Cleanup.clearStores(context)
                MonitorService.backgroundDelayForTestsMs = null
                MonitorService.pictureIntervalForTestsMs = null
                MonitorService.screenLockedForTests = null
                MonitorService.failVideoDecoderForTests = false
                MonitorService.videoNotReadyForTests = false
                MonitorService.videoWithholdsFramesForTests = false
                MonitorService.videoHoldsPlayerForTests = false
                MonitorService.videoDecoderSetupDelayForTestsMs = null
                MonitorService.videoDecoderReleaseDelayForTestsMs = null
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
            assertFalse("no picture failed: $log", PICTURE_OFF in log)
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
     * picture surface, and goes when the app is back in front, which then shows the live picture:
     * its first frame reaches the screen after the picture surface ended.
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
            assertTrue("the stopped app kept its surface, as on the device: $log", "the app's screen keeps its surface" in log)
            assertTrue("the first frame went to the picture surface: $log", "first video frame on the picture surface" in log)
            assertFalse("no picture failed: $log", PICTURE_OFF in log)
            assertFalse("no outage for the picture: $log", "-> INTERRUPTED" in log || "player error" in log)
            assertTrue("the sound went on", meter.totalBuffers != buffersBefore)

            checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
            waitUntil("the picture goes with the app in front", UI_MS) { card.artwork == null }
            waitUntil("the picture surface ends", UI_MS) { "ended after" in DiagnosticLog.text() }
            waitUntil("the screen shows the video again", PICTURE_MS) { "first video frame on the screen" in after("ended after") }
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /**
     * Issue #241: zoomed in the app, the notification shows the same section: twice the size, off
     * the middle on both axes and at no edge, cut from the 640 x 360 frame of the test camera, so
     * 320 x 180 from (20, 30). At twice the size the section has the pixels of the whole picture
     * one to one, so a grid of it is compared with the whole picture at that place and at places
     * shifted, mirrored or with a wrong sign: that place must match best. The section is read for
     * every picture, from the entry of the run's camera (issue #250): a section stored for another
     * camera changes nothing, one of this camera for a video of another shape makes it whole. The
     * screen is gone by then, as at night; the store is what the home screen writes (see
     * HomeLayoutUiTest for that part).
     */
    @Test
    fun aZoomInTheAppGivesTheSameSectionInTheNotification() {
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            // After the screen is gone, so that its picture, which starts whole, cannot write over it.
            val zoomStore = PictureZoomStore(context)
            zoomStore.save(SavedZoom(TEST_CAMERA, ZOOMED, FRAME_WIDTH, FRAME_HEIGHT))
            waitUntil("a picture of the section on the card", PICTURE_MS) { card.size() == SECTION_SIZE }
            val section = checkNotNull(card.picture())

            // Issue #250, F6: the section of another camera, stored last, leaves this camera's
            // picture alone; several pictures later it is still the section.
            zoomStore.save(SavedZoom("another camera", ZoomSection(), FRAME_WIDTH, FRAME_HEIGHT))
            SystemClock.sleep(3 * INTERVAL_MS)
            assertEquals("still the section after another camera was unzoomed", SECTION_SIZE, card.size())
            // A section stored for this camera with a video of another shape gives the whole picture.
            zoomStore.save(SavedZoom(TEST_CAMERA, ZOOMED, FRAME_WIDTH, FRAME_WIDTH))
            waitUntil("the whole picture for a video of another shape", PICTURE_MS) { card.size() == FRAME_WIDTH to FRAME_HEIGHT }
            val whole = checkNotNull(card.picture())
            try {
                assertSectionAt(section, whole, SECTION_LEFT, SECTION_TOP)
            } finally {
                section.recycle()
                whole.recycle()
            }
            val log = DiagnosticLog.text()
            assertTrue("the log names the section: $log", "picture section: the app's zoom, 320x180 of 640x360" in log)
            val afterSection = log.substringAfter("picture section: the app's zoom, 320x180 of 640x360")
                .substringBefore("picture section: whole (zoomed for another camera")
            assertFalse("another camera never unzoomed it: $log", "picture section: whole" in afterSection)
            assertTrue("and the whole picture for another shape: $log", "picture section: whole (zoomed for another camera, a video of another shape" in log)
            assertFalse("no picture failed: $log", PICTURE_OFF in log)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /**
     * Issue #241: with "Use the zoom from the app" off, the picture is whole although the app was
     * zoomed; switched on during the run, the next picture shows the section.
     */
    @Test
    fun withTheZoomSwitchedOffThePictureIsWhole() {
        SettingsStore(context).save(QUICK.copy(notificationPicture = true, pictureFollowsZoom = false))
        startConnected()
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            PictureZoomStore(context).save(SavedZoom(TEST_CAMERA, ZOOMED, FRAME_WIDTH, FRAME_HEIGHT))
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            // A few pictures, all whole.
            repeat(2) {
                val before = card.artwork
                waitUntil("a newer picture", PICTURE_MS) { card.artwork.let { it != null && !it.contentEquals(before) } }
                assertEquals("the picture is whole", FRAME_WIDTH to FRAME_HEIGHT, card.size())
            }
            assertTrue(DiagnosticLog.text(), "picture section: whole (the zoom is not followed)" in DiagnosticLog.text())

            SettingsStore(context).save(QUICK.copy(notificationPicture = true))
            waitUntil("the section once switched on", PICTURE_MS) { card.size() == SECTION_SIZE }
            assertFalse(DiagnosticLog.text(), PICTURE_OFF in DiagnosticLog.text())
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /**
     * Issue #217: the playback thread, which feeds the sound, is granted at most
     * [WaitBudget.BUDGET_MS] of waits for video decoders in all within [WaitBudget.WINDOW_MS]. At
     * the return from the picture surface the decoder of the picture surface goes
     * ([RETURN_RELEASE_MS], within the wait for a release) and the one for the screen is set up
     * right after ([RETURN_SETUP_MS], within the wait for a set-up): each wait within its own bound,
     * both together beyond the budget. Without the shared budget the thread waited for both, about
     * 210 ms; with it, the set-up gets what the release left and goes on beside the sound. What
     * the waits were granted is exact; what they took includes a thread that wakes late, and is
     * only told. The hook makes the release slow after the decoder let go, so this test cannot see
     * a picture surface closed too early; that order is checked by the unit tests of the worker.
     */
    @Test
    fun theReturnFromThePictureSurfaceWaitsForDecodersAtMostTheBudget() {
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        MediaCard(instrumentation).use { card ->
            checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            assertTrue("the decoder drew into the picture surface", "first video frame on the picture surface" in DiagnosticLog.text())
            MonitorService.videoDecoderReleaseDelayForTestsMs = RETURN_RELEASE_MS
            MonitorService.videoDecoderSetupDelayForTestsMs = RETURN_SETUP_MS
            checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
            waitUntil("the picture surface ends", UI_MS) { "ended after" in DiagnosticLog.text() }
            waitUntil("the screen shows the video again", PICTURE_MS) { "first video frame on the screen" in after("ended after") }
            val (grantedMs, tookMs) = checkNotNull(MonitorService.mostDecoderWaitsForTests).invoke()
            assertTrue(
                "the waits for decoders were granted at most their budget (${WaitBudget.BUDGET_MS} ms) within " +
                    "${WaitBudget.WINDOW_MS} ms: $grantedMs ms granted, $tookMs ms taken; log: ${DiagnosticLog.text().takeLast(LOG_TAIL)}",
                grantedMs <= WaitBudget.BUDGET_MS,
            )
            // And the hooks took effect: the release alone was waited for about this long (the wait
            // begins a moment after the worker started it, and two clocks round apart).
            assertTrue("the slow release was waited for: $grantedMs ms granted", grantedMs >= RETURN_RELEASE_MS - CLOCK_SLACK_MS)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /**
     * With the setting off, as by default, nothing changes: no picture, and the decoder stops. With
     * the decoder off by design, no frame comes for long, and that is no old picture (F5a).
     */
    @Test
    fun withTheSettingOffNoPictureIsTaken() {
        SettingsStore(context).save(QUICK)
        startConnected()
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("the video decoder stops in the background", BACKGROUND_SEEN_MS) {
                "video decoder switched off" in DiagnosticLog.text()
            }
            SystemClock.sleep(PAST_OLD_MS)
            assertNull("no picture on the card", card.artwork)
            assertNull("no picture in the notification", ongoing()?.getLargeIcon())
            assertFalse("nothing about pictures: ${DiagnosticLog.text()}", "picture in the notification" in DiagnosticLog.text())
            assertFalse("no old picture told: ${DiagnosticLog.text()}", PICTURE_OLD in DiagnosticLog.text() || MonitorMode.pictureOld)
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
     * until the app goes to the background again, and the decoder with it. The error never reaches the player: no player error, no
     * outage, no reconnect, and the sound plays on. The error is MediaCodec's own, provoked by a
     * call with an input buffer it never gave out; a fault the hardware reports by itself is not
     * covered, though Media3 hands it on the same way.
     */
    @Test
    fun anErrorOfTheVideoDecoderEndsThePictureUntilTheNextBackground() {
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
            waitUntil("the picture is off", UI_MS + SLOW_MARGIN_MS) {
                "$OFF_FOR_NOW: error of the video decoder" in DiagnosticLog.text()
            }
            waitUntil("the picture goes", UI_MS) { card.artwork == null }
            waitUntil("the video decoder stops", UI_MS) { "video decoder switched off" in DiagnosticLog.text() }
            val buffersAfterError = meter.totalBuffers
            SystemClock.sleep(OFF_WATCH_MS)
            val log = DiagnosticLog.text()
            assertFalse("the error did not reach the player: $log", "player error" in log)
            assertFalse("no outage: $log", "-> INTERRUPTED" in log || "-> CONNECTING" in log.substringAfter(PICTURE_OFF))
            assertTrue("the sound went on", meter.totalBuffers != buffersAfterError)
            assertNull("no picture while the app stays in the background", card.artwork)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse(MonitorMode.alarm)
        }
    }

    /**
     * Issue #190: the first video decoder of the session takes longer to set up than the playback
     * thread waits for it, as on a phone just switched on or with a busy decoder. It is set up off
     * the playback thread, and Media3 then never tells the player the format of the session. The
     * picture comes all the same once the app is closed: it does not wait for a video size that the
     * player will never learn, nor give up after 30 s for want of it.
     */
    @Test
    fun aSlowFirstSetUpOfTheVideoDecoderStillGivesAPicture() {
        MonitorService.videoDecoderSetupDelayForTestsMs = SLOW_SETUP_MS
        // The detailed log says that a set-up went on off the playback thread: the precondition.
        SettingsStore(context).save(QUICK.copy(notificationPicture = true, diagnosticLog = true))
        startConnected()
        // The screen, launched before the setting was stored, may have applied it as off; the set-up
        // for the picture surface, as slow as the first, then still writes its line.
        DiagnosticLog.verbose = true
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val log = DiagnosticLog.text()
            assertTrue("the slow set-ups went on off the playback thread: $log", "video decoder set up off the playback thread in" in log)
            assertFalse("no picture failed: $log", PICTURE_OFF in log)
            assertFalse("the picture did not wait for a video size: $log", "no video size" in log)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /**
     * The design: once the session played, the video renderer never makes the player wait, in
     * front as in the background. A renderer that Media3 reads as not ready (the detailed log says
     * so, which shows that the hook works) changes nothing for the sound.
     */
    @Test
    fun aVideoRendererThatIsNotReadyNeverHoldsTheSoundInTheBackground() {
        MonitorService.pictureIntervalForTestsMs = 60_000
        // Issue #188: the detailed log from the start of monitoring, not only once CONNECTED is
        // seen. Since PR 181 CONNECTED comes once the player plays; a "video not ready" noted in
        // between was dropped from the compact log and still used up the renderer's interval of
        // 5 s between such lines, so that the hold below wrote none.
        SettingsStore(context).save(QUICK.copy(notificationPicture = true, diagnosticLog = true))
        startConnected()
        // The screen, launched before the setting was stored, may have read it as off and applied
        // that once its slow first read ended; on again in any case.
        DiagnosticLog.verbose = true
        MediaCard(instrumentation).use { card ->
            waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
            val inFront = WaitSpan.begin()
            // A line written during the hold, which shows that the hook works. One noted shortly
            // before it, as Media3 reads the video as not ready now and then, puts the next one off
            // by up to 5 s: the hold lasts until it comes, and at least long enough for the player
            // to see it.
            val notReadyBefore = notReadyLines()
            val holdStarted = SystemClock.elapsedRealtime()
            MonitorService.videoNotReadyForTests = true
            try {
                waitUntil("in front, the video was not ready", NOT_READY_SEEN_MS) { notReadyLines() > notReadyBefore }
                SystemClock.sleep(maxOf(0, holdStarted + SHORT_HOLD_MS - SystemClock.elapsedRealtime()))
            } finally {
                MonitorService.videoNotReadyForTests = false
            }
            SystemClock.sleep(CHECK_SETTLE_MS)
            // N8 does not cover this span or the one in the background below: nothing happens at a
            // decoder or at the picture's surface, so by N8 any interruption here is a defect. A
            // wait under 1 s whose named cause is the audio renderer is tolerated all the same (the
            // emulator's audio stall, #288); anything else fails. That rests on a decision for PR
            // #287 (e2e/README.md), not on N8.
            inFront.assertVideoNeverHeldTheSound("in front, the player did not wait for it")

            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val meter = checkNotNull(MonitorMode.levelMeter)
            val waitsBefore = WaitSpan.begin()
            val buffersBefore = meter.totalBuffers
            holdTheDecoder(LONG_HOLD_MS)
            SystemClock.sleep(CHECK_SETTLE_MS)

            val log = DiagnosticLog.text()
            // Not N8 either: the decision for PR #287 above.
            waitsBefore.assertVideoNeverHeldTheSound("the player did not wait in the background", log)
            assertTrue("the sound went on", meter.totalBuffers != buffersBefore)
            assertFalse("the picture stays on: $log", PICTURE_OFF in log)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /**
     * A decoder that is stuck for real: it keeps every frame it decoded and soon takes no more
     * input. In the background the player does not wait for it, the sound plays on, new decoders
     * are tried (F5a), and after 20 s without a frame the picture is off. Issue #116: once the app
     * was opened and left again, the picture comes back. The camera's first key frame comes late
     * ([startWithALateKeyFrame]): the start is no outage either.
     */
    @Test
    fun aStuckDecoderNeverHoldsTheSoundAndEndsThePicture() {
        MonitorService.pictureIntervalForTestsMs = 60_000
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startWithALateKeyFrame()
        DiagnosticLog.verbose = true
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val meter = checkNotNull(MonitorMode.levelMeter)
            val waitsBefore = WaitSpan.begin()
            val buffersBefore = meter.totalBuffers

            MonitorService.videoWithholdsFramesForTests = true
            try {
                waitUntil("the stuck decoder ends the picture", STALL_MS) {
                    "$OFF_FOR_NOW: no frame from the video decoder" in DiagnosticLog.text()
                }
            } finally {
                MonitorService.videoWithholdsFramesForTests = false
            }
            val log = DiagnosticLog.text()
            // F5a: new decoders were tried first, after 6 and 16 s.
            assertTrue(
                "the decoder was restarted before the picture went: $log",
                "video decoder restarted" in log.substringBefore(PICTURE_OFF),
            )
            waitsBefore.assertVideoNeverHeldTheSound("the player did not wait for the stuck decoder", log)
            assertFalse("no player error, no outage: $log", "player error" in log || "-> INTERRUPTED" in log)
            // The picture surface is no screen: its pictures carry their time (F5a, F11a).
            assertFalse("no old picture told on the picture surface: $log", PICTURE_OLD in log || MonitorMode.pictureOld)
            assertTrue("the sound went on", meter.totalBuffers != buffersBefore)
            waitUntil("the picture goes", UI_MS) { card.artwork == null }
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

            // Issue #116: the parent opens the app and leaves it again; the picture comes back.
            checkNotNull(scenario).close()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            waitUntil("the app is in front", UI_MS) { MonitorMode.foreground }
            closeTheApp()
            waitUntil("the picture is on again", RECONNECT_MS) { "pictures on again after the failure" in DiagnosticLog.text() }
            waitUntil("a picture on the card again", RECONNECT_MS) { card.artwork != null }
            assertFalse(MonitorMode.alarm)
        }
    }

    /**
     * The owner's setup: a background stream of its own, and the app only stopped. The picture
     * surface goes to the renderer between the end of the main session and the start of the
     * background one, so that the first frame of the new session lands on it, and comes back the
     * same way; after the return the screen shows the video again.
     */
    @Test
    fun withABackgroundStreamThePictureSurfaceChangesHandsBetweenTheSessions() {
        val camera = Uri.parse(cameraUrl)
        TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT).use { backgroundRelay ->
            // Issue #179: a change completes once its session plays; its time is checked below.
            SettingsStore(context).save(QUICK.copy(notificationPicture = true, detectionTimeSeconds = SessionTimes.DETECTION_S))
            val main = relay().route(cameraUrl)
            val background = backgroundRelay.route(cameraUrl)
            assertTrue("two addresses", main != background)
            ContextCompat.startForegroundService(context, MonitorService.startIntent(context, main, background))
            waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
            // The hand-over between two sessions with a picture: the main session's first frame is
            // on the screen before the change. A session plays before its first frame (F5), and a
            // change begun before it left the old session's first frame to be told after the change
            // began (big run 51523643807, before the service judged frames by their session).
            waitUntil("the main session's picture is on the screen", PICTURE_MS) { "first video frame on the screen" in DiagnosticLog.text() }
            MediaCard(instrumentation).use { card ->
                checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
                waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
                val toBackground = after(TO_BACKGROUND)
                assertTrue("the stream changed: ${DiagnosticLog.text()}", TO_BACKGROUND in DiagnosticLog.text())
                // connect() logs the change first, then hands the surface over behind the stop.
                assertTrue("the surface came with the change: $toBackground", "picture surface for the background" in toBackground)
                assertTrue(
                    "the first frame of the new session went to it: $toBackground",
                    "first video frame on the picture surface" in toBackground,
                )
                assertFalse("none on the screen meanwhile: $toBackground", "first video frame on the screen" in toBackground)

                checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
                waitUntil("the picture goes with the app in front", UI_MS) { card.artwork == null }
                waitUntil("back on the main stream", RECONNECT_MS) {
                    MonitorMode.state == WatchdogState.CONNECTED && TO_MAIN in DiagnosticLog.text()
                }
                waitUntil("the screen shows the video again", PICTURE_MS) { "first video frame on the screen" in after(TO_MAIN) }
                val back = after(TO_MAIN)
                assertTrue("the surface went back with the change: $back", "ended after" in back)
                val log = DiagnosticLog.text()
                assertFalse("no picture failed: $log", PICTURE_OFF in log)
                assertFalse("no outage, no player error: $log", "-> INTERRUPTED" in log || "player error" in log)
                val plays = SessionTimes.playsAfter(log, "mode change")
                assertTrue("early warning: a change took longer than ${SessionTimes.PLAYS_WITHIN_MS} ms to play, close to the detection time: $plays ms", plays.size >= 2 && plays.all { it < SessionTimes.PLAYS_WITHIN_MS })
                SessionTimes.assertPlayedSoonAfterSound(log, "mode change")
            }
        }
    }

    /**
     * Review of PR 181, issue #280: the app comes back in front, and the main stream's first key
     * frame comes only 8 s after the connection, while its sound flows from the start (the test
     * camera sends one every 2 s). Until issue #280 the player waited for it, and the change ended
     * as an outage after the detection time. Now the sound plays at once, the change is done
     * without an outage, the picture joins with the late key frame, and nothing is replaced.
     */
    @Test
    fun aChangeWhoseFirstKeyFrameComesLatePlaysItsSoundAtOnce() {
        val camera = Uri.parse(cameraUrl)
        val host = checkNotNull(camera.host)
        val port = camera.port.takeIf { it > 0 } ?: RTSP_PORT
        TcpRelay(host, port, filtering = true).use { mainRelay ->
            TcpRelay(host, port).use { backgroundRelay ->
                SettingsStore(context).save(AppSettings(pictureInPicture = false))
                val main = mainRelay.route(cameraUrl)
                val background = backgroundRelay.route(cameraUrl)
                ContextCompat.startForegroundService(context, MonitorService.startIntent(context, main, background))
                waitUntil("state is CONNECTED", 30_000) { MonitorMode.state == WatchdogState.CONNECTED }
                checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
                waitUntil("on the background stream", RECONNECT_MS) {
                    MonitorMode.state == WatchdogState.CONNECTED && "mode change to the background stream plays" in after(TO_BACKGROUND)
                }
                mainRelay.videoDelayMs = LATE_KEY_FRAME_MS
                checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
                waitUntil("back on the main stream, playing", LATE_KEY_FRAME_MS + RECONNECT_MS) {
                    MonitorMode.state == WatchdogState.CONNECTED && "mode change to the foreground stream plays" in after(TO_MAIN)
                }
                val plays = SessionTimes.playsAfter(after(TO_MAIN), "mode change to the foreground")
                assertTrue("it did not wait for the key frame: $plays, log: ${after(TO_MAIN)}", plays.single() < SessionTimes.PLAYS_WITHIN_MS)
                SessionTimes.assertPlayedSoonAfterSound(after(TO_MAIN), "mode change to the foreground")
                waitUntil("the picture joins with the late key frame", LATE_KEY_FRAME_MS + UI_MS) {
                    "first video frame on the screen" in after(TO_MAIN)
                }
                val back = after(TO_MAIN)
                assertFalse("no outage: $back", "-> INTERRUPTED" in back)
                assertFalse("not replaced by a new attempt: $back", "reconnect attempt" in back)
                assertEquals("no other session played: $back", 1, SessionTimes.playsAfter(back, "").size)
                assertFalse("no alarm: $back", "-> ALARM" in back || MonitorMode.alarm)
            }
        }
    }

    /**
     * Review of PR 115: a picture surface that ends in the background (here the setting goes off)
     * gives the screen's output back only with the next decoder. Back in front much later, the new
     * decoder then has Media3's joining time for its first frame, and the player does not wait.
     *
     * Media3's joining time ends with that first frame. The frames after it can still be late, as
     * the new decoder starts with no lead on the sound: once (run 49829455566) the player waited
     * 61 ms, 376 ms after the first frame. A renderer that Media3 reads as not ready right after the
     * first frame stands in for the late frames; the watch goes on well past the first seconds, so
     * that a wait put off is seen as well as one at once.
     */
    @Test
    fun aPictureSurfaceEndedInTheBackgroundDoesNotMakeTheReturnWait() {
        SettingsStore(context).save(QUICK.copy(notificationPicture = true))
        startConnected()
        DiagnosticLog.verbose = true
        MediaCard(instrumentation).use { card ->
            waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
            checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            // Only with the screen's surface kept is there an output to give back at all.
            assertTrue(
                "the stopped app kept its surface: ${DiagnosticLog.text()}",
                "the app's screen keeps its surface" in DiagnosticLog.text(),
            )

            SettingsStore(context).save(QUICK)
            waitUntil("the picture surface ends", UI_MS) { "ended after" in DiagnosticLog.text() }
            waitUntil("the video decoder stops", UI_MS) { "video decoder switched off" in DiagnosticLog.text() }
            // Longer than the joining time of 5 s: it would have run out by now.
            SystemClock.sleep(PAST_JOINING_MS)
            val waitsBefore = WaitSpan.begin()

            checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
            waitUntil("the screen shows the video again", PICTURE_MS) {
                "first video frame on the screen" in after("video decoder wanted again")
            }
            val firstFrameSeenAt = SystemClock.elapsedRealtime()
            holdTheDecoder(SHORT_HOLD_MS)
            SystemClock.sleep(maxOf(0, firstFrameSeenAt + RETURN_WATCH_MS - SystemClock.elapsedRealtime()))
            val log = DiagnosticLog.text()
            assertTrue("the video was not ready: $log", VIDEO_NOT_READY in after("video decoder wanted again"))
            waitsBefore.assertVideoNeverHeldTheSound("the player did not wait for the video at the return", log)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        }
    }

    /**
     * F10c, as set by default: with the setting off, the decoder of an app that is only stopped
     * goes off in the background, while the screen keeps its surface. Back in front a new decoder
     * starts on the same output, which Media3 grants no joining time; it waits for the next key
     * frame (every 2 s with the test camera). The sound must not wait with it; before the fix the
     * player waited 1.1 s here (run 49837090994).
     */
    @Test
    fun withTheSettingOffTheReturnOfAStoppedAppDoesNotWaitForTheVideo() {
        SettingsStore(context).save(QUICK)
        startConnected()
        DiagnosticLog.verbose = true
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
        waitUntil("the video decoder stops in the background", BACKGROUND_SEEN_MS) {
            "video decoder switched off" in DiagnosticLog.text()
        }
        // A while away, so that the return is one of its own.
        SystemClock.sleep(CHECK_SETTLE_MS)
        val waitsBefore = WaitSpan.begin()

        checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
        waitUntil("the decoder is wanted again", UI_MS) { "video decoder wanted again" in DiagnosticLog.text() }
        // Key frames of the test camera, and long after the first frames.
        SystemClock.sleep(RETURN_WATCH_MS)
        val log = DiagnosticLog.text()
        waitsBefore.assertVideoNeverHeldTheSound("the player did not wait for the video at the return", log)
        assertFalse("no outage, no player error: $log", "-> INTERRUPTED" in log || "player error" in log)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
    }

    /**
     * Review of PR 168: a session that began in the background, with the decoder off, has only the
     * sound's lead on the camera (250 ms buffered when it starts). Back in front, a decoder that
     * holds back frames (the emulator's keeps about 8, half a second) stays late; the sound must
     * not wait for it, neither at once nor once a few seconds have passed.
     */
    @Test
    fun aReturnIntoASessionThatBeganInTheBackgroundDoesNotWaitForTheVideo() {
        SettingsStore(context).save(QUICK)
        startConnected()
        DiagnosticLog.verbose = true
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
        waitUntil("the video decoder stops in the background", BACKGROUND_SEEN_MS) {
            "video decoder switched off" in DiagnosticLog.text()
        }
        // A new session in the background: the camera goes away for a moment and comes back.
        relay().cut()
        waitUntil("the outage is seen", DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        relay().pass()
        waitUntil("the camera is back", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        // The new session's own line, once it plays. "playback state 3" after "connected" is no
        // sign of it: the session plays before the watchdog says "connected", and then only the
        // rate line every 5 s says state 3, at times just after the wait ran out (run 51234782689).
        waitUntil("the new session plays", UI_MS) { " plays: first sound after " in after("-> INTERRUPTED") }
        SystemClock.sleep(CHECK_SETTLE_MS)
        val waitsBefore = WaitSpan.begin()

        checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
        waitUntil("the decoder is wanted again", UI_MS) { "video decoder wanted again" in DiagnosticLog.text() }
        SystemClock.sleep(RETURN_WATCH_MS)
        val log = DiagnosticLog.text()
        waitsBefore.assertVideoNeverHeldTheSound("the player did not wait for the video at the return", log)
        assertFalse("the picture was not given up: $log", "video decoder off:" in after("video decoder wanted again"))
        assertFalse("no further outage, no player error: $log", "player error" in log)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
    }

    /**
     * Review of PR 168: the camera's picture dies while its sound lives, in the background with the
     * decoder off. The decoder set up at the return gets no video and never a first frame. It does
     * not hold the sound, and it does not leave the old picture on the screen as if it were live:
     * after 15 s the log says why and the home screen says that no new picture comes. When the
     * video is back, the first frame reaches the screen and the notice goes. The picture comes
     * back on time, not held as early behind a sound that lags (probe run 51443274695: 0.90 to
     * 3.15 s behind when the video came back, over 2 s in 7 of 19 repeats; part of it a wait for a
     * key frame at the start, most of it the API 33 image reporting the position late, below).
     * The camera's first key frame comes late here ([startWithALateKeyFrame]), so that a start
     * that waits for it leaves the sound behind for certain. Asserted is #304's part of N3, the lag
     * at the start. The lag after the return is logged in every run ("live lag: …", and at each
     * station "live lag at …", right before and after each change of the video decoder) and not
     * asserted here. On the API 33 image the lag read from the position is larger in later repeats
     * on the same emulator (big run 51523643807, trial 407). Beside it stand two facts of issue
     * #348: by ear the sound reached the speaker flat 0.74 to 0.92 s after the camera, and the
     * reported position fell 0.41 ms further behind per second of the emulator's uptime (run
     * 51579623294). The drift does not account for the step within one session (307 to 2737 ms in
     * 26 s, at the decoder's return); that step is unexplained, and it was read through the media
     * controller's estimated position, so it may be the estimate's error at a decoder change. The
     * returning picture follows the reported position; on images that report it late the wait for
     * it is longer ([RETURN_LATE_POSITION_MS]), and "lag <= 2 s" becomes the assertion with #309.
     */
    @Test
    fun aDecoderWithoutVideoAtTheReturnNeverHoldsTheSoundAndIsReported() {
        SettingsStore(context).save(QUICK)
        val sinceStart = startWithALateKeyFrame()
        waitUntil("the player plays", UI_MS) { "playback state 3" in DiagnosticLog.text() }
        // Review of PR #304, round 5: the lag right before and after each change of the video
        // decoder, on every image, so that a step at a change shows in the log.
        logLag("before the background (the video decoder switches off there)")
        checkNotNull(scenario).moveToState(Lifecycle.State.CREATED)
        waitUntil("the video decoder stops in the background", BACKGROUND_SEEN_MS) {
            "video decoder switched off" in DiagnosticLog.text()
        }
        logLag("the video decoder switched off")
        val waitsBefore = WaitSpan.begin()
        relay().video = false
        // The video still buffered is skipped meanwhile, so no key frame is left for the new decoder.
        SystemClock.sleep(VIDEO_GONE_MS)
        logLag("the video gone, before the return")

        checkNotNull(scenario).moveToState(Lifecycle.State.RESUMED)
        waitUntil("the decoder is wanted again", UI_MS) { "video decoder wanted again" in DiagnosticLog.text() }
        logLag("the video decoder wanted again")
        waitUntil("the home screen says the picture is old", OLD_MS) { MonitorMode.pictureOld }
        logLag("the picture told as old")
        var log = DiagnosticLog.text()
        assertTrue("the log says why: $log", "$PICTURE_OLD 15 s" in after("video decoder wanted again"))
        assertFalse("no frame came: $log", "first video frame on the screen" in after("video decoder wanted again"))
        waitsBefore.assertVideoNeverHeldTheSound("the player never waited for the video", log)
        assertFalse("no outage, no player error: $log", "-> INTERRUPTED" in log || "player error" in log)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)

        // The returning picture is shown by the player's position: a frame waits until the position
        // reaches it, so the picture takes the next key frame (up to 2 s) and the lag read from the
        // position. On the API 33 image that lag is larger in later repeats on the same emulator,
        // and from about 3 s on a wait of 5 s ran out (trial 407). This is variant A of issue #348
        // (the owner's choice) applied to the one check that follows the reported position: on an
        // image that reports the position late (the argument positionReportedLate, listed in
        // e2e/README.md), and only there, this wait gets [RETURN_LATE_POSITION_MS]. It is not a
        // loosening elsewhere: 5 s stays on every other image, and every other assertion stays.
        // The lag and the time the picture took are logged side by side.
        val returnMs = if (positionReportedLate()) RETURN_LATE_POSITION_MS else UI_MS
        val lagBeforeVideoMs = checkNotNull(liveLag).measureMs()
        relay().video = true
        val videoBackAt = SystemClock.elapsedRealtime()
        try {
            waitUntil("the notice goes with the video", returnMs) { !MonitorMode.pictureOld }
        } finally {
            val took = if (MonitorMode.pictureOld) "not within $returnMs ms" else "${SystemClock.elapsedRealtime() - videoBackAt} ms"
            Log.i(TAG, "the picture's return: live lag before the video came back $lagBeforeVideoMs ms, the notice went after $took")
        }
        log = DiagnosticLog.text()
        assertTrue("the picture moves again: $log", "the picture on the screen moves again" in log)
        waitsBefore.assertVideoNeverHeldTheSound("the player never waited", log)
        assertFalse(MonitorMode.alarm)
        logLag("the picture back (the new decoder shows frames)")
        // N3 after the return is logged here, not asserted. #304's part of N3, the lag right after
        // the first connection, is asserted in startWithALateKeyFrame. Here the test once asserted
        // "lag less the player's waits <= 2 s", on the premise that only a wait of the player adds
        // to the lag. On the image of API 33 the lag read from the position starts at 127 to 323 ms
        // in every session and is larger in later repeats on the same emulator, with the player
        // ready, no wait and no underrun (big run 51523643807: 238, 1881 and 2737 ms in three
        // repeats; trial 407 on two emulators alike: about 0.2-0.4, 1.4-1.9 and 2.4-2.6 s, then
        // the wait for the picture ran out). Beside it (issue #348): by ear the sound reached the
        // speaker flat 0.74 to 0.92 s after the camera, and the reported position fell 0.41 ms
        // further behind per second of the emulator's uptime (run 51579623294). The drift does not
        // account for a step of 307 to 2737 ms within 26 s of one session at the decoder's return;
        // that step is unexplained. All these figures were read through the media controller's
        // estimated position (LiveLag), so a step at a decoder change may be the estimate's error.
        // The lag is logged at each station ("live lag at …"): a step at a change of the video
        // decoder would be a finding of the sound-first start. The plain "lag <= 2 s after the
        // return" is asserted with #309. A green run here does not say that the lag is bounded.
        val behindMs = checkNotNull(liveLag).measureMs()
        val waitsMs = sinceStart.waitsMs().filter { it != Long.MAX_VALUE }
        Log.i(TAG, "live lag: $behindMs ms, waits ${waitsMs.sum()} ms $waitsMs, after the picture came back (not asserted before #309)")
        Log.i(TAG, "probe: live lag after the picture came back: player ${checkNotNull(liveLag).measureRealMs() ?: "none"} ms")
    }

    /**
     * Review of PR #304, round 3: the lag at a station of a test, with what the controller says is
     * buffered (it read 0 in every sample of a session without a picture, so it may say nothing),
     * so that the log shows where the lag grows. Logged only.
     */
    private fun positionReportedLate(): Boolean =
        InstrumentationRegistry.getArguments().getString("positionReportedLate") == "true"

    private fun logLag(station: String) {
        val lag = checkNotNull(liveLag)
        Log.i(TAG, "live lag at $station: ${lag.measureMs()} ms, buffered ${lag.bufferedMs()} ms ahead (controller)")
        Log.i(TAG, "probe: live lag at $station: player ${lag.measureRealMs() ?: "none"} ms")
    }

    /** The log after the last line with [marker], or nothing if there is none. */
    private fun after(marker: String): String = DiagnosticLog.text().substringAfterLast(marker, missingDelimiterValue = "")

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
            val waitsBefore = WaitSpan.begin()

            MonitorService.videoHoldsPlayerForTests = true
            try {
                waitUntil("the picture is off for the run", UI_MS) {
                    "picture in the notification off for this run: the player waited for the video" in DiagnosticLog.text()
                }
            } finally {
                MonitorService.videoHoldsPlayerForTests = false
            }
            // The first wait for the video, and no other. Any other wait must be under 1 s and have
            // the audio renderer alone named as its cause (the emulator's audio stall). That
            // tolerance rests on a decision for PR #287 (see e2e/README.md), not on N8.
            val log = DiagnosticLog.text()
            val renderers = waitsBefore.renderersBeforeWaits(log)
            val waitsMs = waitsBefore.waitsMs(log)
            assertEquals("off at the first wait for the video, waits after $renderers: $log", 1, renderers.count { "video" in it })
            val others = waitsMs.zip(renderers).filter { (_, named) -> "video" !in named }
            assertTrue(
                "every other wait is the audio renderer's alone and under 1 s: ${waitsMs.zip(renderers)}: $log",
                others.all { (ms, named) -> named == setOf("audio") && ms < VideoStallWatch.SHORTEST_BUFFERING.inWholeMilliseconds },
            )
            waitUntil("the picture goes", UI_MS) { card.artwork == null }
            waitUntil("the video decoder stops", UI_MS) { "video decoder switched off" in DiagnosticLog.text() }
            waitUntil("the sound is back", RECONNECT_MS) {
                MonitorMode.state == WatchdogState.CONNECTED && "playback state 3" in DiagnosticLog.text().substringAfter("off for this run")
            }
        }
    }

    /**
     * A wait for the network, with no data from the camera for a moment, is not the picture's: it
     * stays on. The relay withholds picture and sound until the player waits for them, and a
     * moment longer, all within the detection time, so that it is a wait and no outage.
     *
     * The test makes the wait itself. With a fixed gap of 2 s the player waited in some runs only:
     * on the image of Android 17 (37.2) the sound ran dry about 2.1 s into the gap and the player
     * stayed READY, and the test skipped in 2 of 3 runs (big run 51234775766). The detection time
     * is raised for this test so that a gap long enough for any runner still ends before it.
     */
    @Test
    fun aWaitForTheNetworkKeepsThePicture() {
        relay?.close()
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, filtering = true)
        MonitorService.pictureIntervalForTestsMs = 60_000
        SettingsStore(context).save(QUICK.copy(notificationPicture = true, detectionTimeSeconds = NETWORK_DETECTION_S))
        startConnected()
        DiagnosticLog.verbose = true
        MediaCard(instrumentation).use { card ->
            closeTheApp()
            waitUntil("a picture on the card", PICTURE_MS) { card.artwork != null }
            val waitsBefore = waits()

            relay().media = false
            val gapFrom = SystemClock.elapsedRealtime()
            try {
                waitUntil("the player waits for the network", NETWORK_GAP_MAX_MS) { waits() > waitsBefore }
                SystemClock.sleep(NETWORK_WAIT_HELD_MS)
            } finally {
                relay().media = true
            }
            val gapMs = SystemClock.elapsedRealtime() - gapFrom
            // The wait ended: the player plays again after its last wait. The state of the watchdog
            // alone says nothing here, as it stays CONNECTED through a wait of this length.
            waitUntil("the player plays again", UI_MS) {
                PLAYS in DiagnosticLog.text().substringAfterLast(WAITS, missingDelimiterValue = "")
            }
            SystemClock.sleep(CHECK_SETTLE_MS)

            val log = DiagnosticLog.text()
            assertFalse("a wait for the network, no outage (no data for $gapMs ms): $log", "-> INTERRUPTED" in log)
            assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
            assertFalse("the picture stays on: $log", PICTURE_OFF in log)
            assertNotNull("the picture is still on the card: $log", card.artwork)
        }
    }

    /**
     * The player's returns to buffering in the detailed log: the lines of the change of state only.
     * The line of the data rate every few seconds names the state as well ("receiving 473 kbit/s,
     * playback state 2"); counted too, it made a wait of its own (run 49714567030).
     */
    private fun waits(): Int = playerWaits(DiagnosticLog.text())

    /** GatedVideoRenderer's lines that the video was not ready, so far. */
    private fun notReadyLines(): Int = DiagnosticLog.text().split(VIDEO_NOT_READY).size - 1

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
                "$OFF_FOR_NOW: no video" in DiagnosticLog.text()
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

    /**
     * Issue #280: starts on a camera whose first key frame comes [LATE_START_KEY_FRAME_MS] after the
     * connection, its sound and the frames between key frames from the start. Until then the player
     * waited for that key frame before it played anything, and past the detection time of 3 s the
     * start was told as an outage (big run 51456837247, API 33, this class: "first sound after
     * 1849 ms, plays after 3886 ms", "CONNECTING -> INTERRUPTED"), and the sound stayed that far
     * behind the camera for the whole session (probe 51443274695). Now:
     * - the sound plays soon after it is ready, and the start is no outage;
     * - right after the first connection the sound is at most [START_LAG_MS] behind the camera
     *   (#304's part of N3; with #304 about 0.3 to 0.5 s, from the first packet to playing; without
     *   it 4 s or more, the wait for the key frame);
     * - the picture joins with its key frame, its times aligned with the sound's, and the player
     *   never waits 1 s or more meanwhile (N8).
     * Leaves the detailed log on and the lag's measure open ([liveLag]); returns the span of the
     * player's waits from the first connection.
     */
    private fun startWithALateKeyFrame(): WaitSpan {
        relay?.close()
        val camera = Uri.parse(cameraUrl)
        relay = TcpRelay(checkNotNull(camera.host), camera.port.takeIf { it > 0 } ?: RTSP_PORT, filtering = true)
            .apply { keyFrameDelayMs = LATE_START_KEY_FRAME_MS }
        startConnected()
        DiagnosticLog.verbose = true
        val waits = WaitSpan.begin()
        waitUntil("the start says when it played", UI_MS) { "start plays: " in DiagnosticLog.text() }
        val log = DiagnosticLog.text()
        SessionTimes.assertPlayedSoonAfterSound(log, "start")
        assertFalse("the start is no outage: $log", "-> INTERRUPTED" in log)
        val lag = LiveLag(relay()).also { liveLag = it }
        val startLagMs = lag.measureMs()
        Log.i(TAG, "live lag after the first connection: $startLagMs ms")
        // The probe: the same measure from the player's own position, logged only.
        Log.i(TAG, "probe: live lag after the first connection: player ${lag.measureRealMs() ?: "none"} ms")
        assertTrue(
            "the sound is at most $START_LAG_MS ms behind the camera right after the first connection: $startLagMs ms; $log",
            startLagMs <= START_LAG_MS,
        )
        waitUntil("the picture joins with the late key frame", LATE_START_KEY_FRAME_MS + UI_MS) {
            "first video frame on the screen" in DiagnosticLog.text()
        }
        waits.assertNoLongWait("no wait of the player while the picture joins")
        return waits
    }

    /** The app goes away for real, so that its screen no longer holds the frames. */
    private fun closeTheApp() {
        checkNotNull(scenario).moveToState(Lifecycle.State.DESTROYED)
    }

    /** The picture on the card, decoded; null without one. */
    private fun MediaCard.picture(): Bitmap? = artwork?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    /** Width and height of the picture on the card, without decoding its pixels; null without one. */
    private fun MediaCard.size(): Pair<Int, Int>? = artwork?.let { bytes ->
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        (options.outWidth to options.outHeight).takeIf { it.first > 0 && it.second > 0 }
    }

    /**
     * Issue #241: [section] shows [whole] from ([left], [top]) at the same scale. Compared is a grid
     * of the section's upper part, above the counter of the test picture, which moves between the
     * two pictures; the sliding line lies lower still. Every other place within the picture whose
     * own grid differs clearly from that of the right place (in [whole] itself, so no time lies in
     * between) must match the section worse. Among them are places a little and far to the sides,
     * above and below, the mirrored ones and the one of a wrong sign of the middle.
     */
    private fun assertSectionAt(section: Bitmap, whole: Bitmap, left: Int, top: Int) {
        val ownCells = cells(section, 0, 0)
        val rightCells = cells(whole, left, top)
        val atRight = cellDistance(ownCells, rightCells)
        val report = StringBuilder("right place ($left, $top): $atRight")
        var vertical = 0
        var horizontal = 0
        for (dx in SHIFTS_X) for (dy in SHIFTS_Y) {
            if (dx == 0 && dy == 0) continue
            val x = left + dx
            val y = top + dy
            if (x < 0 || y < 0 || x + GRID_WIDTH > whole.width || y + GRID_HEIGHT > whole.height) continue
            val candidate = cells(whole, x, y)
            // A place that looks the same as the right one in the whole picture cannot be told apart.
            if (cellDistance(rightCells, candidate) < DIFFERENT_PLACE) continue
            val there = cellDistance(ownCells, candidate)
            report.append("; ($x, $y): $there")
            if (dy != 0) vertical++
            if (dx != 0) horizontal++
            assertTrue("the section is from ($left, $top), not ($x, $y): $report", atRight < there)
        }
        assertTrue("places above and below could be told apart: $report", vertical > 0)
        assertTrue("places to the sides could be told apart: $report", horizontal > 0)
    }

    /** Mean red, green and blue of each cell of the grid with its top left at ([left], [top]). */
    private fun cells(bitmap: Bitmap, left: Int, top: Int): List<DoubleArray> =
        (0 until GRID_HEIGHT / CELL).flatMap { row ->
            (0 until GRID_WIDTH / CELL).map { column ->
                meanColour(bitmap, left + column * CELL, top + row * CELL, CELL, CELL)
            }
        }

    /** The mean squared difference of two grids, per cell. */
    private fun cellDistance(a: List<DoubleArray>, b: List<DoubleArray>): Double = a.indices.sumOf { distance(a[it], b[it]) } / a.size

    /** The mean red, green and blue of a part of [bitmap], from every fourth pixel. */
    private fun meanColour(bitmap: Bitmap, left: Int, top: Int, width: Int, height: Int): DoubleArray {
        val sum = DoubleArray(3)
        var count = 0
        for (y in top until top + height step SAMPLE_STEP) {
            for (x in left until left + width step SAMPLE_STEP) {
                val pixel = bitmap.getPixel(x, y)
                sum[0] += (pixel shr 16) and 0xFF
                sum[1] += (pixel shr 8) and 0xFF
                sum[2] += pixel and 0xFF
                count++
            }
        }
        return DoubleArray(3) { sum[it] / count }
    }

    private fun distance(a: DoubleArray, b: DoubleArray): Double = a.indices.sumOf { (a[it] - b[it]) * (a[it] - b[it]) }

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
        const val TAG = "NotificationPictureE2eTest"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val RTSP_PORT = 554

        /**
         * A short detection time; the default grace period, so that a return needs no hurry. Without
         * the small window (F8a, on by default since issue #267): leaving here is leaving as before.
         */
        val QUICK = AppSettings(detectionTimeSeconds = 3, maxReconnectDelaySeconds = 5, pictureInPicture = false)
        const val DETECTION_MS = 3_000L
        const val BACKGROUND_DELAY_MS = 500L
        const val INTERVAL_MS = 2_000L
        const val MAX_WIDTH = 640
        const val NOTIFICATION_ONGOING = 1

        /**
         * Issue #241: the test camera's frame, a section at twice the size off the middle on both
         * axes and at no edge, and what that cuts: 320 x 180 from (20, 30) (see ZoomSectionTest).
         */
        const val FRAME_WIDTH = 640
        const val FRAME_HEIGHT = 360
        val ZOOMED = ZoomSection(scale = 2f, centerX = 0.28125f, centerY = 1f / 3f)
        val SECTION_SIZE = 320 to 180
        const val SECTION_LEFT = 20
        const val SECTION_TOP = 30

        /**
         * The grid compared: the section's full width and its upper 96 rows, which lie above the
         * counter of ffmpeg's test picture (it begins at row 128 of the frame), in cells of 16 pixels.
         */
        const val GRID_WIDTH = 320
        const val GRID_HEIGHT = 96
        const val CELL = 16
        val SHIFTS_X = listOf(-20, 0, 16, 32, 64, 160, 280)
        val SHIFTS_Y = listOf(-30, 0, 16, 32, 64, 120, 200)

        /** Places of a picture whose grids differ less than this (squared, per cell) look the same. */
        const val DIFFERENT_PLACE = 300.0

        /** The tests start the service without a stored camera. */
        const val TEST_CAMERA = ""
        const val SAMPLE_STEP = 4

        /** The change to the background, a tick, at most five seconds for a frame, and a slow runner. */
        const val PICTURE_MS = 20_000L

        /** Far longer than the playback thread waits for a decoder (OffThreadSetup.QUICK_WAIT_MS). */
        const val SLOW_SETUP_MS = 500L

        /**
         * Issue #217: a release and a set-up each within their own wait (150 and 100 ms), with room
         * for a slow runner, and together well beyond the budget (150 ms).
         */
        const val RETURN_RELEASE_MS = 120L
        const val RETURN_SETUP_MS = 90L

        /** How far the start of a wait and the start of the work it waits for lie apart. */
        const val CLOCK_SLACK_MS = 20L
        const val UI_MS = 5_000L

        /**
         * The wait for the returning picture on an image that reports the position late (e2e/
         * README.md): [UI_MS] and 5 s more. The largest lag read from the position when the video
         * came back was 3.15 s (probe run 51443274695, API 33); with the next key frame (up to
         * 2 s) that is 5.15 s, so 10 s leave about twice that. The repeats where 5 s ran out
         * (trial 407) were at about 2.4 to 2.6 s before the return.
         */
        const val RETURN_LATE_POSITION_MS = 10_000L
        const val LOCKED_WATCH_MS = 3 * INTERVAL_MS
        const val OFF_WATCH_MS = 3 * INTERVAL_MS
        const val BACKGROUND_SEEN_MS = 15_000L

        /** Long enough for the player to see it in front. */
        const val SHORT_HOLD_MS = 1_000L

        /** Longer than the second after which a wait is looked at again, shorter than the detection time of 3 s. */
        const val LONG_HOLD_MS = 2_500L
        const val CHECK_SETTLE_MS = 1_500L

        /**
         * aWaitForTheNetworkKeepsThePicture: the detection time of that test, the longest the
         * camera's data is withheld until the player waits (well within it, for a slow runner), and
         * how long the wait is then kept up.
         */
        const val NETWORK_DETECTION_S = 10
        const val NETWORK_GAP_MAX_MS = 7_000L
        const val NETWORK_WAIT_HELD_MS = 500L

        /** The service's lines of the player's state: a wait, and playing (not the data rate's lines). */
        const val WAITS = "Monitor: playback state 2"
        const val PLAYS = "Monitor: playback state 3"

        /** The 30 s without video, the change to the background, and a slow runner. */
        const val NO_VIDEO_MS = 50_000L

        /** The decoder's stall limit of 20 s, and a slow runner. */
        const val STALL_MS = 40_000L

        /** More than Media3's joining time of 5 s for the first frame on a new output. */
        const val PAST_JOINING_MS = 7_000L

        /**
         * After a return: key frames of the test camera (one every 2 s), the late frames after the
         * first one, and well past any grace of a few seconds that would only put a wait off.
         */
        const val RETURN_WATCH_MS = 10_000L

        /** GatedVideoRenderer's line when Media3 would have let the video hold the player. */
        const val VIDEO_NOT_READY = "video not ready ("

        /**
         * GatedVideoRenderer writes that line at most every 5 s (NOT_READY_LOG_INTERVAL_MS), and a
         * slow runner.
         */
        const val NOT_READY_SEEN_MS = 8_000L

        /** Long enough for the video still buffered to be skipped in the background. */
        const val VIDEO_GONE_MS = 2_000L

        /** GatedVideoRenderer.PICTURE_OLD_AFTER_MS (15 s) after the return, and a slow runner. */
        const val OLD_MS = 30_000L

        /** Longer than GatedVideoRenderer.PICTURE_OLD_AFTER_MS (15 s), after which a picture on the screen is old. */
        const val PAST_OLD_MS = 20_000L
        const val PICTURE_OLD = "no new picture on the screen for"
        const val PICTURE_OFF = "picture in the notification off"
        const val OFF_FOR_NOW = "$PICTURE_OFF until the app goes to the background again"
        const val TO_BACKGROUND = "mode change, reconnecting to background stream"
        const val TO_MAIN = "mode change, reconnecting to main stream"

        /** Where a session of the platform may carry its picture. */
        val ART_KEYS = listOf(
            MediaMetadata.METADATA_KEY_ART,
            MediaMetadata.METADATA_KEY_ALBUM_ART,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON,
        )
        const val RECONNECT_MS = 60_000L

        /** A camera whose first key frame comes this long after the connection (review of PR 181). */
        const val LATE_KEY_FRAME_MS = 8_000L

        /** Past the detection time of [QUICK] from the connection, and the test camera's 2 s between key frames after it. */
        const val LATE_START_KEY_FRAME_MS = 4_000L

        /** #304's part of N3 at the start: about 0.3 to 0.5 s with it, 4 s or more without it. */
        const val START_LAG_MS = 1_000L

        const val SLOW_MARGIN_MS = 15_000L
        const val POLL_MS = 100L
        const val LOG_TAIL = 3_000
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
