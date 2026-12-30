package io.github.sanieldous.napreceiver.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamChoiceTest {

    // Modelled on the answer of a camera with three profiles (issue #132), at a documentation address.
    private val main = StreamOffer("rtsp://192.0.2.10:554/stream1", "mainStream", 2304, 1296, videoEncoding = "H264", announcesAudio = true)
    private val minor = StreamOffer("rtsp://192.0.2.10:554/stream2", "minorStream", 1280, 720, videoEncoding = "H264", announcesAudio = true)
    private val jpeg = StreamOffer("rtsp://192.0.2.10:554/stream8", "jpegStream", 640, 360, videoEncoding = "JPEG", announcesAudio = false)

    private val sound = ConnectionTestResult.Reachable(
        listOf(StreamTrack(TrackKind.VIDEO, "video/avc", "1280x720"), StreamTrack(TrackKind.AUDIO, "audio/g711-alaw", "8000 Hz")),
    )
    private val silent = ConnectionTestResult.Reachable(listOf(StreamTrack(TrackKind.VIDEO, "video/avc", "640x360")))
    private val noAnswer = ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER, "ERROR_CODE_IO_UNSPECIFIED")

    /** Plays every stream the selection asks for, with what [answers] says of it. */
    private fun run(selection: StreamSelection, answers: Map<StreamOffer, Pair<ConnectionTestResult, Boolean>>): List<StreamOffer> {
        val played = mutableListOf<StreamOffer>()
        while (true) {
            val offer = selection.next() ?: break
            played += offer
            val (result, soundArrived) = answers.getValue(offer)
            selection.record(offer, result, soundArrived)
        }
        return played
    }

    @Test
    fun `what the player cannot read or has no sound is tried last, not left out`() {
        assertTrue(StreamChoice.playableEncoding("H264"))
        assertTrue(StreamChoice.playableEncoding("h265"))
        assertTrue(StreamChoice.playableEncoding("MPEG4"))
        assertTrue(StreamChoice.playableEncoding(""))
        assertFalse(StreamChoice.playableEncoding("JPEG"))
        assertTrue(jpeg.doubtful)
        assertFalse(minor.doubtful)
        assertTrue(StreamOffer("rtsp://192.0.2.10/a", announcesAudio = false).doubtful)
        assertFalse(StreamOffer("rtsp://192.0.2.10/a").doubtful)

        assertEquals(listOf(main, minor, jpeg), StreamChoice.mainOrder(listOf(jpeg, minor, main)))
        assertEquals(listOf(minor, jpeg), StreamChoice.backgroundOrder(listOf(jpeg, minor, main), exclude = main.url))
    }

    @Test
    fun `without announcements the sizes decide, and a stream without a size comes after those with one`() {
        val plainJpeg = jpeg.copy(videoEncoding = "", announcesAudio = null)
        val unknown = StreamOffer("rtsp://192.0.2.10/unknown")
        assertEquals(listOf(main, minor, plainJpeg, unknown), StreamChoice.mainOrder(listOf(unknown, plainJpeg, minor, main)))
        assertEquals(listOf(plainJpeg, minor, unknown), StreamChoice.backgroundOrder(listOf(unknown, minor, plainJpeg, main), exclude = main.url))
        // The two streams of the usual paths: the larger for watching, the smaller for listening.
        val large = StreamOffer("rtsp://192.0.2.10/large", large = true)
        val small = StreamOffer("rtsp://192.0.2.10/small", large = false)
        assertEquals(listOf(large, small), StreamChoice.mainOrder(listOf(small, large)))
        assertEquals(listOf(small), StreamChoice.backgroundOrder(listOf(small, large), exclude = large.url))
    }

    @Test
    fun `with the announcements the dead stream is never played`() {
        val selection = StreamSelection(listOf(main, minor, jpeg))
        val played = run(selection, mapOf(main to (sound to true), minor to (sound to true), jpeg to (noAnswer to false)))
        assertEquals(listOf(minor, main), played)
        assertEquals(main, selection.main?.offer)
        assertEquals(minor, selection.background?.offer)
        assertEquals(emptyList(), selection.skipped)
        assertNull(selection.failure)
    }

    @Test
    fun `a stream that does not answer is skipped when another passes`() {
        // Announced as nothing special: the smallest comes first and does not answer.
        val plainJpeg = jpeg.copy(videoEncoding = "", announcesAudio = null)
        val selection = StreamSelection(listOf(main, minor, plainJpeg))
        val played = run(selection, mapOf(main to (sound to true), minor to (sound to true), plainJpeg to (noAnswer to false)))
        assertEquals(listOf(plainJpeg, minor, main), played)
        assertEquals(main, selection.main?.offer)
        assertEquals(minor, selection.background?.offer)
        assertEquals(listOf(plainJpeg), selection.skipped.map { it.offer })
        assertTrue(selection.cameraAnswered)
    }

    @Test
    fun `a background stream without sound is skipped, and none of its own is a valid result`() {
        val selection = StreamSelection(listOf(main, minor))
        val played = run(selection, mapOf(main to (sound to true), minor to (silent to false)))
        assertEquals(listOf(minor, main), played)
        assertEquals(main, selection.main?.offer)
        assertNull(selection.background)
        assertEquals(listOf(minor), selection.skipped.map { it.offer })
    }

    @Test
    fun `the main stream falls back downwards, and the stream proven for the background is played again for it`() {
        val selection = StreamSelection(listOf(main, minor, jpeg))
        val played = run(selection, mapOf(main to (noAnswer to false), minor to (sound to true), jpeg to (noAnswer to false)))
        assertEquals(listOf(minor, main, minor), played)
        assertEquals(minor, selection.main?.offer)
        // One stream for both: no background stream of its own.
        assertNull(selection.background)
        assertEquals(listOf(main), selection.skipped.map { it.offer })
    }

    /**
     * The bound of two main streams does not end the check while the stream that passed as
     * background was not played again: it is proven, so it becomes the main stream.
     */
    @Test
    fun `beyond the bound of main streams the stream proven as background is played again`() {
        val small = jpeg.copy(videoEncoding = "H264", announcesAudio = true)
        val selection = StreamSelection(listOf(main, minor, small))
        val played = run(selection, mapOf(main to (noAnswer to false), minor to (noAnswer to false), small to (sound to true)))
        assertEquals(listOf(small, main, minor, small), played)
        assertEquals(small, selection.main?.offer)
        assertNull(selection.background)
        assertNull(selection.failure)
    }

    /** A background stream that passed never goes with a main stream that failed. */
    @Test
    fun `without a main stream there is no background stream either`() {
        val small = jpeg.copy(videoEncoding = "H264", announcesAudio = true)
        val selection = StreamSelection(listOf(main, minor, small))
        // The small stream passes for the background, and then, played again, does not answer.
        var proven = false
        while (true) {
            val offer = selection.next() ?: break
            val passes = offer == small && !proven
            if (passes) proven = true
            selection.record(offer, if (passes) sound else noAnswer, soundArrived = passes)
        }
        assertNull(selection.main)
        assertNull(selection.background)
        assertEquals(main, selection.failure?.offer)
    }

    @Test
    fun `a failure of the camera or the phone ends the check at once`() {
        val refused = ConnectionTestResult.Failed(ConnectionFailure.AUTHENTICATION_FAILED, "DESCRIBE 401")
        val selection = StreamSelection(listOf(main, minor, jpeg))
        val played = run(selection, mapOf(main to (refused to false), minor to (refused to false), jpeg to (refused to false)))
        assertEquals(listOf(minor), played)
        assertNull(selection.main)
        assertEquals(ConnectionFailure.AUTHENTICATION_FAILED, selection.failure?.failure)

        val noWifi = StreamSelection(listOf(main, minor))
        run(noWifi, mapOf(main to (ConnectionTestResult.Failed(ConnectionFailure.NO_WIFI) to false), minor to (ConnectionTestResult.Failed(ConnectionFailure.NO_WIFI) to false)))
        assertEquals(1, noWifi.trials.size)
        assertFalse(noWifi.cameraAnswered)

        // N4a, issue #131: no usable way through the VPN app ends it as well.
        for (failure in listOf(ConnectionFailure.NO_WIFI_OR_VPN, ConnectionFailure.NOT_IN_VPN, ConnectionFailure.VPN_WITHOUT_NAME_SERVER)) {
            val noWay = StreamSelection(listOf(main, minor))
            run(noWay, mapOf(main to (ConnectionTestResult.Failed(failure) to false), minor to (ConnectionTestResult.Failed(failure) to false)))
            assertEquals(1, noWay.trials.size, failure.name)
            assertEquals(failure, noWay.failure?.failure)
        }
    }

    @Test
    fun `when no stream passes, the largest that played without sound says why`() {
        val selection = StreamSelection(listOf(main, minor))
        run(selection, mapOf(main to (silent to false), minor to (silent to false)))
        assertNull(selection.main)
        assertEquals(main, selection.failure?.offer)
        assertEquals(CheckVerdict.NO_SOUND, selection.failure?.verdict)
        assertTrue(selection.cameraAnswered)
    }

    @Test
    fun `a camera of which nothing answers was not reached`() {
        val selection = StreamSelection(listOf(main, minor))
        run(selection, mapOf(main to (noAnswer to false), minor to (noAnswer to false)))
        assertNull(selection.main)
        assertEquals(main, selection.failure?.offer)
        assertFalse(selection.cameraAnswered)
    }

    @Test
    fun `the number of streams played is bounded`() {
        val many = (1..6).map { StreamOffer("rtsp://192.0.2.10/s$it", "s$it", 100 * it, 100 * it) }
        val selection = StreamSelection(many)
        val played = run(selection, many.associateWith { noAnswer to false })
        assertEquals(StreamSelection.MAX_BACKGROUND_TRIALS + StreamSelection.MAX_MAIN_TRIALS, played.size)
        assertNull(selection.main)
    }

    @Test
    fun `a single stream is the main stream, with no background stream`() {
        val selection = StreamSelection(listOf(main))
        assertEquals(listOf(main), run(selection, mapOf(main to (sound to true))))
        assertEquals(main, selection.main?.offer)
        assertNull(selection.background)
    }

    // Issue #356: the main stream's picture is H.265, and this phone has no decoder for it.
    private val hevc = setOf("video/hevc")
    private val mainHevc = main.copy(videoEncoding = "H265")

    @Test
    fun anotherStreamMayShowAPictureUnlessTheAppKnowsBetter() {
        // Not played, announced in a format the phone has a decoder for: maybe.
        assertTrue(StreamChoice.otherMayShowPicture(listOf(mainHevc, minor), mainHevc.url, hevc, emptyList()))
        // Not played, its encoding unknown: not held against it.
        assertTrue(StreamChoice.otherMayShowPicture(listOf(mainHevc, minor.copy(videoEncoding = "")), mainHevc.url, hevc, emptyList()))
        // The same format as the main stream's: no decoder for it either.
        assertFalse(StreamChoice.otherMayShowPicture(listOf(mainHevc, minor.copy(videoEncoding = "HEVC")), mainHevc.url, hevc, emptyList()))
        // JPEG: Media3 reads no picture of it from RTSP.
        assertFalse(StreamChoice.otherMayShowPicture(listOf(mainHevc, jpeg), mainHevc.url, hevc, emptyList()))
        // The camera has only the one stream.
        assertFalse(StreamChoice.otherMayShowPicture(listOf(mainHevc), mainHevc.url, hevc, emptyList()))
        assertFalse(StreamChoice.otherMayShowPicture(emptyList(), mainHevc.url, hevc, emptyList()))
    }

    @Test
    fun aStreamPlayedInTheCheckCountsByWhatItShowed() {
        val unplayable = ConnectionTestResult.Reachable(
            listOf(StreamTrack(TrackKind.VIDEO, "video/avc", "1280x720", playable = false), StreamTrack(TrackKind.AUDIO, "audio/g711-alaw", "8000 Hz")),
        )
        val soundOnly = ConnectionTestResult.Reachable(listOf(StreamTrack(TrackKind.AUDIO, "audio/g711-alaw", "8000 Hz")))
        val offers = listOf(mainHevc, minor)
        // Played as the background stream with a picture the phone shows: yes.
        assertTrue(StreamChoice.otherMayShowPicture(offers, mainHevc.url, hevc, listOf(StreamTrial(minor, sound, soundArrived = true))))
        // Played, and its picture is unplayable too, or it has none, or it did not play: no.
        assertFalse(StreamChoice.otherMayShowPicture(offers, mainHevc.url, hevc, listOf(StreamTrial(minor, unplayable, soundArrived = true))))
        assertFalse(StreamChoice.otherMayShowPicture(offers, mainHevc.url, hevc, listOf(StreamTrial(minor, soundOnly, soundArrived = true))))
        assertFalse(StreamChoice.otherMayShowPicture(offers, mainHevc.url, hevc, listOf(StreamTrial(minor, noAnswer, soundArrived = false))))
        assertFalse(StreamChoice.otherMayShowPicture(offers, mainHevc.url, hevc, listOf(StreamTrial(minor, sound, soundArrived = false))))
    }

    @Test
    fun theFormatsOfTheEncodingsAsOnvifNamesThem() {
        assertEquals("video/avc", StreamChoice.formatOf("H264"))
        assertEquals("video/hevc", StreamChoice.formatOf(" hevc "))
        assertEquals("", StreamChoice.formatOf("JPEG"))
        assertEquals("", StreamChoice.formatOf(""))
    }
}
