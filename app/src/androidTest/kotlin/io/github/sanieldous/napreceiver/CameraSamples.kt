package io.github.sanieldous.napreceiver

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList

/** The picture of a test camera as Media3 hands it to a decoder: its format and its first samples. */
@OptIn(UnstableApi::class)
class CameraSamples(val format: Format, val samples: List<ByteArray>) {

    /** Takes the samples from the player instead of a decoder. */
    private class Catcher(private val wanted: Int) : BaseRenderer(C.TRACK_TYPE_VIDEO) {
        @Volatile
        var format: Format? = null
        val samples = CopyOnWriteArrayList<ByteArray>()
        private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

        override fun getName(): String = "CameraSamples"

        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
            if (MimeTypes.isVideo(format.sampleMimeType)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE,
        )

        override fun isReady(): Boolean = true

        override fun isEnded(): Boolean = false

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            while (samples.size < wanted) {
                buffer.clear()
                val holder = formatHolder
                when (readSource(holder, buffer, 0)) {
                    C.RESULT_FORMAT_READ -> format = holder.format
                    C.RESULT_BUFFER_READ -> {
                        if (buffer.isEndOfStream) return
                        buffer.flip()
                        val data = checkNotNull(buffer.data)
                        samples += ByteArray(data.remaining()).also { data.get(it) }
                    }
                    else -> return
                }
            }
        }
    }

    companion object {
        private const val CATCH_MS = 30_000L
        private const val POLL_MS = 50L

        /** Plays [url] over TCP without a decoder until [count] samples of its picture are there, a key frame first. */
        fun of(context: Context, url: String, count: Int): CameraSamples {
            CameraWake.wake(url)
            val catcher = Catcher(count)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            var player: ExoPlayer? = null
            try {
                instrumentation.runOnMainSync {
                    player = ExoPlayer.Builder(context, RenderersFactory { _, _, _, _, _ -> arrayOf<Renderer>(catcher) }).build().apply {
                        setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).createMediaSource(MediaItem.fromUri(url)))
                        prepare()
                        play()
                    }
                }
                val deadline = SystemClock.elapsedRealtime() + CATCH_MS
                while (catcher.samples.size < count) {
                    if (SystemClock.elapsedRealtime() > deadline) {
                        var error: Throwable? = null
                        instrumentation.runOnMainSync { error = player?.playerError }
                        throw AssertionError("only ${catcher.samples.size} of $count samples came, format ${catcher.format}", error)
                    }
                    SystemClock.sleep(POLL_MS)
                }
            } finally {
                instrumentation.runOnMainSync { player?.release() }
            }
            return CameraSamples(checkNotNull(catcher.format), catcher.samples.toList())
        }
    }
}
