package io.github.sanieldous.napreceiver.playback

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.PersistableBundle
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.Format
import androidx.media3.common.util.ThrowingRunnable
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import io.github.sanieldous.napreceiver.core.video.OffThreadSetup
import io.github.sanieldous.napreceiver.core.video.StagedInput
import io.github.sanieldous.napreceiver.core.video.WaitBudget
import java.nio.ByteBuffer

/**
 * Issue #180, F5a: sets up and releases the video decoders on a thread of their own
 * ([OffThreadSetup]).
 *
 * Media3 sets up a decoder on the playback thread, synchronously (`MediaCodecRenderer.initCodec`:
 * `MediaCodec.createByCodecName`, `configure` and `start`), and releases it there too
 * (`releaseCodec`). That thread also feeds the sound; a decoder whose hardware is slow or busy
 * (another app holds it) would hold the sound with it, for as long as Android takes, without a
 * limit. Here the playback thread waits at most [OffThreadSetup.QUICK_WAIT_MS] for a set-up and
 * [RELEASE_WAIT_MS] for a release, and issue #217: all these waits together at most
 * [WaitBudget.BUDGET_MS] within [WaitBudget.WINDOW_MS], as waits that follow each other leave the
 * sound no pass in between and would add up beyond the sound in the output:
 * - A set-up that takes longer goes on by itself: [createAdapter] throws
 *   [OffThreadSetup.StillSettingUp], which [GatedVideoRenderer] takes as no decoder for now (no
 *   error), [busy] stays true while it runs, and the renderer asks for no decoder meanwhile. Once
 *   it is done, the next call with the same configuration gets it. One no longer wanted (the output
 *   or the format changed meanwhile) is released on the worker.
 * - Every decoder handed out is wrapped ([WorkerReleasedAdapter]): its `release()` runs on the
 *   worker, and one that takes longer goes on by itself while the sound plays on. The worker runs
 *   one thing at a time, in order, so a decoder is always gone before the next is set up there,
 *   and a surface is never given to two decoders at once. A release that hangs holds only the
 *   worker: no new decoder comes ([busy] stays true), the sound plays on.
 *
 * An error of the set-up comes out of [createAdapter], as from Media3's own factory; the renderer
 * keeps it from the player. Only the playback thread calls in.
 */
@OptIn(UnstableApi::class)
internal class OffThreadCodecFactory(
    private val real: MediaCodecAdapter.Factory,
    private val log: (String) -> Unit = {},
    private val detailLog: (String) -> Unit = {},
    private val releaseDelayForTests: () -> Long? = { null },
) : MediaCodecAdapter.Factory {

    /** What a decoder is set up for: the same decoder, input and output can take it over. */
    private class Key(val codecName: String, val format: Format?, val surface: Surface?) {
        override fun equals(other: Any?): Boolean =
            other is Key && codecName == other.codecName && format == other.format && surface === other.surface

        override fun hashCode(): Int = codecName.hashCode()
    }

    /** Issue #217: the waits for set-ups and releases share one budget. */
    private val budget = WaitBudget(clock = SystemClock::elapsedRealtime)

    private val setup = OffThreadSetup<Key, MediaCodecAdapter>(
        releaseItem = { adapter ->
            val startedAt = SystemClock.elapsedRealtime()
            try {
                adapter.release()
            } catch (e: Exception) {
                // Told here, once, whether the playback thread still waits for it or not.
                log("the release of a video decoder failed (${e.javaClass.simpleName}); the sound plays on")
                throw e
            }
            // Debug builds: tests make the release slow, as a busy hardware decoder's can be; the
            // whole release takes this long, the decoder's own time included. The delay comes after
            // the release itself, so that the time is exact: what waits behind it on the worker
            // (the close of a picture surface) waits as long, but the decoder has let go before.
            releaseDelayForTests()?.let { SystemClock.sleep((it - (SystemClock.elapsedRealtime() - startedAt)).coerceAtLeast(0)) }
            // Issue #217: told here, with its real time, whatever the playback thread waited.
            val tookMs = SystemClock.elapsedRealtime() - startedAt
            if (tookMs > RELEASE_WAIT_MS) log("a video decoder was released after $tookMs ms, beside the sound")
        },
        clock = SystemClock::elapsedRealtime,
        worker = OffThreadSetup.newWorker("NapReceiver video decoder"),
        budget = budget,
    )

    /** Whether a set-up runs on the worker (perhaps behind a release); no new decoder is asked for meanwhile. */
    fun busy(): Boolean = setup.busy()

    /** How long the set-up under way has run; null while none runs. */
    fun busyForMs(): Long? = setup.busyForMs()

    /** How long the release under way has run; null while none runs. */
    fun releasingForMs(): Long? = setup.releasingForMs()

    override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val key = Key(configuration.codecInfo.name, configuration.format, configuration.surface)
        val adapter = setup.take(key) { real.createAdapter(configuration) }
        if (setup.lastWasLate) {
            detailLog("video decoder set up off the playback thread in ${setup.lastSetupMs} ms, the sound played on")
        }
        return WorkerReleasedAdapter(adapter)
    }

    /**
     * The most the playback thread was granted to wait for decoders within one window of the
     * budget, and the most those waits took (a thread scheduled late included); for tests.
     */
    fun mostWaitsMs(): Pair<Long, Long> = budget.mostGrantedMs to budget.mostTookMs

    /**
     * Runs [action] on the worker once the releases handed over before are done, without waiting
     * for them: for what may go only once no decoder draws into it any more. A release that hangs
     * holds it back until the hardware answers.
     */
    fun afterReleases(action: () -> Unit) = setup.afterWork(
        onError = { e -> log("what waited for the release of a video decoder failed (${e.javaClass.simpleName})") },
        action = action,
    )

    /** No decoder is wanted for now: one set up or under way goes, on the worker, once it is there. */
    fun cancel() = setup.cancel()

    private fun releaseOnWorker(release: (Long) -> OffThreadSetup.Released) {
        val startedAt = SystemClock.elapsedRealtime()
        when (val result = release(RELEASE_WAIT_MS)) {
            OffThreadSetup.Released.Done -> {
                val tookMs = SystemClock.elapsedRealtime() - startedAt
                if (tookMs >= SLOW_RELEASE_LOG_MS) detailLog("video decoder released off the playback thread in $tookMs ms")
            }
            // Told by the worker, which sees every release fail, waited for or not.
            is OffThreadSetup.Released.Failed -> Unit
            OffThreadSetup.Released.StillRunning ->
                log("the release of a video decoder took longer than $RELEASE_WAIT_MS ms; it goes on beside the sound")
            // Issue #217: a release that ends within its own 150 ms is healthy, however short the
            // wait for it was; one that takes longer is told by the worker once it is done.
            is OffThreadSetup.Released.CutShort ->
                detailLog(
                    "the release of a video decoder goes on beside the sound, waited for ${result.waitedMs} ms, " +
                        "what the waits for decoders had left",
                )
            OffThreadSetup.Released.NotWaited ->
                detailLog("the release of a video decoder goes on beside the sound, not waited for after the other waits for decoders")
            OffThreadSetup.Released.Interrupted ->
                log("the wait for the release of a video decoder was interrupted; it goes on beside the sound")
            OffThreadSetup.Released.AlreadyReleased -> Unit
        }
    }

    /**
     * Hands every call to [inner] except `release()`, which goes to the worker. Each method of
     * [MediaCodecAdapter] is passed on by hand, the default methods of the Java interface as well
     * ([useBuffer], [registerOnBufferAvailableListener]): Media3's asynchronous adapter overrides
     * them, and their defaults would break it.
     *
     * Issue #336: the input goes through memory of the app's own ([StagedInput]). Android frees the
     * input buffers of a decoder that failed before it tells the app; Media3 would write into the
     * freed memory, and the app would end. Now the failure comes out of [queueInputBuffer] as an
     * exception, which [GatedVideoRenderer] keeps from the player as any other of the decoder.
     */
    private inner class WorkerReleasedAdapter(private val inner: MediaCodecAdapter) : MediaCodecAdapter {
        /** Released once only, however often Media3 asks. */
        private val releaseOnce = setup.releaseOnce(inner)

        private val input = StagedInput()

        override fun dequeueInputBufferIndex(): Int = inner.dequeueInputBufferIndex()

        override fun dequeueOutputBufferIndex(bufferInfo: MediaCodec.BufferInfo): Int = inner.dequeueOutputBufferIndex(bufferInfo)

        override fun getOutputFormat(): MediaFormat = inner.outputFormat

        override fun getInputBuffer(index: Int): ByteBuffer? = input.handOut(index, inner.getInputBuffer(index))

        override fun <E : Exception> useBuffer(runnable: ThrowingRunnable<E>) = inner.useBuffer(runnable)

        override fun getOutputBuffer(index: Int): ByteBuffer? = inner.getOutputBuffer(index)

        override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
            fill(index, offset, size)
            inner.queueInputBuffer(index, offset, size, presentationTimeUs, flags)
        }

        /** Not used by RTSP cameras. Media3 has flipped the buffer, so its limit is the end of the sample. */
        override fun queueSecureInputBuffer(index: Int, offset: Int, info: CryptoInfo, presentationTimeUs: Long, flags: Int) {
            fill(index, offset, input.writtenFrom(offset))
            inner.queueSecureInputBuffer(index, offset, info, presentationTimeUs, flags)
        }

        /**
         * Under Media3's lock ([useBuffer]), which first throws an error the decoder has already
         * told, with its code. One not told yet comes out of the second [getInputBuffer][MediaCodec.getInputBuffer].
         */
        private fun fill(index: Int, offset: Int, size: Int) {
            if (size <= 0) return
            inner.useBuffer<RuntimeException> { input.fill(index, offset, size) { inner.getInputBuffer(index) } }
        }

        override fun releaseOutputBuffer(index: Int, render: Boolean) = inner.releaseOutputBuffer(index, render)

        override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) = inner.releaseOutputBuffer(index, renderTimeStampNs)

        override fun flush() = inner.flush()

        override fun release() = releaseOnWorker(releaseOnce)

        override fun setOnFrameRenderedListener(listener: MediaCodecAdapter.OnFrameRenderedListener, handler: Handler) =
            inner.setOnFrameRenderedListener(listener, handler)

        override fun registerOnBufferAvailableListener(listener: MediaCodecAdapter.OnBufferAvailableListener): Boolean =
            inner.registerOnBufferAvailableListener(listener)

        override fun setOutputSurface(surface: Surface) = inner.setOutputSurface(surface)

        @RequiresApi(DETACH_API)
        override fun detachOutputSurface() = inner.detachOutputSurface()

        override fun setParameters(params: Bundle) = inner.setParameters(params)

        override fun setVideoScalingMode(scalingMode: Int) = inner.setVideoScalingMode(scalingMode)

        override fun needsReconfiguration(): Boolean = inner.needsReconfiguration()

        override fun getMetrics(): PersistableBundle = inner.metrics

        override fun subscribeToVendorParameters(names: List<String>) = inner.subscribeToVendorParameters(names)

        override fun unsubscribeFromVendorParameters(names: List<String>) = inner.unsubscribeFromVendorParameters(names)
    }

    companion object {
        /**
         * The longest the playback thread waits for a decoder to go: below the sound the output held
         * ahead in the diagnostic run of issue #217 (CI run 50616927676: it ran dry about 200 ms
         * after the last feed; see [WaitBudget]), as a rule far more than a release takes.
         */
        const val RELEASE_WAIT_MS = 150L

        /** A release this slow goes to the detailed log. */
        private const val SLOW_RELEASE_LOG_MS = 50L

        private const val DETACH_API = 35

        /** Whether [error], or one of its causes, says that a set-up is still under way. */
        fun stillSettingUp(error: Throwable): Boolean = OffThreadSetup.stillSettingUp(error)
    }
}
