package io.github.sanieldous.napreceiver

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F19a, issue #312: a camera with AMR sends descriptions of the silence (SID) instead of speech in
 * a quiet room. The app takes its packets for sound the player must play, so a decoder that gave
 * no sound for them would turn a quiet room into an outage. Android's decoder of this image is fed
 * with nothing but such frames, and with frames that say "nothing sent" (NO_DATA), and must give
 * the 20 ms of sound of each. What it does not show: the decoders of phone makers (device test).
 */
@RunWith(AndroidJUnit4::class)
class AmrSilenceFramesTest {

    @Test
    fun amrDecodesEachSilenceFrameToSound() {
        decodes("SID", MediaFormat.MIMETYPE_AUDIO_AMR_NB, NB_HZ, frame(NB_SID_TYPE))
        decodes("NO_DATA", MediaFormat.MIMETYPE_AUDIO_AMR_NB, NB_HZ, byteArrayOf(header(NO_DATA_TYPE)))
    }

    @Test
    fun amrWidebandDecodesEachSilenceFrameToSound() {
        decodes("SID", MediaFormat.MIMETYPE_AUDIO_AMR_WB, WB_HZ, frame(WB_SID_TYPE))
        decodes("NO_DATA", MediaFormat.MIMETYPE_AUDIO_AMR_WB, WB_HZ, byteArrayOf(header(NO_DATA_TYPE)))
    }

    private fun decodes(what: String, mime: String, hz: Int, frame: ByteArray) {
        val expected = FRAMES * hz / FRAMES_PER_SECOND * BYTES_PER_SAMPLE
        val codec = MediaCodec.createDecoderByType(mime)
        var bytes = 0
        try {
            codec.configure(MediaFormat.createAudioFormat(mime, hz, 1), null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var sent = 0
            var ended = false
            val deadline = SystemClock.elapsedRealtime() + LIMIT_MS
            while (!ended && SystemClock.elapsedRealtime() < deadline) {
                if (sent <= FRAMES) {
                    val input = codec.dequeueInputBuffer(WAIT_US)
                    if (input >= 0) {
                        val timeUs = sent * 1_000_000L / FRAMES_PER_SECOND
                        if (sent < FRAMES) {
                            checkNotNull(codec.getInputBuffer(input)).put(frame)
                            codec.queueInputBuffer(input, 0, frame.size, timeUs, 0)
                        } else {
                            codec.queueInputBuffer(input, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        }
                        sent++
                    }
                }
                val output = codec.dequeueOutputBuffer(info, WAIT_US)
                if (output >= 0) {
                    bytes += info.size
                    ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(output, false)
                }
            }
            Log.i(TAG, "$mime, $what, ${codec.name}: $bytes bytes of sound for $FRAMES frames, expected $expected, ended $ended")
        } finally {
            codec.release()
        }
        // One frame may be missing at the end of the stream; a decoder that skips such frames gives none.
        assertTrue("$mime $what: $bytes bytes of sound for $FRAMES frames, expected $expected", bytes >= expected - expected / FRAMES)
    }

    /** A frame as Media3 hands it over: its header and [SID_BYTES] of content. */
    private fun frame(type: Int) = ByteArray(1 + SID_BYTES).also { it[0] = header(type) }

    /** RFC 4867, 5.3: the type of the frame and the bit that says it is not damaged. */
    private fun header(type: Int): Byte = ((type shl 3) or 0x04).toByte()

    private companion object {
        const val TAG = "AmrSilenceFramesTest"
        const val NB_HZ = 8_000
        const val WB_HZ = 16_000
        const val NB_SID_TYPE = 8
        const val WB_SID_TYPE = 9
        const val NO_DATA_TYPE = 15

        /** 39 bits (AMR) and 40 bits (AMR-WB). */
        const val SID_BYTES = 5
        const val FRAMES = 50
        const val FRAMES_PER_SECOND = 50
        const val BYTES_PER_SAMPLE = 2
        const val WAIT_US = 10_000L
        const val LIMIT_MS = 20_000L
    }
}
