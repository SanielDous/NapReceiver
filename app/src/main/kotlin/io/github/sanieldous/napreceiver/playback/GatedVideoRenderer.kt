package io.github.sanieldous.napreceiver.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import io.github.sanieldous.napreceiver.core.picture.PictureSchedule

/**
 * A video renderer whose decoder can be switched off while the video track stays selected.
 *
 * The stock renderer keeps decoding without a surface, onto a placeholder. Deselecting the video
 * track is no way out in general, because the player then sets up only the audio track, and some
 * cameras send nothing at all in that case (spec F10a). It is done only for cameras that passed
 * the test for it (F10b). Without a decoder the renderer skips the incoming
 * video unread and still counts as ready, so the audio plays on.
 *
 * F11a: in the background, for the picture in the notification, the service hands over a
 * [FrameTap] ([MSG_SET_FRAME_TAP]). From then on until it is taken back:
 * - The decoder draws into the tap's surface, for the whole time, and into nothing else. The output
 *   the player sets (the screen of an app that is only stopped keeps its surface) is noted and
 *   comes back with the end of the tap. The surface is only ever set while there is no decoder:
 *   a running one is released at the change and a new one starts on the new output with the next
 *   key frame, as after the background (F10c). No output is switched under a running decoder.
 * - The renderer counts as ready at all times. Media3 lets the player play only while every
 *   renderer is ready; a video decoder that waits for a key frame, a surface or the hardware would
 *   stop the sound with it. The clock is the audio's, so the video only drops frames it is late
 *   for.
 * - An error of the decoder never reaches the player, where it would stop the sound until the
 *   reconnect: the decoder is released and stays off, and [tapFailed] is told. So is a decoder
 *   that takes input but gives no frame for [PictureSchedule.DECODER_STALL_LIMIT].
 * All of this runs on the playback thread, in the order the messages were sent.
 */
@OptIn(UnstableApi::class)
internal class GatedVideoRenderer(
    builder: Builder,
    private val decodingWanted: () -> Boolean,
    private val tapFailed: (String) -> Unit = {},
    private val hooks: TestHooks = TestHooks(),
) : MediaCodecVideoRenderer(builder) {

    /**
     * Debug builds only, set by the service. [failDecoder] is asked once per render and true once
     * makes the running decoder fail, as an asynchronous error of MediaCodec reaches the player.
     * [notReady] true holds the decoder not ready, as one that waits for a frame would; with a tap
     * the renderer is ready all the same. [holdPlayer] true makes the renderer not ready even with
     * a tap, as if that guarantee were broken, so that the second line of defence can be tested.
     */
    class TestHooks(
        val failDecoder: () -> Boolean = { false },
        val notReady: () -> Boolean = { false },
        val holdPlayer: () -> Boolean = { false },
    )

    /** The output the player set, that of the screen; null while the app has none. */
    private var playerOutput: Any? = null

    /** What the renderer of Media3 was last given as its output. */
    private var appliedOutput: Any? = null

    /** F11a: the frames go here in the background, for the picture in the notification. */
    private var tap: FrameTap? = null

    /** The decoder failed on the tap; none is set up again until the tap goes. */
    private var tapBroken = false

    /** The size of the video as the stream describes it, for the tap's surface. */
    private var formatWidth = 0
    private var formatHeight = 0

    /**
     * What [isReady] last said, for the service: a wait of the player that begins while it says
     * false is the video's (F11a, second line of defence).
     */
    @Volatile
    var lastReady: Boolean = true
        private set

    /** Whether the decoder draws into the tap now, for the service's log. */
    @Volatile
    var onTap: Boolean = false
        private set

    // The stall watch of the decoder on the tap; see watchForStall().
    private var watchedCodec: MediaCodecAdapter? = null
    private var framesOut = 0
    private var inputsIn = 0
    private var progressAtMs = 0L

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        if (tap == null) {
            failForTests()
            super.render(positionUs, elapsedRealtimeUs)
            return
        }
        try {
            failForTests()
            super.render(positionUs, elapsedRealtimeUs)
            watchForStall()
        } catch (e: Exception) {
            // Nothing of the video may stop the sound: the decoder goes, the player plays on.
            val code = (e as? PlaybackException)?.let { " ${it.errorCodeName}" } ?: ""
            breakTap("error of the video decoder in the background: ${e.javaClass.simpleName}$code")
        }
    }

    private fun failForTests() {
        if (codec != null && hooks.failDecoder()) {
            // As an asynchronous error of MediaCodec reaches the player: from render().
            throw createRendererException(
                IllegalStateException("video decoder failure for tests"),
                codecInputFormat,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
            )
        }
    }

    override fun isReady(): Boolean {
        val ready = when {
            hooks.holdPlayer() -> false
            // F11a: in the background the video never holds the player, so never the sound.
            tap != null -> true
            else -> !hooks.notReady() && super.isReady()
        }
        lastReady = ready
        return ready
    }

    override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
        formatHolder.format?.let {
            formatWidth = it.width
            formatHeight = it.height
        }
        return super.onInputFormatChanged(formatHolder)
    }

    /**
     * Asked right before a decoder is set up, so with none running: the only moment the output
     * changes while a tap is there.
     */
    override fun shouldInitCodec(codecInfo: MediaCodecInfo): Boolean {
        if (!decodingWanted()) return false
        val current = tap
        if (current != null) {
            if (tapBroken) return false
            if (formatWidth <= 0 || formatHeight <= 0) return false
            val surface = try {
                current.surfaceFor(formatWidth, formatHeight)
            } catch (e: Exception) {
                breakTap("no surface for the picture of ${formatWidth}x$formatHeight: ${e.javaClass.simpleName}")
                return false
            }
            if (!apply(surface)) return false
        }
        return super.shouldInitCodec(codecInfo)
    }

    /** Runs on the playback thread. The decoder comes back by itself once it is wanted again. */
    override fun handleMessage(messageType: Int, message: Any?) {
        when (messageType) {
            MSG_RELEASE_DECODER_IF_UNWANTED -> if (!decodingWanted() && codec != null) releaseCodec()
            MSG_SET_VIDEO_OUTPUT -> {
                playerOutput = message
                // With a tap the screen is not visible; its surface comes back with the end of the tap.
                if (tap == null) {
                    appliedOutput = message
                    super.handleMessage(MSG_SET_VIDEO_OUTPUT, message)
                }
            }
            MSG_SET_FRAME_TAP -> setTap(message as FrameTap?)
            else -> super.handleMessage(messageType, message)
        }
    }

    private fun setTap(next: FrameTap?) {
        val previous = tap
        if (next === previous) return
        // The running decoder draws into the old output; a new one starts on the new output.
        if (codec != null) runCatching { releaseCodec() }
        tap = next
        tapBroken = false
        onTap = false
        watchedCodec = null
        if (next == null) apply(playerOutput)
        // Only now, with no decoder left that draws into it.
        previous?.detach()
    }

    /** Gives the renderer of Media3 [output]; only while no decoder runs. False if that failed. */
    private fun apply(output: Any?): Boolean {
        if (output === appliedOutput) {
            onTap = tap != null && output != null
            return true
        }
        return try {
            super.handleMessage(MSG_SET_VIDEO_OUTPUT, output)
            appliedOutput = output
            onTap = tap != null && output != null
            true
        } catch (e: Exception) {
            breakTap("the picture surface could not be set: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * A decoder that takes the video in and gives no frame for [PictureSchedule.DECODER_STALL_LIMIT]
     * would gather the video of the whole night in memory: it goes. A stream that sends no video
     * gives it nothing to work on and is no stall.
     */
    private fun watchForStall() {
        val running = codec
        val now = SystemClock.elapsedRealtime()
        val counters = decoderCounters
        val out = counters.renderedOutputBufferCount + counters.skippedOutputBufferCount + counters.droppedBufferCount
        val inputs = counters.queuedInputBufferCount + counters.skippedInputBufferCount
        if (running == null || running !== watchedCodec || out != framesOut) {
            watchedCodec = running
            framesOut = out
            inputsIn = inputs
            progressAtMs = now
            return
        }
        if (PictureSchedule.decoderStalled(now - progressAtMs, videoWaiting = inputs != inputsIn || isSourceReady())) {
            breakTap("no frame from the video decoder for ${PictureSchedule.DECODER_STALL_LIMIT.inWholeSeconds} s")
        }
    }

    private fun breakTap(reason: String) {
        runCatching { releaseCodec() }
        watchedCodec = null
        if (!tapBroken) {
            tapBroken = true
            tapFailed(reason)
        }
    }

    companion object {
        const val MSG_RELEASE_DECODER_IF_UNWANTED = MSG_CUSTOM_BASE + 1

        /** F11a: the payload is the [FrameTap] for the background, or null to end it. */
        const val MSG_SET_FRAME_TAP = MSG_CUSTOM_BASE + 2
    }
}
