package io.github.sanieldous.napreceiver

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.playback.OffThreadCodecFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/**
 * Issue #336, F5a: a video decoder that fails does not take the app with it. The H.265 decoder of
 * the emulator (c2.goldfish.hevc.decoder, images of API 33, 35 and 36) fails with the fatal error
 * 0xe on the H.265 picture of the test camera (path "format-h265-idr"), again and again. Android
 * frees its input buffers before it tells the app; whoever writes into one meanwhile dies with
 * SIGSEGV, and with the process this test run ("Test run failed to complete").
 *
 * The tests set the decoder up as monitoring does ([OffThreadCodecFactory] on Media3's own adapter)
 * and write the camera's samples as Media3 does, only without a pause, so that nearly every
 * failure meets a write. [FailedDecoderInputTest] shows the same order of events without chance.
 *
 * Measured on API 36 on 31.12.2026, crashes per decoder failure, before and with the app's own
 * memory for the input ([io.github.sanieldous.napreceiver.core.video.StagedInput]):
 * a held buffer 24 of 36, then 0 of 40000; queueing 21 of about 3070, then 18 of about 19100.
 * The 0 holds by construction: that test never queues, so it no longer touches the decoder's
 * memory. It guards against going back; only the queueing test measures what remains.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class FailedDecoderCrashE2eTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val roundsAskedFor = arguments.getString("decoderFailures")?.toInt()

    /** Media3 holds one input buffer and writes into it while the decoder fails. */
    @Test
    fun writingIntoAHeldBufferWhileTheDecoderFails() = failAgainAndAgain("held", queue = false)

    /**
     * Every sample is queued at once and the next buffer taken, until the decoder fails. A
     * measurement, run by hand with the runner argument decoderFailures: a decoder that fails
     * during the copy into its own buffer still ends the app (spec section 7), about once in 1000
     * failures here, so this test is expected to crash now and then.
     */
    @Test
    fun queueingWhileTheDecoderFails() {
        assumeTrue("runs by hand only, with the argument decoderFailures", roundsAskedFor != null)
        failAgainAndAgain("queue", queue = true)
    }

    private fun failAgainAndAgain(mode: String, queue: Boolean) {
        val rounds = roundsAskedFor ?: ROUNDS
        val automation = instrumentation.uiAutomation
        if (Build.VERSION.SDK_INT >= ANDROID_17) {
            automation.grantRuntimePermission(context.packageName, PERMISSION_LOCAL_NETWORK)
        }
        val url = (arguments.getString("cameraUrl") ?: DEFAULT_CAMERA_URL).substringBeforeLast('/') + "/format-h265-idr"
        val picture = CameraSamples.of(context, url, SAMPLES)
        val decoder = MediaCodecUtil.getDecoderInfos(checkNotNull(picture.format.sampleMimeType), false, false).first()
        Log.i(TAG, "$mode: ${decoder.name}, samples of ${picture.samples.map { it.size }} bytes")

        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        val factory = OffThreadCodecFactory(DefaultMediaCodecAdapterFactory(context))
        val configuration = MediaCodecAdapter.Configuration.createForVideoDecoding(
            decoder,
            MediaFormatUtil.createMediaFormatFromFormat(picture.format),
            picture.format,
            surface,
            null,
        )
        val errors = sortedMapOf<String, Int>()
        val startedAt = SystemClock.elapsedRealtime()
        var writes = 0L
        try {
            for (round in 1..rounds) {
                val adapter = create(factory, configuration)
                val outcome = try {
                    Feeder(adapter, picture.samples, queue).let { feeder -> feeder.untilItFails().also { writes += feeder.writes } }
                } finally {
                    adapter.release()
                }
                // Only a decoder that fails by itself can show anything. The image of API 37.2 decodes
                // H.265; on the older ones a decoder that does not fail is a finding, no skip, and
                // it is told at once, not after every round has waited for a failure.
                if (round == 1) {
                    val decodes = "the H.265 decoder of this image does not fail: ${decoder.name}"
                    if (Build.VERSION.SDK_INT >= ANDROID_17) assumeTrue(decodes, outcome != null) else assertNotNull(decodes, outcome)
                }
                errors.merge(outcome ?: "no failure", 1, Int::plus)
                if (round % LOG_EVERY == 0 || round <= FIRST_ROUNDS) {
                    Log.i(TAG, "$mode: survived $round decoder failures, $writes writes, ${SystemClock.elapsedRealtime() - startedAt} ms, $errors")
                }
            }
        } finally {
            factory.cancel()
            // The surface goes once no decoder draws into it any more.
            factory.afterReleases {
                surface.release()
                texture.release()
            }
        }
        Log.i(TAG, "$mode: finished, survived $rounds decoder failures, $writes writes, $errors")
        assertEquals("every decoder failed: $errors", 0, errors["no failure"] ?: 0)
    }

    /** As the renderer does: asks again until the set-up on the worker is done. */
    private fun create(factory: OffThreadCodecFactory, configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val deadline = SystemClock.elapsedRealtime() + SETUP_MS
        while (true) {
            try {
                return factory.createAdapter(configuration)
            } catch (e: Exception) {
                if (!OffThreadCodecFactory.stillSettingUp(e) || SystemClock.elapsedRealtime() > deadline) throw e
                SystemClock.sleep(1)
            }
        }
    }

    /** Feeds one decoder as `MediaCodecRenderer.feedInputBuffer` does, without a pause. */
    private class Feeder(private val adapter: MediaCodecAdapter, private val samples: List<ByteArray>, private val queue: Boolean) {
        var writes = 0L
            private set
        private var index = -1
        private var data: ByteBuffer? = null
        private var next = 0

        /** The error that ended the decoder, or null if it still works after [FAILS_WITHIN_MS]. */
        fun untilItFails(): String? {
            val info = MediaCodec.BufferInfo()
            val deadline = SystemClock.elapsedRealtime() + FAILS_WITHIN_MS
            try {
                while (SystemClock.elapsedRealtime() < deadline) {
                    val output = adapter.dequeueOutputBufferIndex(info)
                    if (output >= 0) adapter.releaseOutputBuffer(output, false)
                    if (index < 0) {
                        index = adapter.dequeueInputBufferIndex()
                        if (index < 0) continue
                        data = adapter.getInputBuffer(index)
                    }
                    write()
                }
                return null
            } catch (e: MediaCodec.CodecException) {
                return "CodecException 0x${Integer.toHexString(e.errorCode)}"
            } catch (e: IllegalStateException) {
                // A call into a decoder that has failed, before its error callback came.
                return e.javaClass.simpleName
            }
        }

        private fun write() {
            val buffer = data ?: return
            val sample = samples[next % samples.size]
            buffer.clear()
            adapter.useBuffer<RuntimeException> { buffer.put(sample) }
            writes++
            if (!queue) return
            buffer.flip()
            adapter.queueInputBuffer(index, 0, buffer.limit(), next * FRAME_US, if (next % samples.size == 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            next++
            index = -1
            data = null
        }
    }

    private companion object {
        const val TAG = "FailedDecoderCrash"
        const val DEFAULT_CAMERA_URL = "rtsp://tester:secret@10.0.2.2:8554/cam"
        const val ANDROID_17 = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

        /** Decoder failures per test; more with the runner argument decoderFailures. */
        const val ROUNDS = 300
        const val SAMPLES = 15
        const val FRAME_US = 66_667L
        const val SETUP_MS = 10_000L
        const val FAILS_WITHIN_MS = 3_000L
        const val LOG_EVERY = 25
        const val FIRST_ROUNDS = 5
    }
}
