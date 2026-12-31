package io.github.sanieldous.napreceiver

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ThrowingRunnable
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.sanieldous.napreceiver.playback.OffThreadCodecFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Proxy
import java.nio.ByteBuffer

/**
 * Issue #336, F5a: Media3 never writes into the memory of a video decoder that has failed. Android
 * frees that memory before it tells the app of the failure; a write in between ended the whole app
 * (SIGSEGV on the playback thread). A stand-in for the decoder shows the order of events exactly:
 * its memory is only looked at, not freed. [FailedDecoderCrashE2eTest] does it with the decoder of
 * the emulator.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class FailedDecoderInputTest {

    /** What reached the decoder with one queued input buffer. */
    private class Queued(val index: Int, val offset: Int, val bytes: ByteArray, val timeUs: Long, val flags: Int, val crypto: CryptoInfo? = null)

    /** A decoder with [BUFFERS] input buffers, which refuses to give out a buffer once it has [failed]. */
    private class FakeDecoder {
        val memory = List(BUFFERS) { ByteBuffer.allocateDirect(CAPACITY) }
        val queued = mutableListOf<Queued>()
        var failed = false

        val adapter = Proxy.newProxyInstance(
            MediaCodecAdapter::class.java.classLoader,
            arrayOf(MediaCodecAdapter::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getInputBuffer" -> {
                    // MediaCodec.getInputBuffer after a fatal error.
                    check(!failed) { "the decoder has failed" }
                    memory[args[0] as Int].duplicate().apply { clear() }
                }
                // As in Media3's asynchronous adapter before the error callback has arrived: the use
                // is let through, though the decoder has failed.
                "useBuffer" -> {
                    (args[0] as ThrowingRunnable<*>).run()
                    null
                }
                "queueInputBuffer" -> {
                    val (index, offset, size) = args.take(3).map { it as Int }
                    queued += Queued(index, offset, bytes(index, offset, size), args[3] as Long, args[4] as Int)
                    null
                }
                "queueSecureInputBuffer" -> {
                    val index = args[0] as Int
                    val offset = args[1] as Int
                    queued += Queued(index, offset, bytes(index, offset, SAMPLE.size), args[3] as Long, args[4] as Int, args[2] as CryptoInfo)
                    null
                }
                "flush", "release" -> null
                "toString" -> "FakeDecoder"
                "hashCode" -> System.identityHashCode(this)
                else -> throw UnsupportedOperationException(method.name)
            }
        } as MediaCodecAdapter

        private fun bytes(index: Int, offset: Int, size: Int): ByteArray =
            if (index !in memory.indices) ByteArray(0) else ByteArray(size).also { memory[index].duplicate().apply { clear(); position(offset) }.get(it) }

        fun untouched(): Boolean = memory.all { buffer -> (0 until CAPACITY).all { buffer.get(it) == 0.toByte() } }
    }

    private val decoder = FakeDecoder()
    private val wrapped: MediaCodecAdapter = wrap(decoder.adapter)

    @Test
    fun aFailedDecodersMemoryIsNeverWrittenTo() {
        val buffer = checkNotNull(wrapped.getInputBuffer(1))
        decoder.failed = true
        // Media3 has held the buffer since before the failure; its callback has not come yet.
        wrapped.useBuffer<RuntimeException> { buffer.put(SAMPLE) }
        assertTrue("nothing was written into the memory of the failed decoder", decoder.untouched())
        // The failure comes as an exception, which GatedVideoRenderer keeps from the player.
        buffer.flip()
        assertThrows(IllegalStateException::class.java) { wrapped.queueInputBuffer(1, 0, buffer.limit(), TIME_US, 0) }
        assertTrue("nor when the sample was queued", decoder.untouched())
        assertEquals("nothing was queued", 0, decoder.queued.size)
    }

    @Test
    fun aHealthyDecoderGetsEverySampleUnchanged() {
        for ((round, index) in listOf(0, 2, 1, 0).withIndex()) {
            val sample = ByteArray(SAMPLE.size - round) { (it * 7 + round).toByte() }
            val buffer = checkNotNull(wrapped.getInputBuffer(index))
            assertEquals("as large as the decoder's, or a large key frame would not fit", CAPACITY, buffer.capacity())
            buffer.clear()
            wrapped.useBuffer<RuntimeException> { buffer.put(sample) }
            buffer.flip()
            wrapped.queueInputBuffer(index, 0, buffer.limit(), TIME_US + round, MediaCodec.BUFFER_FLAG_KEY_FRAME)
            val queued = decoder.queued.last()
            assertEquals(index, queued.index)
            assertEquals(0, queued.offset)
            assertArrayEquals(sample, queued.bytes)
            assertEquals(TIME_US + round, queued.timeUs)
            assertEquals(MediaCodec.BUFFER_FLAG_KEY_FRAME, queued.flags)
        }
    }

    @Test
    fun aKeyFrameThatFillsTheWholeBufferArrives() {
        val sample = ByteArray(CAPACITY) { (it * 31).toByte() }
        val buffer = checkNotNull(wrapped.getInputBuffer(0))
        wrapped.useBuffer<RuntimeException> { buffer.put(sample) }
        buffer.flip()
        wrapped.queueInputBuffer(0, 0, buffer.limit(), TIME_US, 0)
        assertArrayEquals(sample, decoder.queued.single().bytes)
    }

    @Test
    fun aSampleHeldOverAFlushIsForgotten() {
        checkNotNull(wrapped.getInputBuffer(0)).put(ByteArray(CAPACITY) { 1 })
        wrapped.flush()
        val buffer = checkNotNull(wrapped.getInputBuffer(1))
        assertEquals("the buffer starts empty", 0, buffer.position())
        buffer.put(SAMPLE)
        buffer.flip()
        wrapped.queueInputBuffer(1, 0, buffer.limit(), TIME_US, 0)
        assertArrayEquals(SAMPLE, decoder.queued.single().bytes)
        wrapped.release()
    }

    @Test
    fun theEndOfTheStreamNeedsNoBuffer() {
        // Size 0: the end of the stream, and the index the test hook of MonitorService makes up.
        wrapped.queueInputBuffer(NO_SUCH_BUFFER, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        assertEquals(NO_SUCH_BUFFER, decoder.queued.single().index)
        assertEquals(MediaCodec.BUFFER_FLAG_END_OF_STREAM, decoder.queued.single().flags)
    }

    @Test
    fun anEncryptedSampleArrivesWithItsCryptoInfo() {
        val crypto = CryptoInfo()
        val buffer = checkNotNull(wrapped.getInputBuffer(2))
        buffer.put(SAMPLE)
        buffer.flip()
        wrapped.queueSecureInputBuffer(2, 0, crypto, TIME_US, 0)
        assertArrayEquals(SAMPLE, decoder.queued.single().bytes)
        assertSame(crypto, decoder.queued.single().crypto)
    }

    private companion object {
        const val BUFFERS = 3
        const val CAPACITY = 4096
        const val TIME_US = 40_000L
        const val NO_SUCH_BUFFER = 1000
        const val SETUP_TRIES = 100
        const val SETUP_PAUSE_MS = 50L
        val SAMPLE = ByteArray(346) { (it % 100 + 1).toByte() }

        /** Wrapped as monitoring wraps its decoders; a slow phone may need a second ask for the set-up. */
        fun wrap(adapter: MediaCodecAdapter): MediaCodecAdapter {
            val factory = OffThreadCodecFactory({ adapter })
            val configuration = configuration()
            repeat(SETUP_TRIES) {
                try {
                    return factory.createAdapter(configuration)
                } catch (e: Exception) {
                    if (!OffThreadCodecFactory.stillSettingUp(e)) throw e
                    SystemClock.sleep(SETUP_PAUSE_MS)
                }
            }
            throw AssertionError("the set-up of the stand-in did not end")
        }

        fun configuration(): MediaCodecAdapter.Configuration = MediaCodecAdapter.Configuration.createForVideoDecoding(
            MediaCodecInfo.newInstance("fake", MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H265, null, false, false, false, false, false),
            MediaFormat(),
            Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build(),
            null,
            null,
        )
    }
}
