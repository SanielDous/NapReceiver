package io.github.sanieldous.napreceiver.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CheckVerdictTest {

    private val video = StreamTrack(TrackKind.VIDEO, "video/avc", "1920x1080")
    private val audio = StreamTrack(TrackKind.AUDIO, "audio/g711-alaw", "8000 Hz")

    @Test
    fun `picture and decoded sound pass`() {
        val verdict = CheckVerdict.of(ConnectionTestResult.Reachable(listOf(video, audio)), soundArrived = true)
        assertEquals(CheckVerdict.PICTURE_AND_SOUND, verdict)
        assertTrue(verdict.passed)
    }

    @Test
    fun `sound without a picture passes`() {
        val verdict = CheckVerdict.of(ConnectionTestResult.Reachable(listOf(audio)), soundArrived = true)
        assertEquals(CheckVerdict.SOUND_ONLY, verdict)
        assertTrue(verdict.passed)
    }

    @Test
    fun `a stream without sound cannot be saved, also not unchecked`() {
        val verdict = CheckVerdict.of(ConnectionTestResult.Reachable(listOf(video)), soundArrived = false)
        assertEquals(CheckVerdict.NO_SOUND, verdict)
        assertFalse(verdict.passed)
        assertFalse(verdict.uncheckedSaveAllowed)
    }

    @Test
    fun `a sound track that is never decoded is no sound`() {
        assertEquals(CheckVerdict.NO_SOUND, CheckVerdict.of(ConnectionTestResult.Reachable(listOf(video, audio)), soundArrived = false))
    }

    @Test
    fun `a check that did not get through allows saving unchecked`() {
        val verdict = CheckVerdict.of(ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), soundArrived = false)
        assertEquals(CheckVerdict.NOT_REACHED, verdict)
        assertFalse(verdict.passed)
        assertTrue(verdict.uncheckedSaveAllowed)
    }
}
