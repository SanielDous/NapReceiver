package io.github.sanieldous.napreceiver.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun `a stream is only fit for monitoring with an audio track`() {
        val video = StreamTrack(TrackKind.VIDEO, "video/avc")
        val audio = StreamTrack(TrackKind.AUDIO, "audio/g711-alaw", "8000 Hz")
        assertTrue(ConnectionTestResult.Reachable(listOf(video, audio)).hasAudio)
        assertFalse(ConnectionTestResult.Reachable(listOf(video)).hasAudio)
        assertFalse(ConnectionTestResult.Reachable(emptyList()).hasAudio)
    }
}
