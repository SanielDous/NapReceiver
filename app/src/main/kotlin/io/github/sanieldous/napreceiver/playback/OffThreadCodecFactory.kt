package io.github.sanieldous.napreceiver.playback

import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Issue #180, F5a: sets up the video decoders on a thread of its own.
 *
 * Media3 sets up a decoder on the playback thread, synchronously (`MediaCodecRenderer.initCodec`:
 * `MediaCodec.createByCodecName`, `configure` and `start`). That thread also feeds the sound; a
 * decoder whose hardware is slow or busy (another app holds it) would hold the sound with it, for
 * as long as Android takes, without a limit. Here the playback thread waits at most [quickWaitMs]
 * (the set-up of a decoder usually takes far less). A set-up that takes longer goes on by itself:
 * [createAdapter] throws [StillSettingUp], which [GatedVideoRenderer] takes as no decoder for now
 * (no error), [busy] stays true while it runs, and the renderer asks for no decoder meanwhile. Once
 * it is done, the next call with the same configuration gets it. A set-up that is no longer
 * wanted (the output or the format changed meanwhile) is released on the same thread, before the
 * next one starts there: a surface is never given to two decoders at once.
 *
 * An error of the set-up comes out of [createAdapter], as from Media3's own factory; the renderer
 * keeps it from the player. Only the playback thread calls in.
 */
@OptIn(UnstableApi::class)
internal class OffThreadCodecFactory(
    private val real: MediaCodecAdapter.Factory,
    private val quickWaitMs: Long = QUICK_WAIT_MS,
    private val log: (String) -> Unit = {},
) : MediaCodecAdapter.Factory {

    /** A set-up under way or done and not yet taken, by what it was set up for. */
    private class Setup(val key: Key, val future: Future<MediaCodecAdapter>, val startedAtMs: Long)

    /** What a decoder is set up for: the same decoder, input and output can take it over. */
    private class Key(val codecName: String, val format: Format?, val surface: Surface?) {
        override fun equals(other: Any?): Boolean =
            other is Key && codecName == other.codecName && format == other.format && surface === other.surface

        override fun hashCode(): Int = codecName.hashCode()
    }

    /** One thread, which ends when idle: one set-up or release at a time, in order. */
    private val worker = ThreadPoolExecutor(0, 1, IDLE_S, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "NapReceiver video decoder set-up").apply { isDaemon = true }
    }

    private var pending: Setup? = null

    /** Whether a set-up runs on the worker; no new decoder is asked for meanwhile. */
    fun busy(): Boolean = pending?.future?.isDone == false

    override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val key = Key(configuration.codecInfo.name, configuration.format, configuration.surface)
        val current = pending
        // One set-up at a time; Media3 asks again on a later render.
        if (current != null && !current.future.isDone) throw StillSettingUp()
        val setup = if (current != null && current.key == key) {
            current
        } else {
            current?.let(::discard)
            Setup(key, worker.submit<MediaCodecAdapter> { real.createAdapter(configuration) }, SystemClock.elapsedRealtime())
                .also { pending = it }
        }
        return try {
            val adapter = setup.future.get(if (setup === current) 0 else quickWaitMs, TimeUnit.MILLISECONDS)
            pending = null
            if (setup === current) {
                val tookMs = SystemClock.elapsedRealtime() - setup.startedAtMs
                log("video decoder set up off the playback thread in $tookMs ms, the sound played on")
            }
            adapter
        } catch (e: TimeoutException) {
            throw StillSettingUp()
        } catch (e: ExecutionException) {
            pending = null
            val cause = e.cause
            throw cause as? Exception ?: IOException("video decoder set-up failed", cause)
        }
    }

    /** No decoder is wanted for now: one set up or under way goes, on the worker, once it is there. */
    fun cancel() {
        pending?.let(::discard)
    }

    /** A set-up no longer wanted: its decoder goes on the worker, once it is there. */
    private fun discard(setup: Setup) {
        pending = null
        worker.execute { runCatching { setup.future.get().release() } }
    }

    /** No decoder yet, and no error: a set-up is still under way. See [OffThreadCodecFactory]. */
    class StillSettingUp : IOException("the video decoder is still being set up")

    companion object {
        /**
         * The longest the playback thread waits for a set-up: far below the quarter second of sound
         * that Media3 keeps in the sound output, above what a decoder usually takes.
         */
        const val QUICK_WAIT_MS = 100L

        private const val IDLE_S = 10L

        /** Whether [error], or one of its causes, says that a set-up is still under way. */
        fun stillSettingUp(error: Throwable): Boolean =
            generateSequence(error) { it.cause.takeIf { cause -> cause !== it } }.take(MAX_CAUSES).any { it is StillSettingUp }

        private const val MAX_CAUSES = 10
    }
}
