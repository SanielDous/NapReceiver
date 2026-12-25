package io.github.sanieldous.napreceiver

import android.media.MediaCodecList
import android.net.Uri
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.sanieldous.napreceiver.core.camera.Camera
import io.github.sanieldous.napreceiver.core.camera.Credentials
import io.github.sanieldous.napreceiver.core.settings.CameraSettings
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F8, issue #323: a camera whose picture is in a format no decoder of the phone takes. Media3
 * names the picture track unplayable and does not select it, so no decoder is ever tried and no
 * picture can come: the place of the picture says „Dieses Handy kann das Bild dieser Kamera nicht
 * zeigen. Der Ton läuft.“ (issue #356), not a dark, empty place beside "Connected".
 *
 * The images of the emulator have a decoder for every picture format Media3 takes from RTSP
 * (the test writes them down), so the test takes every decoder away from the picture
 * ([MonitorService.noVideoDecoderForTests]) and plays the test camera's H.264: Media3's own path
 * for a format without a decoder. A decoder that fails at run time keeps the words of F5a
 * (DecoderErrorE2eTest). The camera check judges the same way (F1).
 */
@RunWith(AndroidJUnit4::class)
class UnplayablePictureE2eTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val flow = VarietyFlow(compose, "unplayable picture")

    @After
    fun tearDown() {
        try {
            flow.finish()
        } finally {
            MonitorService.noVideoDecoderForTests = false
        }
    }

    @Test
    fun aPictureNoDecoderTakesSaysThatThisPhoneCannotShowIt() {
        flow.note("video decoders of this image: ${videoDecoders()}")
        flow.prepare(VarietyFlow.SHORT)
        MonitorService.noVideoDecoderForTests = true
        start(G711)
        flow.assertToneArrives()
        val tracks = flow.tracks()
        assertTrue("the camera describes its picture, unplayable and not selected: $tracks", "video/avc selected=false playable=false" in tracks)
        flow.waitForNoPictureWords(1, words = R.string.home_picture_unplayable)
        assertEquals("not the words of a camera without a picture track", 0, flow.noPictureWords())
        assertTrue("no playable picture track is told", MonitorMode.noPictureTrack)
        assertTrue("issue #356: told apart as a picture no decoder takes", MonitorMode.pictureUnplayable)
        assertEquals(WatchdogState.CONNECTED, MonitorMode.state)
        assertFalse("no decoder was tried, so none failed", MonitorMode.videoDecoderFailing)
        assertFalse("not told as an old picture", MonitorMode.pictureOld)
    }

    /**
     * F1, issue #323: the camera check judges the picture as monitoring does. With no decoder for
     * the picture the page offers "Save anyway", as for a camera that sends sound only, and says
     * „Ton ja, aber dieses Handy kann das Bild nicht zeigen“ (issue #356). The test of the stream
     * in the camera's settings says so too, with the hint to another main stream.
     */
    @Test
    fun theCheckOfAPictureNoDecoderTakesSaysSoundWithoutAPicture() {
        flow.prepare(VarietyFlow.SHORT)
        MonitorService.noVideoDecoderForTests = true
        val relay = flow.openRelay()
        val url = flow.cameraUrl(G711)
        val (user, password) = checkNotNull(RtspUrl.credentialsIn(url))
        flow.open()
        flow.enterCamera("Camera without a decoder", RtspUrl.redacted(relay.route(url)), user, password)
        flow.waitForTag("camera_check_no_picture", CHECK_WAIT_MS)
        compose.onNodeWithTag("camera_check_no_picture").assertTextEquals(flow.context.getString(R.string.camera_check_unplayable_picture_title))
        compose.onNodeWithTag("camera_save").assertTextEquals(flow.context.getString(R.string.action_save_anyway))
        assertEquals("the check passed nothing as a picture", 0, flow.count("camera_check_passed"))
        // The page names the sound track, but no picture track (ConnectionTestResult.Reachable.shownTracks).
        val chip = { kind: Int -> flow.context.getString(R.string.camera_test_track, flow.context.getString(kind), "") }
        assertTrue(
            "the sound track is named",
            compose.onAllNodes(hasText(chip(R.string.track_audio), substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertEquals(
            "no picture track is named",
            0,
            compose.onAllNodes(hasText(chip(R.string.track_video), substring = true), useUnmergedTree = true).fetchSemanticsNodes().size,
        )
        val live = DiagnosticLog.text().lines().lastOrNull { "live check: " in it }.orEmpty()
        assertTrue("the live check logs the picture as unplayable: $live", Regex("""video/avc[^,]* unplayable""") in live)
        // Issue #356: words of its own in place of the picture and below it.
        val text = { id: Int -> flow.context.getString(id) }
        assertTrue("the box says why", compose.onAllNodes(hasText(text(R.string.camera_check_unplayable_picture_box)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue("the page says why", compose.onAllNodes(hasText(text(R.string.camera_check_unplayable_picture)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertEquals("not the words of a stream without a picture", 0, compose.onAllNodes(hasText(text(R.string.camera_check_no_picture)), useUnmergedTree = true).fetchSemanticsNodes().size)
        // Typed by hand, the camera named no other stream, and the page offers none: no hint to one.
        assertEquals("no other stream is known, so no hint to one", 0, flow.count("camera_check_other_stream_hint"))
        assertEquals("and no way to one", 0, flow.count("camera_check_streams"))

        // In the camera's settings, the test of the stream says it too, and where another stream is chosen.
        flow.save()
        flow.waitForTag("home_camera")
        compose.onNodeWithTag("home_camera").performClick()
        flow.waitForTag("camera_test")
        compose.onNodeWithTag("camera_test").performScrollTo().performClick()
        flow.waitForTag("camera_test_unplayable_picture", CHECK_WAIT_MS)
        compose.onNodeWithTag("camera_test_unplayable_picture").assertTextEquals(
            text(R.string.camera_test_unplayable_picture) + " " + text(R.string.camera_test_other_stream_hint),
        )
    }

    /** The video decoders of the image and the formats each takes, for the summary of the run. */
    private fun videoDecoders(): String = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { !it.isEncoder }
        .flatMap { info -> info.supportedTypes.filter { it.startsWith("video/") }.map { "${info.name}=$it" } }
        .joinToString()

    /** Monitoring of the camera at [path] through the relay, a stored camera, started with the start button. */
    private fun start(path: String) {
        val relay = flow.openRelay()
        val routed = Uri.parse(relay.route(flow.cameraUrl(path)))
        val (user, password) = routed.userInfo.orEmpty().split(":", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val cameras = CameraStore(flow.context)
        val camera = Camera(
            id = "unplayable-picture-test",
            settings = CameraSettings(name = "Camera without a decoder", mainUrl = "rtsp://${routed.host}:${routed.port}${routed.path}"),
            credentials = Credentials(user, password),
        )
        cameras.save(camera)
        cameras.selectedId = camera.id
        flow.open()
        flow.startMonitoring()
    }

    private companion object {
        /** H.264 640x360 and G.711 A-law, the test camera's "cam". */
        const val G711 = "cam"
        const val CHECK_WAIT_MS = 60_000L
    }
}
