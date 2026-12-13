package io.github.sanieldous.napreceiver.playback

import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer

/**
 * A video renderer whose decoder can be switched off while the video track stays selected.
 *
 * The stock renderer keeps decoding without a surface, onto a placeholder. Deselecting the video
 * track is no way out in general, because the player then sets up only the audio track, and some
 * cameras send nothing at all in that case (spec F10a). It is done only for cameras that passed
 * the test for it (F10b). Without a decoder the renderer skips the incoming
 * video unread and still counts as ready, so the audio plays on.
 *
 * F11a: for the picture in the notification it can also lend its frames to a surface of the
 * service for a moment ([MSG_SET_CAPTURE_OUTPUT]). The output the player sets, that of the screen,
 * always wins: the capture surface is used only while the player has none, and a screen that comes
 * back takes over at once. A failure while the capture surface is put in place or taken away is
 * kept away from the player, which would stop the playback, sound and all: the decoder is
 * released instead (it comes back by itself, as after the background) and [captureFailed] is told.
 * All of this runs on the playback thread, in the order the messages were sent.
 */
@OptIn(UnstableApi::class)
internal class GatedVideoRenderer(
    builder: Builder,
    private val decodingWanted: () -> Boolean,
    private val captureRefused: () -> Unit = {},
    private val captureFailed: (Exception) -> Unit = {},
    private val hooks: TestHooks = TestHooks(),
) : MediaCodecVideoRenderer(builder) {

    /**
     * Debug builds only, set by the service. [failDecoder] is asked once per render and true once
     * makes the running decoder fail, as an asynchronous error of MediaCodec reaches the player.
     * [notReady] true holds the renderer not ready, as a decoder that gives no frame after a
     * picture would.
     */
    class TestHooks(val failDecoder: () -> Boolean = { false }, val notReady: () -> Boolean = { false })

    /** The output the player set, that of the screen; null while the app is not visible. */
    private var playerOutput: Any? = null

    /** The surface of the service for a picture, null while none is taken. */
    private var captureOutput: Surface? = null

    private val capturing: Boolean
        get() = playerOutput == null && captureOutput != null

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        if (codec != null && hooks.failDecoder()) {
            // As an asynchronous error of MediaCodec reaches the player: from render().
            throw createRendererException(
                IllegalStateException("video decoder failure for tests"),
                codecInputFormat,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
            )
        }
        super.render(positionUs, elapsedRealtimeUs)
    }

    override fun isReady(): Boolean = !hooks.notReady() && super.isReady()

    // No decoder is set up on the capture surface: a new session ends a picture anyway.
    override fun shouldInitCodec(codecInfo: MediaCodecInfo): Boolean =
        decodingWanted() && !capturing && super.shouldInitCodec(codecInfo)

    /** Runs on the playback thread. The decoder comes back by itself once it is wanted again. */
    override fun handleMessage(messageType: Int, message: Any?) {
        when (messageType) {
            MSG_RELEASE_DECODER_IF_UNWANTED -> if (!decodingWanted() && codec != null) releaseCodec()
            MSG_SET_VIDEO_OUTPUT -> {
                val wasCapturing = capturing
                playerOutput = message
                if (wasCapturing && message != null) {
                    // The screen is back while a picture was being taken: it takes the frames.
                    captureOutput = null
                    captureRefused()
                }
                super.handleMessage(MSG_SET_VIDEO_OUTPUT, message ?: captureOutput)
            }
            MSG_SET_CAPTURE_OUTPUT -> setCaptureOutput(message as Surface?)
            else -> super.handleMessage(messageType, message)
        }
    }

    private fun setCaptureOutput(surface: Surface?) {
        if (surface != null && playerOutput != null) {
            // The screen still has the frames: no picture now.
            captureRefused()
            return
        }
        val wasCapturing = capturing
        captureOutput = surface
        if (!wasCapturing && !capturing) return
        try {
            super.handleMessage(MSG_SET_VIDEO_OUTPUT, playerOutput ?: surface)
        } catch (e: Exception) {
            captureOutput = null
            // Whatever state the decoder is in, it goes; a new one starts on the usual output.
            runCatching { releaseCodec() }
            runCatching { super.handleMessage(MSG_SET_VIDEO_OUTPUT, playerOutput) }
            captureFailed(e)
        }
    }

    companion object {
        const val MSG_RELEASE_DECODER_IF_UNWANTED = MSG_CUSTOM_BASE + 1

        /** F11a: the payload is the surface for a picture, or null to give the frames back. */
        const val MSG_SET_CAPTURE_OUTPUT = MSG_CUSTOM_BASE + 2
    }
}
