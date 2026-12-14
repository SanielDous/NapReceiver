package io.github.sanieldous.napreceiver.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CheckVerdictTest {

    private val video = StreamTrack(TrackKind.VIDEO, "video/avc", "1920x1080")
    private val audio = StreamTrack(TrackKind.AUDIO, "audio/g711-alaw", "8000 Hz")

    /** F1, issue #132: a background stream of its own counts only with decoded sound, as the main stream. */
    @Test
    fun `a background stream of its own must pass before the camera is saved as checked`() {
        val offer = StreamOffer("rtsp://192.0.2.10:554/stream2")
        val passed = StreamTrial(offer, ConnectionTestResult.Reachable(listOf(video, audio)), soundArrived = true)
        val silent = StreamTrial(offer, ConnectionTestResult.Reachable(listOf(video, audio)), soundArrived = false)
        val noAnswer = StreamTrial(offer, ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER), soundArrived = false)
        val unknownPath = StreamTrial(offer, ConnectionTestResult.Failed(ConnectionFailure.STREAM_NOT_FOUND), soundArrived = false)

        assertTrue(CheckVerdict.savedAsChecked(CheckVerdict.PICTURE_AND_SOUND, background = null))
        assertTrue(CheckVerdict.savedAsChecked(CheckVerdict.PICTURE_AND_SOUND, passed))
        assertFalse(CheckVerdict.savedAsChecked(CheckVerdict.PICTURE_AND_SOUND, silent))
        assertFalse(CheckVerdict.savedAsChecked(CheckVerdict.PICTURE_AND_SOUND, noAnswer))
        assertFalse(CheckVerdict.savedAsChecked(CheckVerdict.NO_SOUND, passed))

        // Unchecked with it: only where the failure allows it, never after it played without sound.
        assertTrue(CheckVerdict.backgroundUncheckedSaveAllowed(noAnswer))
        assertFalse(CheckVerdict.backgroundUncheckedSaveAllowed(silent))
        assertFalse(CheckVerdict.backgroundUncheckedSaveAllowed(unknownPath))
        assertFalse(CheckVerdict.backgroundUncheckedSaveAllowed(passed))
    }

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

    @Test
    fun `only a camera that did not answer or could not be asked can be saved unchecked`() {
        val allowed = ConnectionFailure.entries.filter { CheckVerdict.uncheckedSaveAllowed(it) }.toSet()
        assertEquals(
            setOf(
                ConnectionFailure.NO_ANSWER,
                ConnectionFailure.NO_ANSWER_THROUGH_VPN,
                ConnectionFailure.NO_WIFI,
                ConnectionFailure.VPN_BLOCKS_HOME_NETWORK,
                ConnectionFailure.STREAM_UNREADABLE,
                ConnectionFailure.NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA,
                ConnectionFailure.NO_WIFI_OR_VPN,
                ConnectionFailure.NOT_IN_VPN,
                ConnectionFailure.VPN_WITHOUT_NAME_SERVER,
            ),
            allowed,
        )
        assertFalse(CheckVerdict.uncheckedSaveAllowed(ConnectionFailure.AUTHENTICATION_FAILED))
        assertFalse(CheckVerdict.uncheckedSaveAllowed(ConnectionFailure.PERMISSION_MISSING))
    }
}
