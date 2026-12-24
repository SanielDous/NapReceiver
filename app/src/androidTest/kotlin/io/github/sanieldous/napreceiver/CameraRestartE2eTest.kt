package io.github.sanieldous.napreceiver

import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Block 5 of the big run, "camera variety" (issue #264): a camera that restarts during monitoring
 * and comes back with another session description, as after a firmware update or a change in the
 * maker's app. The [TrackRelay] drops the connection (the restart) and leads the app's requests,
 * which still name the camera's address, to another path of the test camera ([TrackRelay.servedPath]).
 *
 * - [Story.OTHER_DESCRIPTION]: from H.264 (payload type 96, 640x360) and G.711 A-law (static
 *   payload type 8) to AAC first (96, 32 kHz) and H.264 (97, 1280x720, other
 *   sprop-parameter-sets), then to H.264 (96 again) and AAC (97, 16 kHz). Scenario 6 and F16: each time the app connects again by
 *   itself within the grace period, without an alarm, with the tone and the picture of the new
 *   description.
 * - [Story.SOUND_REMOVED_AND_BACK]: the camera comes back without a sound track (the microphone
 *   switched off in the maker's app), then with it again. F22b: the outage stays, with the cause of
 *   a stream without a sound track ("ein Stream ohne Audiospur, der seine eigene Ursache behält"),
 *   the alarm comes after the grace period, and only the sound ends it (scenario 11a, F19).
 *
 * - [Story.PICTURE_COMES_LATER]: the camera first sends sound only, then comes back with a
 *   picture. F8, issue #323: while connected without a picture track the place of the picture says
 *   that the camera sends none; the session with a picture track takes the words away, and its
 *   picture stands there.
 *
 * Without `cameraVariety=all` only [Story.OTHER_DESCRIPTION] and [Story.PICTURE_COMES_LATER] run
 * (the pull request's sample).
 */
@RunWith(Parameterized::class)
class CameraRestartE2eTest(private val story: Story) {

    enum class Story { OTHER_DESCRIPTION, SOUND_REMOVED_AND_BACK, PICTURE_COMES_LATER }

    @get:Rule
    val compose = createEmptyComposeRule()

    private val flow = VarietyFlow(compose, story.name)

    @After
    fun tearDown() {
        flow.finish()
    }

    @Test
    fun theCameraRestartsWithAnotherDescription() {
        when (story) {
            Story.OTHER_DESCRIPTION -> otherDescription()
            Story.SOUND_REMOVED_AND_BACK -> soundRemovedAndBack()
            Story.PICTURE_COMES_LATER -> pictureComesLater()
        }
    }

    private fun pictureComesLater() {
        // A grace period far longer than a restart: an alarm here would be a false one.
        flow.prepare(VarietyFlow.SHORT.copy(gracePeriodSeconds = LONG_GRACE_S))
        start(SOUND_ONLY)
        val first = description()
        assertFalse("sound only: $first", "m=video" in first)
        flow.assertToneArrives()
        assertTrue("no picture track is told", MonitorMode.noPictureTrack)
        flow.waitForNoPictureWords(1)

        restartAs(G711)
        assertTrue("now with a picture: ${description()}", "m=video" in description())
        backWithoutAlarm()
        playsWithPicture("640x360")
        assertFalse("a picture track is told", MonitorMode.noPictureTrack)
        flow.waitForNoPictureWords(0)
        assertEquals("the words stay away while the picture plays", 0, flow.noPictureWords())
    }

    private fun otherDescription() {
        // A grace period far longer than a restart: an alarm here would be a false one.
        flow.prepare(VarietyFlow.SHORT.copy(gracePeriodSeconds = LONG_GRACE_S))
        start(G711)
        val first = description()
        assertTrue("G.711 A-law with its static payload type: $first", Regex("""m=audio \d+ RTP/AVP 8\b""") in first)
        assertTrue("H.264 with payload type 96: $first", "a=rtpmap:96 H264/90000" in first)
        playsWithPicture("640x360")

        // Its sender runs from now on, so that the restart does not wait for ffmpeg.
        CameraWake.wake(flow.cameraUrl(SWAPPED))
        restartAs(SWAPPED)
        val second = description()
        assertTrue("sound first: $second", second.indexOf("m=audio") in 0 until second.indexOf("m=video"))
        assertTrue("AAC with payload type 96: $second", Regex("""a=rtpmap:96 MPEG4-GENERIC/32000""", RegexOption.IGNORE_CASE) in second)
        assertTrue("H.264 with payload type 97: $second", "a=rtpmap:97 H264/90000" in second)
        assertNotEquals("other sprop-parameter-sets", spropOf(first), spropOf(second))
        backWithoutAlarm()
        playsWithPicture("1280x720")

        CameraWake.wake(flow.cameraUrl(AAC))
        restartAs(AAC)
        val third = description()
        assertTrue("picture first: $third", third.indexOf("m=video") in 0 until third.indexOf("m=audio"))
        assertTrue("H.264 with payload type 96: $third", "a=rtpmap:96 H264/90000" in third)
        assertTrue("AAC with payload type 97: $third", Regex("""a=rtpmap:97 MPEG4-GENERIC/16000""", RegexOption.IGNORE_CASE) in third)
        backWithoutAlarm()
        playsWithPicture("640x360")
    }

    private fun soundRemovedAndBack() {
        flow.prepare(VarietyFlow.SHORT)
        start(G711)
        flow.assertToneArrives()

        val cutAt = restartAs(PICTURE_ONLY, waitForConnected = false)
        val noTrack = flow.context.getString(R.string.cause_no_audio_track)
        flow.waitUntil("the cause is the missing sound track", VarietyFlow.DETECTION_MS + VarietyFlow.TICKS_MS + VarietyFlow.UI_MS) {
            MonitorMode.causeText == noTrack
        }
        flow.waitUntil("the alarm", VarietyFlow.GRACE_MS + VarietyFlow.DETECTION_MS + VarietyFlow.TICKS_MS) {
            MonitorMode.state == WatchdogState.ALARM
        }
        val waited = SystemClock.elapsedRealtime() - cutAt
        assertTrue("the alarm waited for the grace period: $waited ms", waited >= VarietyFlow.GRACE_MS - VarietyFlow.ALARM_SLACK_MS)
        flow.waitUntil("the alarm sounds", VarietyFlow.UI_MS) { MonitorMode.alarmSounding }
        assertTrue("the alarm says why: ${MonitorMode.watchdogText}", noTrack in MonitorMode.watchdogText)
        val without = description()
        assertTrue("the camera came back with a picture: $without", "m=video" in without)
        assertFalse("and without a sound track: $without", "m=audio" in without)
        val log = DiagnosticLog.text()
        assertFalse("never connected without sound: $log", "-> CONNECTED" in log)

        restartAs(G711, waitForConnected = false)
        flow.waitUntil("back with the sound", VarietyFlow.RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertTrue("the sound track is back: ${description()}", "m=audio" in description())
        flow.assertToneArrives()
        flow.waitUntil("no alarm sounds", VarietyFlow.UI_MS) { !MonitorMode.alarmSounding }
    }

    /**
     * Monitoring of the camera at [path], through the relay, with the app on the screen: a stored
     * camera, started with the start button as a parent does. (Started by an intent without a
     * stored camera, the first picture never reached the screen in CI runs 51331256965 and
     * 51336385196, while the sound played; see the pull request.)
     */
    private fun start(path: String) {
        val relay = flow.openRelay()
        val routed = Uri.parse(relay.route(flow.cameraUrl(path)))
        val (user, password) = routed.userInfo.orEmpty().split(":", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val cameras = CameraStore(flow.context)
        val camera = Camera(
            id = "camera-restart-test",
            settings = CameraSettings(name = "Restart camera", mainUrl = "rtsp://${routed.host}:${routed.port}${routed.path}"),
            credentials = Credentials(user, password),
        )
        cameras.save(camera)
        cameras.selectedId = camera.id
        flow.open()
        flow.startMonitoring()
    }

    /**
     * The camera restarts: its connection drops, and it answers again a moment later with the
     * stream of [path]. Returns the time of the drop.
     */
    private fun restartAs(path: String, waitForConnected: Boolean = true): Long {
        val relay = flow.relay()
        val described = relay.descriptions.size
        DiagnosticLog.clear()
        val cutAt = SystemClock.elapsedRealtime()
        relay.cut()
        relay.servedPath = path
        flow.waitUntil("the restart is seen", VarietyFlow.DETECTION_MS + VarietyFlow.TICKS_MS) {
            MonitorMode.state == WatchdogState.INTERRUPTED || MonitorMode.state == WatchdogState.ALARM
        }
        SystemClock.sleep(RESTART_MS)
        relay.pass()
        flow.waitUntil("the camera describes its new stream", VarietyFlow.RECONNECT_MS) { relay.descriptions.size > described }
        if (waitForConnected) {
            flow.waitUntil("connected again", VarietyFlow.RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        }
        return cutAt
    }

    /** Back within the grace period: no alarm at any time. */
    private fun backWithoutAlarm() {
        val log = DiagnosticLog.text()
        assertFalse("no alarm: $log", "-> ALARM" in log)
        assertFalse(MonitorMode.alarm)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
    }

    /** The tone and a picture of [size] on the screen, from the session that plays now. */
    private fun playsWithPicture(size: String) {
        val tracks = flow.tracks()
        assertTrue("the sound plays: $tracks", Regex("""audio/\S+ selected=true""") in tracks)
        assertTrue("the picture plays: $tracks", "video/avc selected=true" in tracks)
        flow.assertToneArrives()
        flow.waitForPictureOnScreen()
        flow.assertPlayerSize(size)
        flow.note("plays $size: $tracks")
    }

    /** The camera's latest session description, as the relay saw it. */
    private fun description(): String = flow.relay().descriptions.lastOrNull().orEmpty()

    private fun spropOf(description: String): String =
        Regex("""sprop-parameter-sets=([^;\s]+)""").find(description)?.groupValues?.get(1).orEmpty()

    companion object {
        /** H.264 640x360 and AAC 16 kHz, the picture first: as "format-aac" of StreamFormatsE2eTest. */
        private const val AAC = "format-aac"

        /** AAC 32 kHz first, H.264 1280x720 second: the payload types change places. */
        private const val SWAPPED = "variety-swapped"

        /** H.264 640x360 and G.711 A-law, the test camera's "cam". */
        private const val G711 = "cam"

        /** AAC without a picture track, the test camera's "aac". */
        private const val SOUND_ONLY = "aac"

        /** H.264 1280x720 without a sound track. */
        private const val PICTURE_ONLY = "silent"
        private const val LONG_GRACE_S = 30

        /** How long the camera is away while it restarts. */
        private const val RESTART_MS = 2_000L

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun stories(): List<Story> =
            if (VarietyFlow.fullSet) Story.values().toList() else listOf(Story.OTHER_DESCRIPTION, Story.PICTURE_COMES_LATER)
    }
}
