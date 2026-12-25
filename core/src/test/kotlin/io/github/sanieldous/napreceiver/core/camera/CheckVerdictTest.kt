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

    /**
     * F1, F8, issue #323: a picture track no decoder of the phone takes is no picture, as in
     * monitoring: SOUND_ONLY (issue #356: "Ton ja, aber dieses Handy kann das Bild nicht zeigen"), and the page does not name it. One a decoder takes
     * beyond its stated capabilities counts as a picture (it is tried).
     */
    @Test
    fun `a picture no decoder takes counts as sound without a picture`() {
        val unplayable = video.copy(playable = false)
        val result = ConnectionTestResult.Reachable(listOf(unplayable, audio))
        assertEquals(CheckVerdict.SOUND_ONLY, CheckVerdict.of(result, soundArrived = true))
        assertFalse(result.hasPicture)
        // Issue #356: told apart from a stream that describes no picture at all.
        assertTrue(result.pictureUnplayable)
        assertFalse(ConnectionTestResult.Reachable(listOf(audio)).pictureUnplayable)
        assertFalse(ConnectionTestResult.Reachable(listOf(video, audio)).pictureUnplayable)
        assertEquals(listOf(audio), result.shownTracks)
        assertEquals(setOf(video.mimeType), result.unplayablePictureFormats)
        assertEquals(emptySet(), ConnectionTestResult.Reachable(listOf(video, audio)).unplayablePictureFormats)
        assertTrue(ConnectionTestResult.Reachable(listOf(video, audio)).hasPicture)
        assertEquals(listOf(video, audio), ConnectionTestResult.Reachable(listOf(video, audio)).shownTracks)
        // Without sound it stays no sound, whatever the picture.
        assertEquals(CheckVerdict.NO_SOUND, CheckVerdict.of(result, soundArrived = false))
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
