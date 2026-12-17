package io.github.sanieldous.napreceiver.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import io.github.sanieldous.napreceiver.core.picture.PictureSchedule
import io.github.sanieldous.napreceiver.core.video.PictureRepair
import io.github.sanieldous.napreceiver.core.video.VideoStallAction
import io.github.sanieldous.napreceiver.core.video.VideoStallWatch
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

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
 *   comes back after the tap. The surface is only ever set while there is no decoder:
 *   a running one is released at the change and a new one starts on the new output with the next
 *   key frame, as after the background (F10c). No output is switched under a running decoder.
 *   The screen's output is given back the same way, when the next decoder is set up.
 * - The renderer counts as ready at all times. Media3 lets the player play only while every
 *   renderer is ready; a video decoder that waits for a key frame, a surface or the hardware would
 *   stop the sound with it. The clock is the audio's, so the video only drops frames it is late
 *   for.
 * - An error of the decoder never reaches the player, where it would stop the sound until the
 *   reconnect: the decoder is released and stays off, and [tapFailed] is told. So is a decoder
 *   that takes input but gives no frame for [PictureSchedule.DECODER_STALL_LIMIT] of playing
 *   (the time the player waits does not count).
 *
 * Sound first, also on the screen: once the player of a session has played ([startedInSession]),
 * the renderer counts as ready whatever the video does. A decoder set up during playback (the app
 * back in front, a restart, the screen's output given back) starts with the next key frame and with
 * no lead on the sound; Media3 grants it a joining time only when the output changed, and only until
 * its first frame, and the frames after that one can be late as well. Media3 then drops the frames
 * it is late for and still shows one at least every 100 ms; a wait of the player would be a gap in
 * the sound instead. Only before the session first plays may the video hold the player, as Media3
 * has it, so that the picture starts with the sound.
 *
 * As nothing stops with the video any more, the screen would show its last picture as if it were
 * live, whatever made the video stop. So the age of the picture on the screen is watched
 * ([watchPicture]): no frame for [PictureRepair.OLD_AFTER] while the screen shows it and the player
 * plays, and [pictureOldChanged] tells the home screen, until a frame comes. [pictureStoodSinceMs]
 * lets the service reconnect for a picture that stays old ([PictureRepair]).
 *
 * F5a, issues #140 and #116: on the screen and on the tap alike, a picture that stands still while
 * the player plays and video comes in is mended by a new decoder, which begins with the next key
 * frame ([VideoStallWatch]). Nothing else is touched, neither the connection nor the player. Each
 * restart and each return of the picture goes to [log], from the playback thread. An error of the new decoder, before its first frame,
 * never reaches the player either: the decoder goes and stays off until the session ends
 * ([offForSession]), as it does when the restarts do not help or too many were needed
 * ([VideoStallAction.GIVE_UP]). Without a decoder the renderer counts as ready and skips the video,
 * so the sound plays on.
 * All of this runs on the playback thread, in the order the messages were sent.
 */
@OptIn(UnstableApi::class)
internal class GatedVideoRenderer(
    builder: Builder,
    private val decodingWanted: () -> Boolean,
    private val tapFailed: (String) -> Unit = {},
    private val log: (String) -> Unit = {},
    private val detailLog: (String) -> Unit = {},
    private val offChanged: (Boolean) -> Unit = {},
    private val pictureOldChanged: (Boolean) -> Unit = {},
    private val hooks: TestHooks = TestHooks(),
) : MediaCodecVideoRenderer(builder) {

    /**
     * Debug builds only, set by the service. [failDecoder] is asked once per render with a decoder
     * running, and true makes MediaCodec itself fail. [notReady] true makes Media3's renderer read
     * as not ready, as one that waits for a frame would; once the session played, or with a tap,
     * the renderer is ready all the same, and the detailed log says so.
     * [withholdFrames] true keeps every decoded frame in the decoder, a decoder that is stuck: it
     * soon takes no input either. [holdPlayer] true makes the renderer not ready even with a tap,
     * as if that guarantee were broken, so that the second line of defence can be tested.
     */
    class TestHooks(
        val failDecoder: () -> Boolean = { false },
        val notReady: () -> Boolean = { false },
        val withholdFrames: () -> Boolean = { false },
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

    /** What [isReady] said last, and with which tap; see [readyFor]. */
    private class ReadyAnswer(val tap: FrameTap?, val ready: Boolean)

    @Volatile
    private var lastAnswer = ReadyAnswer(null, true)

    /**
     * For the service: whether the renderer was ready when it last answered with [tap] set. A
     * wait of the player that begins while it said false is the video's (F11a, second line of
     * defence). An answer given with another tap, or none, does not count and reads as ready.
     */
    fun readyFor(tap: FrameTap?): Boolean {
        val answer = lastAnswer
        return answer.tap !== tap || answer.ready
    }

    /** Whether the player has given an output of the screen, for the service's log. */
    @Volatile
    var hasScreenOutput: Boolean = false
        private set

    /** Whether the decoder draws into the tap now, for the service's log. */
    @Volatile
    var onTap: Boolean = false
        private set

    /** F5a: a picture that stands still; see watchVideo(). */
    private val stallWatch = VideoStallWatch()

    /** A restarted decoder has not given its first frame yet; an error of it never reaches the player. */
    private var restarting = false

    /** The player of this session has played: from then on the video never holds it (sound first). */
    private var startedInSession = false

    /**
     * Since when (elapsedRealtime) the picture on the screen has not moved while it is shown and the
     * player plays; 0 while that is not so. See [watchPicture]; read by the service from any thread.
     */
    @Volatile
    var pictureStoodSinceMs: Long = 0L
        private set

    /**
     * When (elapsedRealtime) video last arrived for the renderer: given to the decoder, skipped,
     * dropped, or waiting in the player; read by the service from any thread, so that it never
     * reconnects for a picture while the connection brings no video at all ([PictureRepair]).
     */
    @Volatile
    var videoSeenAtMs: Long = 0L
        private set

    /** The video buffers that had reached the renderer at the last look, for [videoSeenAtMs]. */
    private var videoInSeen = -1L

    /** Frames drawn when the picture last moved, and the counts of video that came in by then. */
    private var framesAtMove = -1
    private var inputsAtMove = 0L
    private var droppedAtMove = 0

    /** The picture on the screen is old, and the home screen says so. */
    private var pictureOld = false

    /** When the detailed log last said that the video was not ready; see [isReady]. */
    private var notReadyLoggedAtMs = -NOT_READY_LOG_INTERVAL_MS

    /** Frames drawn and key frames given to the decoder at the last frame, for the log of a restart. */
    private var framesSeen = -1
    private var keyFramesAtFrame = 0

    /**
     * F5a: why the video decoder is off until the session ends, null while it is not; read from any
     * thread, for the minute line.
     */
    @Volatile
    var offForSession: String? = null
        private set

    /** Key frames the decoders were given, for the diagnostic log; read from any thread. */
    val keyFrames = AtomicInteger()

    /** Decoders restarted because the picture stood still, for the log and the picture; any thread. */
    val restarts = AtomicInteger()

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        // On the screen an error of the decoder is the player's, as without this renderer; but not
        // one of a decoder set up after a restart, before its first frame (F5a).
        if (tap == null && !restarting) {
            failForTests()
            super.render(positionUs, elapsedRealtimeUs)
            watchVideo()
            return
        }
        try {
            failForTests()
            super.render(positionUs, elapsedRealtimeUs)
            watchVideo()
        } catch (e: Exception) {
            // Nothing of the video may stop the sound: the decoder goes, the player plays on.
            val code = (e as? PlaybackException)?.let { " ${it.errorCodeName}" } ?: ""
            if (tap != null) {
                breakTap("error of the video decoder in the background: ${e.javaClass.simpleName}$code")
            } else {
                switchOff("error of the video decoder after restart ${stallWatch.restarts}: ${e.javaClass.simpleName}$code")
            }
        }
    }

    private fun failForTests() {
        val running = codec ?: return
        if (hooks.failDecoder()) {
            // A real error of MediaCodec: an input buffer it never gave out. Media3 queues input on
            // a thread of its own and throws the codec's error at its next call, inside render(),
            // the way an asynchronous error of the codec reaches the player.
            running.queueInputBuffer(NO_SUCH_INPUT_BUFFER, 0, 0, 0, 0)
        }
    }

    override fun isReady(): Boolean {
        val ready = when {
            hooks.holdPlayer() -> false
            // F11a: in the background the video never holds the player, so never the sound.
            tap != null -> true
            // Sound first: once the session played, the video never holds the sound either. That
            // covers a new decoder after a restart (F5a) or after the return to the app (F10c), and
            // the video while its decoder is off for the session.
            startedInSession || restarting || offForSession != null -> {
                if (hooks.notReady() || !super.isReady()) noteNotReady()
                true
            }
            else -> !hooks.notReady() && super.isReady()
        }
        val answer = lastAnswer
        if (answer.ready != ready || answer.tap !== tap) lastAnswer = ReadyAnswer(tap, ready)
        return ready
    }

    /** Detailed log, at most once every few seconds: Media3's renderer would have held the player. */
    private fun noteNotReady() {
        val now = SystemClock.elapsedRealtime()
        if (now - notReadyLoggedAtMs < NOT_READY_LOG_INTERVAL_MS) return
        notReadyLoggedAtMs = now
        detailLog("video not ready (${if (codec == null) "no decoder" else "no frame at hand"}), the sound plays on")
    }

    override fun onStarted() {
        startedInSession = true
        super.onStarted()
    }

    override fun processOutputBuffer(
        positionUs: Long,
        elapsedRealtimeUs: Long,
        codec: MediaCodecAdapter?,
        buffer: ByteBuffer?,
        bufferIndex: Int,
        bufferFlags: Int,
        sampleCount: Int,
        bufferPresentationTimeUs: Long,
        isDecodeOnlyBuffer: Boolean,
        isLastBuffer: Boolean,
        format: Format,
    ): Boolean {
        // Tests: the frame stays in the decoder, as with one that is stuck.
        if (hooks.withholdFrames()) return false
        return super.processOutputBuffer(
            positionUs,
            elapsedRealtimeUs,
            codec,
            buffer,
            bufferIndex,
            bufferFlags,
            sampleCount,
            bufferPresentationTimeUs,
            isDecodeOnlyBuffer,
            isLastBuffer,
            format,
        )
    }

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        if (buffer.isKeyFrame) keyFrames.incrementAndGet()
        super.onQueueInputBuffer(buffer)
    }

    override fun onDisabled() {
        // The session ended; the next one starts with a decoder of its own.
        restarting = false
        startedInSession = false
        notWatchingPicture()
        framesSeen = -1
        if (offForSession != null) {
            offForSession = null
            offChanged(false)
        }
        stallWatch.endSession()
        super.onDisabled()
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
     * changes while a tap is there, and the moment the screen's output comes back after one.
     */
    override fun shouldInitCodec(codecInfo: MediaCodecInfo): Boolean {
        if (!decodingWanted() || offForSession != null) return false
        val current = tap
        if (current == null) {
            apply(playerOutput)
        } else {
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
                // F5a: for the log of a picture that stands still on the screen.
                if (message !== playerOutput) {
                    log(
                        when {
                            message == null -> "the screen took its surface back from the video"
                            playerOutput == null -> "the screen gave the video a surface"
                            else -> "the screen gave the video a new surface"
                        },
                    )
                }
                playerOutput = message
                hasScreenOutput = message != null
                // With a tap the screen is not visible; its surface comes back with the end of the tap.
                if (tap == null) {
                    appliedOutput = message
                    super.handleMessage(MSG_SET_VIDEO_OUTPUT, message)
                }
            }
            MSG_SET_FRAME_TAP -> setTap(message as FrameTap?)
            MSG_RETRY_IF_OFF -> retryOnScreen()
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
        restarting = false
        // No output that refers to the old tap's surface stays behind. The screen's output comes
        // back with the next decoder (shouldInitCodec), so its joining time starts with that decoder.
        if (next == null) apply(null)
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
            // The screen's output fails as it would without a tap: an error of the player.
            if (tap == null) throw e
            breakTap("the picture surface could not be set: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * F5a: a picture that stands still while the player plays and video comes in gets a new
     * decoder ([VideoStallWatch]). On the tap, a decoder that still gives no frame after
     * [PictureSchedule.DECODER_STALL_LIMIT] would gather the video of the whole night in memory: it
     * goes, and the picture with it. A stream that sends no video gives the decoder nothing to work
     * on and is no stall, nor is the time the player waits or stands (the renderer is not started
     * then).
     */
    private fun watchVideo() {
        val now = SystemClock.elapsedRealtime()
        val counters = decoderCounters
        val frames = counters.renderedOutputBufferCount
        if (frames != framesSeen) {
            framesSeen = frames
            keyFramesAtFrame = keyFrames.get()
        }
        val hasOutput = if (tap != null) onTap else appliedOutput != null
        val watching = state == Renderer.STATE_STARTED && codec != null && hasOutput && decodingWanted() && !tapBroken
        val videoIn = videoIn()
        if (videoIn != videoInSeen || isSourceReady()) {
            videoInSeen = videoIn
            videoSeenAtMs = now
        }
        watchPicture(now, frames)
        val inputs = (counters.queuedInputBufferCount + counters.skippedInputBufferCount).toLong()
        when (stallWatch.next(now, watching, frames.toLong(), inputs, isSourceReady())) {
            VideoStallAction.RESTART_DECODER -> restartDecoder(now)
            VideoStallAction.RECOVERED -> {
                restarting = false
                log(
                    "video moves again on ${where()}, ${stallWatch.recoveryMs} ms after " +
                        "video decoder restart ${stallWatch.restartsBeforeRecovery}",
                )
            }
            VideoStallAction.GIVE_UP -> {
                val reason = stallWatch.gaveUpBecause ?: "restarts did not help"
                if (tap != null) breakTap("no frame from the video decoder: $reason")
                // Off for the session on the tap as well: a new tap of the same session gets no
                // decoder that the watch would no longer look after.
                switchOff(reason)
            }
            VideoStallAction.NONE -> Unit
        }
        // The watch started anew (the player waits or stands, the screen has no surface): a new
        // decoder no longer counts as one that waits for its first frame.
        if (restarting && stallWatch.restarts == 0) restarting = false
        if (tap != null && watching && PictureSchedule.decoderStalled(stallWatch.sinceLastFrameMs(now), videoWaiting = true)) {
            breakTap("no frame from the video decoder for ${PictureSchedule.DECODER_STALL_LIMIT.inWholeSeconds} s")
        }
    }

    /**
     * The age of the picture on the screen, whatever stopped it: no video comes in at all (which
     * the stall watch rightly leaves alone, as a new decoder would get nothing either), video that
     * gives no frame, or a new decoder without a key frame. Watched only while the screen shows the
     * picture and the player plays: not on Media3's placeholder (no output of the screen), not with
     * the decoder off by design (the background, sound alone) or for the session (which has a
     * notice of its own), not on the picture surface (whose pictures carry their time), and not
     * before the session first played.
     */
    private fun watchPicture(now: Long, frames: Int) {
        val shown = state == Renderer.STATE_STARTED && startedInSession && tap == null && appliedOutput != null &&
            decodingWanted() && offForSession == null
        if (!shown) {
            notWatchingPicture()
            return
        }
        val counters = decoderCounters
        if (framesAtMove < 0 || frames != framesAtMove) {
            if (pictureOld && framesAtMove >= 0) {
                log("the picture on the screen moves again after ${(now - pictureStoodSinceMs) / MS_PER_S} s")
                pictureOld = false
                pictureOldChanged(false)
            }
            framesAtMove = frames
            inputsAtMove = videoIn()
            droppedAtMove = counters.droppedBufferCount
            pictureStoodSinceMs = now
            return
        }
        if (!pictureOld && now - pictureStoodSinceMs >= PictureRepair.OLD_AFTER.inWholeMilliseconds) {
            pictureOld = true
            pictureOldChanged(true)
            val inputs = videoIn() - inputsAtMove
            log(
                "no new picture on the screen for ${PictureRepair.OLD_AFTER.inWholeSeconds} s while the sound plays " +
                    "(${if (inputs > 0) "$inputs video buffers came in" else "no video came in"}, " +
                    "${counters.droppedBufferCount - droppedAtMove} frames dropped late, " +
                    "decoder ${if (codec != null) "running" else "not set up"}): the screen says the picture is not up to date",
            )
        }
    }

    /** Video buffers that reached the renderer so far: given to the decoder, skipped or dropped. */
    private fun videoIn(): Long = decoderCounters.let {
        it.queuedInputBufferCount.toLong() + it.skippedInputBufferCount + it.droppedInputBufferCount
    }

    private fun notWatchingPicture() {
        framesAtMove = -1
        pictureStoodSinceMs = 0L
        if (pictureOld) {
            pictureOld = false
            pictureOldChanged(false)
        }
    }

    /**
     * The decoder goes; the next render sets up a new one, which skips to the next key frame.
     *
     * MediaCodec.release() runs here on the playback thread, synchronously, and neither Android nor
     * Media3 puts a time limit on it: a decoder whose hardware hangs would hold the player with it.
     * What bounds this is the number of releases: [VideoStallWatch] gives up after
     * [VideoStallWatch.MAX_RESTARTS_IN_A_ROW] restarts without a frame, and after
     * [VideoStallWatch.MAX_RESTARTS_PER_SESSION] in a session.
     */
    private fun restartDecoder(now: Long) {
        val stoodMs = stallWatch.sinceLastFrameMs(now)
        val keyFramesSince = keyFrames.get() - keyFramesAtFrame
        runCatching { releaseCodec() }
        restarting = true
        restarts.incrementAndGet()
        log(
            "video stood still on ${where()} for ${stoodMs / MS_PER_S} s while playing, with video coming in " +
                "($keyFramesSince key frames since the last frame): video decoder restarted, " +
                "from the next key frame (restart ${stallWatch.restarts}), the sound plays on",
        )
    }

    private fun where(): String = if (tap != null) "the picture surface" else "the screen"

    /**
     * F5a: the decoder goes and stays off until the session ends, or until the app comes to the
     * front again ([retryOnScreen]); the sound plays on.
     */
    private fun switchOff(reason: String) {
        runCatching { releaseCodec() }
        restarting = false
        stallWatch.giveUp(reason)
        if (offForSession != null) return
        offForSession = reason
        offChanged(true)
        log("video decoder off until the next connection: $reason; the sound plays on")
    }

    /**
     * F5a: the app came to the front while the decoder is off for the session. One more decoder is
     * tried, as a restart that counts toward the session's limit; it begins with the next key frame.
     */
    private fun retryOnScreen() {
        if (offForSession == null || tap != null) return
        if (!stallWatch.retry(SystemClock.elapsedRealtime())) {
            log("video decoder stays off: no restart left in this session")
            return
        }
        offForSession = null
        offChanged(false)
        restarting = true
        restarts.incrementAndGet()
        log("the app is in front again: video decoder tried once more (restart ${stallWatch.sessionRestarts} of the session)")
    }

    private fun breakTap(reason: String) {
        runCatching { releaseCodec() }
        restarting = false
        if (!tapBroken) {
            tapBroken = true
            tapFailed(reason)
        }
    }

    companion object {
        const val MSG_RELEASE_DECODER_IF_UNWANTED = MSG_CUSTOM_BASE + 1

        /** F11a: the payload is the [FrameTap] for the background, or null to end it. */
        const val MSG_SET_FRAME_TAP = MSG_CUSTOM_BASE + 2

        /** F5a: the app came to the front; a decoder off for the session gets one more try. */
        const val MSG_RETRY_IF_OFF = MSG_CUSTOM_BASE + 3

        /**
         * Far above the few input buffers a decoder has, and small: MediaCodec keeps a bit per index
         * it saw, and a huge one makes it allocate hundreds of megabytes.
         */
        private const val NO_SUCH_INPUT_BUFFER = 1_000

        private const val MS_PER_S = 1_000

        /** See noteNotReady(). */
        private const val NOT_READY_LOG_INTERVAL_MS = 5_000L
    }
}
