package io.github.sanieldous.napreceiver.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionTestTest {

    @Test
    fun `formats carry the names people know`() {
        assertEquals("H.264", StreamFormats.name("video/avc"))
        assertEquals("H.265", StreamFormats.name("video/hevc"))
        assertEquals("G.711 A-law", StreamFormats.name("audio/g711-alaw"))
        assertEquals("G.711 µ-law", StreamFormats.name(" Audio/G711-MLAW "))
        assertEquals("AAC", StreamFormats.name("audio/mp4a-latm"))
        assertEquals("Opus", StreamFormats.name("audio/opus"))
    }

    @Test
    fun `an unknown format keeps its technical name`() {
        assertEquals("x-new-codec", StreamFormats.name("video/x-new-codec"))
        assertEquals("?", StreamFormats.name(""))
        assertEquals("plain", StreamFormats.name("plain"))
    }

    @Test
    fun `a track shows its format name`() {
        assertEquals("H.264", StreamTrack(TrackKind.VIDEO, "video/avc", "1920x1080").formatName)
    }

    @Test
    fun `a refused request names its status`() {
        assertEquals(404, RtspAnswers.statusIn("DESCRIBE 404"))
        assertEquals(401, RtspAnswers.statusIn("DESCRIBE 401"))
        assertEquals(454, RtspAnswers.statusIn("SETUP 454"))
        assertEquals(404, RtspAnswers.statusIn("androidx.media3.exoplayer.rtsp.RtspMediaSource\$RtspPlaybackException: DESCRIBE 404"))
    }

    @Test
    fun `other numbers are no status`() {
        assertNull(RtspAnswers.statusIn(""))
        assertNull(RtspAnswers.statusIn("failed to connect to /192.0.2.10 (port 404) after 8000ms"))
        assertNull(RtspAnswers.statusIn("DESCRIBE 4040"))
        assertNull(RtspAnswers.statusIn("Error 404"))
    }

    @Test
    fun `a refused login is found among the causes, a port that begins with 401 is none`() {
        val wrapped = "androidx.media3.exoplayer.rtsp.RtspMediaSource\$RtspPlaybackException: DESCRIBE 401"
        assertTrue(RtspAnswers.refusedLogin(sequenceOf("Source error", null, wrapped)))
        assertTrue(RtspAnswers.refusedLogin(sequenceOf("SETUP 401")))
        // The errors of a refused or timed-out connect on Android name the local port.
        assertFalse(
            RtspAnswers.refusedLogin(
                sequenceOf(
                    "Source error",
                    "failed to connect to /192.0.2.10 (port 554) from /192.0.2.20 (port 40123) after 5000ms: isConnected failed: ECONNREFUSED (Connection refused)",
                    "isConnected failed: ECONNREFUSED (Connection refused) 401",
                    "failed to connect to /192.0.2.10 (port 554) from /192.0.2.20 (port 401)",
                ),
            ),
        )
        assertFalse(RtspAnswers.refusedLogin(sequenceOf("DESCRIBE 404", null)))
    }

    @Test
    fun `a 401 without a way to log in is a refused login as well`() {
        // Media3 1.11.1 wraps its ParserException into the RTSP error, with the text of both.
        val parser = "Missing WWW-Authenticate header in a 401 response. {contentIsMalformed=true, dataType=4}"
        assertTrue(
            RtspAnswers.refusedLogin(
                sequenceOf("Source error", "androidx.media3.common.ParserException: $parser", parser),
            ),
        )
        assertTrue(RtspAnswers.refusedLogin(sequenceOf(null, parser)))
        assertFalse(RtspAnswers.refusedLogin(sequenceOf("Missing WWW-Authenticate header")))
    }

    @Test
    fun `401 is the sign-in and 404 the path`() {
        assertEquals(ConnectionFailure.AUTHENTICATION_FAILED, RtspAnswers.failureFor(401))
        assertEquals(ConnectionFailure.STREAM_NOT_FOUND, RtspAnswers.failureFor(404))
        assertNull(RtspAnswers.failureFor(400))
        assertNull(RtspAnswers.failureFor(454))
        assertNull(RtspAnswers.failureFor(500))
    }

    @Test
    fun `only no answer without Wi-Fi is named after the Wi-Fi`() {
        val noAnswer = ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER, "detail")
        assertEquals(ConnectionTestResult.Failed(ConnectionFailure.NO_WIFI, "detail"), noAnswer.seenWithoutWifi(noWifi = true))
        assertEquals(noAnswer, noAnswer.seenWithoutWifi(noWifi = false))
        // A camera that answers is reachable, whatever the check saw: a hotspot or a VPN.
        val reachable = ConnectionTestResult.Reachable(listOf(StreamTrack(TrackKind.AUDIO, "audio/g711-alaw")))
        assertEquals(reachable, reachable.seenWithoutWifi(noWifi = true))
        val refused = ConnectionTestResult.Failed(ConnectionFailure.AUTHENTICATION_FAILED)
        assertEquals(refused, refused.seenWithoutWifi(noWifi = true))
    }

    @Test
    fun `a stream is only fit for monitoring with an audio track`() {
        val video = StreamTrack(TrackKind.VIDEO, "video/avc")
        val audio = StreamTrack(TrackKind.AUDIO, "audio/g711-alaw", "8000 Hz")
        assertTrue(ConnectionTestResult.Reachable(listOf(video, audio)).hasAudio)
        assertFalse(ConnectionTestResult.Reachable(listOf(video)).hasAudio)
        assertFalse(ConnectionTestResult.Reachable(emptyList()).hasAudio)
    }
}
