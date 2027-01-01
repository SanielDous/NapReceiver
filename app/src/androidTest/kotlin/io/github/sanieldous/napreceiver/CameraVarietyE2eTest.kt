package io.github.sanieldous.napreceiver

import android.os.SystemClock
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Block 5 of the big run, "camera variety" (issue #264): the pictures and tracks of the cameras of
 * a real household, on the user's way through the real app. Each camera is a path of
 * e2e/mediamtx.yml ("variety-...", started when asked for), led through a [TrackRelay].
 *
 * For each: the check of the setup gives the verdict the spec names (F1, "Prüfen"); a camera with
 * sound is saved; monitoring connects, the test tone arrives, the picture comes in the size and at
 * the rate the camera sends (F5), and stays for 10 s without an outage and with sound all the time
 * (F19, N8, "Der Ton geht vor" of F11a); then the camera is switched off: the outage within the
 * detection time and the alarm after the grace period (scenario 5, F17, F20).
 *
 * - Picture and sound: 2K (2560x1440, as `stream1` of the Tapo C110 of section 3) at 15 fps; Full
 *   HD at 25 fps with about 6 Mbit/s; an odd size (718x404) at 10 fps; an upright picture
 *   (360x640) at 30 fps; a small picture at 5 fps with a key frame every 4 s.
 * - Sound without a picture: "Save anyway", and monitoring works without a picture (F1, f3); the
 *   place of the picture says that the camera sends none (F8, issue #323).
 * - Picture without sound: no saving, not even unchecked ("Ohne Ton lässt sich die Kamera nicht
 *   speichern", F1); its monitoring is scenario 16 (MonitoringScenariosE2eTest).
 *
 * Every camera with sound starts on its sound, without waiting for its picture (F5, issue #280):
 * it plays soon after its sound is ready and connects within the detection time.
 *
 * Without `cameraVariety=all` only the 2K camera and the one with a key frame every 4 s run (the
 * pull request's sample).
 */
@RunWith(Parameterized::class)
class CameraVarietyE2eTest(private val camera: Kind) {

    /** One camera: its path on the test camera, its picture (null: none) and whether it has sound. */
    data class Kind(
        val name: String,
        val path: String,
        val picture: Picture?,
        val sound: Boolean = true,
        /** The path starts its sender only when asked for (runOnDemand). */
        val onDemand: Boolean = true,
    ) {
        override fun toString() = name
    }

    /** A picture of [width] x [height] at [fps], with at least [minMbit] Mbit/s at the relay. */
    data class Picture(val width: Int, val height: Int, val fps: Int, val minMbit: Double = 0.0)

    @get:Rule
    val compose = createEmptyComposeRule()

    private val flow = VarietyFlow(compose, camera.name)

    @Before
    fun setUp() {
        flow.prepare(VarietyFlow.SHORT)
    }

    @After
    fun tearDown() {
        flow.finish()
    }

    @Test
    fun setUpMonitorAndLose() {
        val url = flow.cameraUrl(camera.path)
        if (camera.onDemand) CameraWake.wake(url)
        val relay = flow.openRelay()
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(url))
        flow.open()
        flow.enterCamera(NAME, RtspUrl.redacted(relay.route(url)), user, password)

        when {
            !camera.sound -> {
                noSaveWithoutSound()
                return
            }
            camera.picture == null -> {
                // F1, f3: sound without a picture can be saved; the page says that the picture is missing.
                flow.waitForTag("camera_check_no_picture", CHECK_WAIT_MS)
                compose.onNodeWithTag("camera_save").assertTextEquals(flow.context.getString(R.string.action_save_anyway))
            }
            else -> flow.waitForTag("camera_check_passed", CHECK_WAIT_MS)
        }
        flow.save()
        assertEquals("the camera is saved", NAME, CameraStore(flow.context).all().single().settings.name)

        flow.startMonitoring()
        assertStartedOnItsSound()
        val tracks = flow.tracks()
        assertTrue("${camera.name}: the camera's sound plays: $tracks", Regex("""audio/\S+ selected=true""") in tracks)
        flow.assertToneArrives()
        val picture = camera.picture
        if (picture == null) {
            assertFalse("${camera.name}: no picture track: $tracks", "video/" in tracks)
            // F8, issue #323: while connected, the place of the picture says that this camera sends
            // none and that its sound plays.
            assertTrue("${camera.name}: no picture track is told", MonitorMode.noPictureTrack)
            flow.waitForNoPictureWords(1)
            assertSaysNoPicture()
        } else {
            assertTrue("${camera.name}: the camera's picture plays: $tracks", "video/avc selected=true" in tracks)
            flow.waitForPictureOnScreen()
            assertPicture(picture)
            assertFalse("${camera.name}: a picture track is there", MonitorMode.noPictureTrack)
            flow.waitForNoPictureWords(0)
        }
        flow.assertStaysConnected(STAY_MS)
        // Still so after the stay: neither words over a live picture, nor a dark place without them.
        flow.waitForNoPictureWords(if (picture == null) 1 else 0)
        if (picture == null) assertSaysNoPicture() else assertFalse("${camera.name}: still a picture track after the stay", MonitorMode.noPictureTrack)
        flow.assertLossRaisesAlarm(VarietyFlow.GRACE_MS)
        flow.note("passed; picture ${camera.picture}, ${relay.videoFrames.get()} frames, ${relay.videoPackets.get()} picture packets")
    }

    /** F8, issue #323: connected, and the place of the picture says that the camera sends none. */
    private fun assertSaysNoPicture() {
        assertEquals("${camera.name}: connected", WatchdogState.CONNECTED, MonitorMode.state)
        assertEquals("${camera.name}: the place of the picture says that the camera sends none", 1, flow.noPictureWords())
    }

    /**
     * F1: "Ohne Ton lässt sich die Kamera nicht speichern"; the check names the missing sound track,
     * and neither "Save" nor "Save unchecked" is offered ("das gilt nicht ohne Ton").
     */
    private fun noSaveWithoutSound() {
        flow.waitForTag("camera_check_no_sound", CHECK_WAIT_MS)
        compose.onNodeWithTag("camera_check_no_sound")
            .assertTextEquals(flow.context.getString(R.string.camera_check_no_audio_track_title))
        // The page has come to rest: nothing to save appears later either.
        SystemClock.sleep(SETTLE_MS)
        for (tag in listOf("camera_save", "camera_save_unchecked", "camera_save_without_background")) {
            assertEquals("${camera.name}: no $tag without sound", 0, flow.count(tag))
        }
        assertTrue("nothing is saved", CameraStore(flow.context).all().isEmpty())
        assertTrue("the camera did describe its picture: ${flow.relay().encodings}", "VIDEO H264" in flow.relay().encodings)
        assertTrue("and no sound: ${flow.relay().encodings}", flow.relay().encodings.none { it.startsWith("AUDIO") })
    }

    /**
     * F5, issue #280: the start plays its sound without waiting for the picture and connects soon
     * after its first sound; the picture joins when its key frame comes. Until then the camera with
     * a key frame every 4 s waited for it: big run 51456837247 on API 33 and 37.2, "first sound
     * after 739 ms, plays after 3040 ms", the start told as an outage, connected after 7 s. How long
     * the key frame takes depends on where in its 4 s the start falls, so that camera failed this
     * most of the time, not every time.
     *
     * Measured from the first sound, which is what #304 decides: how soon the camera's first sound
     * comes is the runner's and the camera's (up to 1.85 s seen on API 33). A first sound that comes
     * so late that the start may rightly be told as an outage (F22a, a slow first sound) skips only
     * the check for "no outage", and the note says so with the numbers.
     */
    private fun assertStartedOnItsSound() {
        flow.waitUntil("the start says when it played", VarietyFlow.UI_MS) {
            DiagnosticLog.text().let { "start plays: " in it && "first connection: " in it }
        }
        val log = DiagnosticLog.text()
        // Both counted from the start of monitoring: the watchdog's tick that first saw sound, and "connected".
        val connection = FIRST_CONNECTION.find(log)
        val soundTickMs = connection?.groupValues?.get(1)?.toLongOrNull()
        val connectedMs = connection?.groupValues?.get(2)?.toLongOrNull()
        // Counted from the beginning of the session, a few hundred ms after the start of monitoring.
        val firstSoundMs = FIRST_SOUND.find(log)?.groupValues?.get(1)?.toLong()
        val inTime = firstSoundMs != null &&
            firstSoundMs + SESSION_BEGIN_SLACK_MS + SessionTimes.PLAYS_AFTER_SOUND_READY_MS < VarietyFlow.DETECTION_MS
        flow.note(
            "${log.lines().lastOrNull { "start plays: " in it }}; first connection after $connectedMs ms" +
                if (inTime) "" else "; the first sound came too late to rule out an outage at the start, which is not checked",
        )
        SessionTimes.assertPlayedSoonAfterSound(log, "start")
        assertTrue(
            "${camera.name}: connected within $CONNECTED_AFTER_SOUND_MS ms of the tick that saw the first sound: " +
                "tick after $soundTickMs ms, connected after $connectedMs ms\n$log",
            connectedMs != null && soundTickMs != null && connectedMs - soundTickMs <= CONNECTED_AFTER_SOUND_MS,
        )
        if (inTime) assertFalse("${camera.name}: the start is no outage\n$log", "-> INTERRUPTED" in log)
    }

    /** The player plays the camera's size, and the camera sends at its rate (counted in the relay). */
    private fun assertPicture(picture: Picture) {
        flow.assertPlayerSize("${picture.width}x${picture.height}")
        val frames = flow.relay().videoFrames.get()
        val bytes = flow.relay().videoBytes.get()
        val from = SystemClock.elapsedRealtime()
        SystemClock.sleep(RATE_MS)
        val ms = SystemClock.elapsedRealtime() - from
        val fps = (flow.relay().videoFrames.get() - frames) * 1000.0 / ms
        val mbit = (flow.relay().videoBytes.get() - bytes) * 8.0 / 1000.0 / ms
        flow.note("picture ${picture.width}x${picture.height}, ${"%.1f".format(fps)} fps and ${"%.2f".format(mbit)} Mbit/s at the relay")
        assertTrue("${camera.name}: the camera sends at least ${picture.minMbit} Mbit/s: ${"%.2f".format(mbit)}", mbit >= picture.minMbit)
        assertTrue(
            "${camera.name}: the camera sends about ${picture.fps} fps: ${"%.1f".format(fps)}",
            abs(fps - picture.fps) <= maxOf(2.0, picture.fps * RATE_TOLERANCE),
        )
        assertTrue("${camera.name}: no outage while the picture plays\n${DiagnosticLog.text()}", "-> INTERRUPTED" !in DiagnosticLog.text())
        assertFalse(MonitorMode.alarm)
    }

    companion object {
        private const val NAME = "Variety camera"
        private const val CHECK_WAIT_MS = 60_000L
        private const val STAY_MS = 10_000L
        private const val RATE_MS = 6_000L
        private const val RATE_TOLERANCE = 0.25
        private const val SETTLE_MS = 3_000L

        private val FIRST_CONNECTION = Regex("""first connection: (?:first sound at a tick after (\d+) ms, )?connected after (\d+) ms""")
        private val FIRST_SOUND = Regex("""start plays: first sound after (\d+) ms""")

        /**
         * From the watchdog's tick that saw the first sound to "connected": the player plays at most
         * 250 ms after its sound is ready, with room for a slow runner. Before #304: 5 s (7047 ms
         * against 2026 ms in the big run 51456837247).
         */
        private const val CONNECTED_AFTER_SOUND_MS = 1_000L

        /** The session begins this much after the start of monitoring at most (about 400 ms seen). */
        private const val SESSION_BEGIN_SLACK_MS = 500L

        private val SAMPLE = Kind("2K 2560x1440 15 fps G.711", "variety-2k", Picture(2560, 1440, 15))

        /** Issue #280: the start that waited longest for its picture. */
        private val SLOW = Kind("small 320x240 5 fps key frame every 4 s G.711", "variety-slow", Picture(320, 240, 5))

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cameras(): List<Kind> = if (!VarietyFlow.fullSet) {
            listOf(SAMPLE, SLOW)
        } else {
            listOf(
                SAMPLE,
                Kind("Full HD 1920x1080 25 fps 6 Mbit per s AAC", "variety-1080p-busy", Picture(1920, 1080, 25, minMbit = 4.0)),
                Kind("odd size 718x404 10 fps G.711 mu-law", "variety-odd", Picture(718, 404, 10)),
                Kind("upright 360x640 30 fps G.711", "variety-upright", Picture(360, 640, 30)),
                SLOW,
                Kind("sound only AAC", "aac", picture = null, onDemand = false),
                Kind("picture only without a sound track", "silent", Picture(1280, 720, 15), sound = false, onDemand = false),
            )
        }
    }
}
