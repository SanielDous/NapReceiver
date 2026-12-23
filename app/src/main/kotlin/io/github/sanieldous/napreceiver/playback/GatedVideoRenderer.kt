package io.github.sanieldous.napreceiver.playback

import android.media.MediaCodec
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import io.github.sanieldous.napreceiver.core.picture.PictureSchedule
import io.github.sanieldous.napreceiver.core.video.OldPictureChange
import io.github.sanieldous.napreceiver.core.video.OldPictureWatch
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
 * - An error of the decoder never reaches the player (see below): the decoder is released and
 *   stays off on the tap, and [tapFailed] is told. So is a decoder that takes input but gives no
 *   frame for [PictureSchedule.DECODER_STALL_LIMIT] of playing (a wait of the player of
 *   [VideoStallWatch.SHORTEST_BUFFERING] or more starts that time anew, a shorter one does not).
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
 * ([watchPicture]): no frame for [PICTURE_OLD_AFTER_MS] while the screen shows it and the player
 * plays, and [pictureOldChanged] tells the home screen, until a frame comes. That is all: nothing
 * reconnects for the picture, as a new session would wait for its first frame and could turn
 * working sound into an outage.
 *
 * F5a, issues #140 and #116: on the screen and on the tap alike, a picture that stands still while
 * the player plays and video comes in is mended by a new decoder, which begins with the next key
 * frame ([VideoStallWatch]). Nothing else is touched, neither the connection nor the player. Each
 * restart and each return of the picture goes to [log], from the playback thread.
 *
 * Issue #180, F5a: no error of a video decoder ever reaches the player, where it would stop the
 * sound until the reconnect, and a decoder that fails in every session would turn working sound
 * into an alarm. Whatever decoder fails, whenever in the session, on whichever output, at its
 * set-up or later (also when Media3 reports it as recoverable or as taken by the system,
 * `DECODING_RESOURCES_RECLAIMED`): the renderer releases it, the cause goes to [log], and the
 * decoder rests ([decoderOff]). So does it when the restarts do not help ([VideoStallAction.GIVE_UP]).
 * Without a decoder the renderer counts as ready and skips the video, so the sound plays on. While
 * the screen shows the picture (the app in front) a new decoder is tried after 3 s, then after
 * 6, 12, 24 and every 30 s, after 20 tries every 5 minutes until the app comes to the front again
 * ([VideoStallWatch.retryDue]); the first frame ends it. In the background no decoder is tried,
 * but the picture surface of the notification gets one of its own when it comes, under its rules
 * above. A decoder is set up and released off the playback thread ([OffThreadCodecFactory]), so
 * that a slow set-up or release never holds the sound.
 * All of this runs on the playback thread, in the order the messages were sent.
 */
@OptIn(UnstableApi::class)
internal class GatedVideoRenderer(
    builder: Builder,
    private val decodingWanted: () -> Boolean,
    private val tapFailed: (String) -> Unit = {},
    private val log: (String) -> Unit = {},
    private val detailLog: (String) -> Unit = {},
    private val failingChanged: (Boolean) -> Unit = {},
    private val pictureOldChanged: (Boolean) -> Unit = {},
    private val codecSetup: OffThreadCodecFactory? = null,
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

    /**
     * Issue #190: the stream of this session described a video size, for the picture; read from
     * any thread. The player's own videoFormat cannot tell: Media3 hands the format on to the
     * player only after it set up a decoder for it, and the first set-up of a session may throw
     * instead (one that goes on off the playback thread, or fails); the format then never reaches
     * the player in this session, though the decoder that comes later draws frames.
     */
    @Volatile
    var videoSizeKnown: Boolean = false
        private set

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

    /** The player of this session has played: from then on the video never holds it (sound first). */
    private var startedInSession = false

    /**
     * A decoder of this session was restarted, failed or rested: from then on the video never holds
     * the player either, not even before it first played.
     */
    private var mendedInSession = false

    /** Since the last frame on the screen the decoder failed or rested; see [failingChanged]. */
    private var failing = false

    /** The set-up under way was told as hanging; see [watchSetup]. */
    private var setupHangs = false

    /**
     * Issue #180: the rests are long, and the lines of a decoder that keeps failing are logged only
     * when the cause changes ([lastLoggedOff]) and every [QUIET_EVERY] times ([offsNotLogged]).
     */
    private var quiet = false
    private var lastLoggedOff: String? = null
    private var offsNotLogged = 0

    /** Whether the rests of [VideoStallWatch.LONG_REST] were told, since the app came to the front. */
    private var toldLongRest = false

    /** F5a: the age of the picture on the screen; see [watchPicture]. */
    private val pictureWatch = OldPictureWatch(PICTURE_OLD_AFTER_MS)

    /** The counts of video that came in by the time the picture last moved, for the log. */
    private var inputsAtMove = 0L
    private var droppedAtMove = 0

    /** When the detailed log last said that the video was not ready; see [isReady]. */
    private var notReadyLoggedAtMs = -NOT_READY_LOG_INTERVAL_MS

    /** Frames drawn and key frames given to the decoder at the last frame, for the log of a restart. */
    private var framesSeen = -1
    private var keyFramesAtFrame = 0

    /**
     * F5a, issue #180: why the video decoder rests until its next try, null while it runs or may
     * run; read from any thread, for the minute line.
     */
    @Volatile
    var decoderOff: String? = null
        private set

    /** Key frames the decoders were given, for the diagnostic log; read from any thread. */
    val keyFrames = AtomicInteger()

    /** Decoders restarted because the picture stood still, for the log and the picture; any thread. */
    val restarts = AtomicInteger()

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        retryIfDue()
        watchSetup()
        try {
            failForTests()
            super.render(positionUs, elapsedRealtimeUs)
            watchVideo()
        } catch (e: Exception) {
            // Issue #180: nothing of the video may stop the sound, whichever decoder it is.
            videoFailed(e)
        }
    }

    /**
     * Issue #180: an error of the video decoder, wherever it came from (render, a new output, a
     * reset of the position), never goes on to the player: the decoder goes, the player plays on.
     */
    private fun videoFailed(e: Exception) {
        FrameProbe.add("videoFailed ${e.javaClass.simpleName}")
        runCatching { releaseCodec() }
        // No error: the set-up goes on off the playback thread, and the decoder comes once it is done.
        if (OffThreadCodecFactory.stillSettingUp(e)) return
        val cause = describe(e)
        if (tap != null) {
            breakTap("error of the video decoder in the background: $cause")
        } else {
            val now = SystemClock.elapsedRealtime()
            stallWatch.failed(now, "error of the video decoder on the screen: $cause")
            rest(now)
        }
    }

    /** The error's class and Media3's code, and MediaCodec's own code and class: no addresses, no text. */
    private fun describe(e: Exception): String {
        val parts = mutableListOf(e.javaClass.simpleName)
        (e as? PlaybackException)?.let { parts += it.errorCodeName }
        val chain = generateSequence<Throwable>(e) { it.cause.takeIf { cause -> cause !== it } }.take(MAX_CAUSES).toList()
        val codecError = chain.filterIsInstance<MediaCodec.CodecException>().firstOrNull()
        if (codecError != null) {
            parts += "codec error ${codecError.errorCode}" +
                (if (codecError.isRecoverable) ", recoverable" else "") + (if (codecError.isTransient) ", transient" else "")
        } else {
            chain.filterIsInstance<MediaCodecDecoderException>().firstOrNull()?.errorCode?.takeIf { it != 0 }?.let {
                parts += "codec error $it"
            }
        }
        chain.drop(1).lastOrNull()?.let { parts += "from ${it.javaClass.simpleName}" }
        return parts.joinToString(" ")
    }

    /**
     * Issue #180: a set-up that runs for long (its hardware is busy, or it hangs) is told once, and
     * the decoder counts as failing, so that the home screen says the picture is stuck once it is
     * old. The sound plays on meanwhile; a hung set-up holds only the worker of [codecSetup].
     */
    private fun watchSetup() {
        val releaseMs = codecSetup?.releasingForMs()
        val runningMs = releaseMs ?: codecSetup?.busyForMs()
        if (runningMs == null) {
            setupHangs = false
            return
        }
        if (setupHangs || runningMs < SETUP_HANGS_MS) return
        setupHangs = true
        // A set-up queued behind a release that hangs waits for it: the release is the one to name.
        val what = if (releaseMs != null) "release" else "set-up"
        log("the $what of a video decoder runs for more than ${SETUP_HANGS_MS / MS_PER_S} s; the sound plays on")
        failing()
    }

    /**
     * Issue #180: while the screen shows the picture, a decoder that rests is tried again when its
     * time has come; the next render sets it up. Not with the tap (it has rules of its own), not
     * without a surface of the screen (the app in the background), not while the decoder is unwanted.
     */
    private fun retryIfDue() {
        if (decoderOff == null || tap != null || playerOutput == null || !decodingWanted()) return
        val now = SystemClock.elapsedRealtime()
        if (!stallWatch.retryDue(now)) return
        stallWatch.retry(now)
        decoderOff = null
        restarts.incrementAndGet()
        // Once the rests are long, the line of each try goes with the line of its end, if that is logged.
        if (!quiet) log("video decoder tried again on the screen (try ${stallWatch.tries} since the last frame), the sound plays on")
    }

    private fun failForTests() {
        val running = codec ?: return
        if (hooks.failDecoder()) {
            // Debug builds only (the hooks are empty otherwise): which decoder took the hook and
            // when, in the detailed log and in logcat next to MediaCodec's lines of set-up and
            // release (PR #287, S5). No camera name, no address.
            val taken = "test hook: decoder ${System.identityHashCode(running)} fails, " +
                "${if (tap != null) "background" else "screen"}, surface ${playerOutput != null}"
            detailLog(taken)
            Log.d(LOG_TAG, taken)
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
            // the video while its decoder rests or is set up. Nor does a decoder that failed, or one
            // tried after it, before the session first played (issue #180).
            startedInSession || mendedInSession || decoderOff != null || codecSetup?.busy() == true -> {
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
        val renderedBefore = decoderCounters.renderedOutputBufferCount
        val skippedBefore = decoderCounters.skippedOutputBufferCount
        val droppedBefore = decoderCounters.droppedBufferCount
        val done = super.processOutputBuffer(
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
        if (FrameProbe.enabled) {
            val what = when {
                decoderCounters.renderedOutputBufferCount != renderedBefore -> "rendered"
                decoderCounters.skippedOutputBufferCount != skippedBefore -> "skipped"
                decoderCounters.droppedBufferCount != droppedBefore -> "dropped"
                done -> "done"
                else -> null
            }
            if (what != null) {
                FrameProbe.add(
                    "out $what pts=$bufferPresentationTimeUs pos=$positionUs early=${bufferPresentationTimeUs - positionUs} " +
                        "codec=${System.identityHashCode(codec)} state=$state rendered=${decoderCounters.renderedOutputBufferCount}",
                )
            }
        }
        return done
    }

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        FrameProbe.add("in pts=${buffer.timeUs} key=${buffer.isKeyFrame} codec=${System.identityHashCode(codec)}")
        if (buffer.isKeyFrame) keyFrames.incrementAndGet()
        super.onQueueInputBuffer(buffer)
    }

    /** Issue #180: Media3 may set up a new decoder here as well; its error is no player's either. */
    override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) {
        try {
            super.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)
        } catch (e: Exception) {
            videoFailed(e)
        }
    }

    override fun onDisabled() {
        // The session ended; the next one starts with a decoder of its own.
        startedInSession = false
        quiet = false
        lastLoggedOff = null
        offsNotLogged = 0
        toldLongRest = false
        mendedInSession = false
        notWatchingPicture()
        framesSeen = -1
        decoderOff = null
        videoSizeKnown = false
        notFailing()
        stallWatch.endSession()
        codecSetup?.cancel()
        super.onDisabled()
    }

    /** Issue #180: a reset of the position may set up a new decoder; its error is no player's either. */
    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        try {
            super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
        } catch (e: Exception) {
            videoFailed(e)
        }
    }

    override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
        formatHolder.format?.let {
            formatWidth = it.width
            formatHeight = it.height
            // Before Media3 tries to set up a decoder, which may throw (see videoSizeKnown).
            videoSizeKnown = it.width > 0 && it.height > 0
        }
        return super.onInputFormatChanged(formatHolder)
    }

    /**
     * Asked right before a decoder is set up, so with none running: the only moment the output
     * changes while a tap is there, and the moment the screen's output comes back after one.
     */
    override fun shouldInitCodec(codecInfo: MediaCodecInfo): Boolean {
        if (!decodingWanted() || decoderOff != null) return false
        // One set-up at a time, off the playback thread; the decoder comes once it is done.
        if (codecSetup?.busy() == true) return false
        val current = tap
        if (current == null) {
            if (!apply(playerOutput)) return false
        } else {
            if (tapBroken) return false
            if (formatWidth <= 0 || formatHeight <= 0) return false
            val surface = try {
                current.surfaceFor(formatWidth, formatHeight) { close ->
                    // A decoder set up for the old surface and never taken goes first, then the surface.
                    codecSetup?.cancel()
                    codecSetup?.afterReleases(close) ?: close()
                }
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
            MSG_RELEASE_DECODER_IF_UNWANTED -> if (!decodingWanted()) {
                if (codec != null) runCatching { releaseCodec() }
                codecSetup?.cancel()
            }
            MSG_SET_VIDEO_OUTPUT -> {
                FrameProbe.add("output ${System.identityHashCode(message)} (was ${System.identityHashCode(playerOutput)}) tap=${tap != null}")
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
                    // A decoder still being set up for the old output is no longer wanted.
                    if (message !== appliedOutput) codecSetup?.cancel()
                    appliedOutput = message
                    // Media3 moves a running decoder to the new output, or sets up a new one.
                    try {
                        super.handleMessage(MSG_SET_VIDEO_OUTPUT, message)
                    } catch (e: Exception) {
                        videoFailed(e)
                    }
                }
            }
            MSG_SET_FRAME_TAP -> setTap(message as FrameTap?)
            MSG_RETRY_IF_OFF -> if (tap == null) {
                stallWatch.tryAtOnce()
                quiet = false
                toldLongRest = false
            }
            // Issue #180: whatever Media3 does with a message, a decoder's error stays here.
            else -> try {
                super.handleMessage(messageType, message)
            } catch (e: Exception) {
                videoFailed(e)
            }
        }
    }

    private fun setTap(next: FrameTap?) {
        val previous = tap
        if (next === previous) return
        // The running decoder draws into the old output; a new one starts on the new output.
        if (codec != null) runCatching { releaseCodec() }
        codecSetup?.cancel()
        tap = next
        tapBroken = false
        onTap = false
        // F5a, F11a: the decoder of the new output is watched under its own rules from its start,
        // also when a restart for the old output was still being set up (the watch would wait for it).
        stallWatch.outputChanged()
        // Issue #180: a decoder that rests on the screen does not keep the picture surface from a
        // decoder of its own, under the surface's rules (F11a: restarts after 6 and 16 s, the 20 s).
        if (next != null && decoderOff != null) {
            stallWatch.resume()
            decoderOff = null
            log("the picture surface gets a video decoder of its own, the one of the screen rested")
        }
        // No output that refers to the old tap's surface stays behind. The screen's output comes
        // back with the next decoder (shouldInitCodec), so its joining time starts with that decoder.
        if (next == null) apply(null)
        // Only once no decoder draws into it any more: behind the release of the old decoder on
        // the worker, which may still run (issue #217: the wait for it may be cut short to none).
        // A release that hangs keeps the old tap, its reader and thread, until the hardware answers.
        previous?.let { old -> codecSetup?.afterReleases { old.detach() } ?: old.detach() }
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
            // Issue #180: not even the screen's output may stop the sound.
            if (tap == null) {
                videoFailed(e)
            } else {
                breakTap("the picture surface could not be set: ${e.javaClass.simpleName}")
            }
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
            // A frame: the decoder fails no more (also one whose set-up was told as hanging).
            if (framesSeen >= 0 && tap == null) notFailing()
            framesSeen = frames
            keyFramesAtFrame = keyFrames.get()
        }
        val hasOutput = if (tap != null) onTap else appliedOutput != null
        val shown = hasOutput && decodingWanted() && !tapBroken
        val started = state == Renderer.STATE_STARTED
        val watching = started && shown && codec != null
        val inputs = (counters.queuedInputBufferCount + counters.skippedInputBufferCount).toLong()
        // Without a decoder the watch starts anew, except while the decoder of its restart is set up
        // (on a slow software decoder that takes a few renders): the count and its clock go on. So the
        // watch gets [shown] and the decoder apart, not [watching], which is false without a decoder
        // (VideoRepairE2eTest, aDecoderThatIsSlowToSetUpAfterARestartKeepsTheCount). Likewise the wait
        // of the player (the renderer is not started then) goes apart: one shorter than
        // VideoStallWatch.SHORTEST_BUFFERING is no event (N8), and the schedule goes on after it.
        val action = stallWatch.next(
            now,
            shown,
            frames.toLong(),
            inputs,
            isSourceReady(),
            decoderRunning = codec != null,
            playerWaiting = !started,
        )
        watchPicture(now, frames)
        when (action) {
            VideoStallAction.RESTART_DECODER -> restartDecoder(now)
            VideoStallAction.RECOVERED -> {
                log(
                    "video moves again on ${where()}, ${stallWatch.recoveryMs} ms after " +
                        "video decoder restart or try ${stallWatch.restartsBeforeRecovery}",
                )
                notFailing()
            }
            VideoStallAction.GIVE_UP -> {
                runCatching { releaseCodec() }
                // The watch rests the decoder; on the tap that ends the picture until the tap goes.
                if (tap != null) breakTap("no frame from the video decoder: ${stallWatch.offBecause}")
                rest(now)
            }
            VideoStallAction.NONE -> Unit
        }
        if (tap != null && watching && PictureSchedule.decoderStalled(stallWatch.sinceLastFrameMs(now), videoWaiting = true)) {
            breakTap("no frame from the video decoder for ${PictureSchedule.DECODER_STALL_LIMIT.inWholeSeconds} s")
        }
    }

    /**
     * The age of the picture on the screen, whatever stopped it: no video comes in at all (which
     * the stall watch rightly leaves alone, as a new decoder would get nothing either), video that
     * gives no frame, a new decoder without a key frame, or a decoder that failed and rests until its
     * next try (issue #180; [failingChanged] then gives the notice its words). Watched only while
     * the screen shows the picture and the player plays: not on Media3's placeholder (no output of
     * the screen), not with the decoder off by design (the background, sound alone), not on the
     * picture surface (whose pictures carry their time), and not before the session first played.
     * A wait of the player shorter than [VideoStallWatch.SHORTEST_BUFFERING] is no event (N8): the
     * clock runs on through it and the notice stays, but a new notice comes only while the player
     * plays; a longer wait ([VideoStallWatch.buffering]) ends the watch, as before
     * ([OldPictureWatch]). Asked after the stall watch, which times the wait.
     */
    private fun watchPicture(now: Long, frames: Int) {
        val started = state == Renderer.STATE_STARTED
        val shown = startedInSession && tap == null && appliedOutput != null && decodingWanted()
        val counters = decoderCounters
        when (pictureWatch.next(now, shown, started, stallWatch.buffering(now), frames.toLong())) {
            OldPictureChange.MOVED -> markMove()
            OldPictureChange.MOVES_AGAIN -> {
                log("the picture on the screen moves again after ${pictureWatch.stoodForMs / MS_PER_S} s")
                pictureOldChanged(false)
                markMove()
            }
            OldPictureChange.OLD -> {
                val inputs = videoIn() - inputsAtMove
                log(
                    "no new picture on the screen for ${PICTURE_OLD_AFTER_MS / MS_PER_S} s while the sound plays " +
                        "(${if (inputs > 0) "$inputs video buffers came in" else "no video came in"}, " +
                        "${counters.droppedBufferCount - droppedAtMove} frames dropped late, " +
                        "decoder ${if (codec != null) "running" else "not set up"}): the screen says the picture is not up to date",
                )
                // After the line, as with the return: whoever sees the notice finds its reason in the log.
                pictureOldChanged(true)
            }
            OldPictureChange.ENDED -> pictureOldChanged(false)
            OldPictureChange.NONE -> Unit
        }
    }

    private fun markMove() {
        inputsAtMove = videoIn()
        droppedAtMove = decoderCounters.droppedBufferCount
    }

    /** Video buffers that reached the renderer so far: given to the decoder, skipped or dropped. */
    private fun videoIn(): Long = decoderCounters.let {
        it.queuedInputBufferCount.toLong() + it.skippedInputBufferCount + it.droppedInputBufferCount
    }

    private fun notWatchingPicture() {
        if (pictureWatch.end()) pictureOldChanged(false)
    }

    /**
     * The decoder goes; the next render sets up a new one, which skips to the next key frame.
     *
     * The release goes to the decoders' worker ([OffThreadCodecFactory]); the playback thread waits
     * for it at most its share of the budget for decoder waits (issue #217), and a release that
     * hangs holds only the worker. What bounds the releases themselves is their number:
     * [VideoStallWatch] gives up after [VideoStallWatch.MAX_RESTARTS_IN_A_ROW] restarts without a
     * frame, and the tries after that back off to one every [VideoStallWatch.LONGEST_REST].
     */
    private fun restartDecoder(now: Long) {
        val stoodMs = stallWatch.sinceLastFrameMs(now)
        val keyFramesSince = keyFrames.get() - keyFramesAtFrame
        FrameProbe.add("restartDecoder")
        runCatching { releaseCodec() }
        mendedInSession = true
        restarts.incrementAndGet()
        log(
            "video stood still on ${where()} for ${stoodMs / MS_PER_S} s while playing, with video coming in " +
                "($keyFramesSince key frames since the last frame): video decoder restarted, " +
                "from the next key frame (restart ${stallWatch.restarts}), the sound plays on",
        )
    }

    private fun where(): String = if (tap != null) "the picture surface" else "the screen"

    /**
     * F5a, issue #180: the decoder was released and rests ([VideoStallWatch.offBecause] says why);
     * the sound plays on. On the screen the next try follows when it is due ([retryIfDue]).
     */
    private fun rest(now: Long) {
        // Logged once per rest: a decoder that rests already does not fail again.
        if (decoderOff != null) return
        val reason = stallWatch.offBecause ?: return
        mendedInSession = true
        decoderOff = reason
        failing()
        val onScreen = tap == null && playerOutput != null
        val restMs = stallWatch.nextTryInMs(now)
        val next = if (onScreen) "next try in ${(restMs + MS_PER_S - 1) / MS_PER_S} s" else "next try once the screen shows the picture"
        val line = "video decoder off: $reason; $next; the sound plays on"
        // Issue #180: once the rests are long, a decoder that fails all night would fill the log
        // with the same lines. Logged then only when the cause changes, and every tenth time.
        val longRests = onScreen && restMs >= VideoStallWatch.LONGEST_REST.inWholeMilliseconds
        if (!longRests) {
            quiet = false
            lastLoggedOff = reason
            log(line)
            return
        }
        if (!quiet) {
            quiet = true
            offsNotLogged = 0
            lastLoggedOff = reason
            log("$line; from now on such lines only when the cause changes and every $QUIET_EVERY tries (try ${stallWatch.tries})")
            return
        }
        // The rest grew to [VideoStallWatch.LONG_REST]: told once, whatever the count.
        val longRestBegins = restMs > VideoStallWatch.LONGEST_REST.inWholeMilliseconds && !toldLongRest
        if (longRestBegins) toldLongRest = true
        // Every [QUIET_EVERY]th line is logged: the [QUIET_EVERY] - 1 before it were not.
        if (reason != lastLoggedOff || longRestBegins || offsNotLogged + 1 >= QUIET_EVERY) {
            val longer = if (longRestBegins) {
                "; after ${stallWatch.triesInFront} tries since the app came to the front, " +
                    "the rests are now ${VideoStallWatch.LONG_REST.inWholeMinutes} min"
            } else {
                ""
            }
            log("$line (try ${stallWatch.tries} since the last frame; $offsNotLogged like it not logged)$longer")
            lastLoggedOff = reason
            offsNotLogged = 0
        } else {
            offsNotLogged++
        }
    }

    /** The decoder failed, rests or hangs at its set-up; see [failingChanged]. */
    private fun failing() {
        if (failing) return
        failing = true
        failingChanged(true)
    }

    /** A frame came, or the session ended: the decoder no longer fails. */
    private fun notFailing() {
        quiet = false
        if (!failing) return
        failing = false
        failingChanged(false)
    }

    private fun breakTap(reason: String) {
        runCatching { releaseCodec() }
        if (!tapBroken) {
            tapBroken = true
            tapFailed(reason)
        }
    }

    companion object {
        const val MSG_RELEASE_DECODER_IF_UNWANTED = MSG_CUSTOM_BASE + 1

        /** F11a: the payload is the [FrameTap] for the background, or null to end it. */
        const val MSG_SET_FRAME_TAP = MSG_CUSTOM_BASE + 2

        /** F5a, issue #180: the app came to the front; a decoder that rests is tried at once. */
        const val MSG_RETRY_IF_OFF = MSG_CUSTOM_BASE + 3

        /**
         * Far above the few input buffers a decoder has, and small: MediaCodec keeps a bit per index
         * it saw, and a huge one makes it allocate hundreds of megabytes.
         */
        private const val NO_SUCH_INPUT_BUFFER = 1_000

        private const val MS_PER_S = 1_000

        /** Logcat tag of the line of the tests' decoder hook; no other line goes to logcat from here. */
        private const val LOG_TAG = "GatedVideoRenderer"

        /** Causes of an error looked at for its description. */
        private const val MAX_CAUSES = 10

        /** Issue #180: once the rests are long, every this many failures of the same cause are logged. */
        const val QUIET_EVERY = 10

        /** A set-up of a decoder that runs longer than this is told and counts as failing. */
        private const val SETUP_HANGS_MS = 5_000L

        /** See noteNotReady(). */
        private const val NOT_READY_LOG_INTERVAL_MS = 5_000L

        /**
         * F5a: a picture on the screen without a new frame for this long is no longer shown as live:
         * longer than the first decoder restart (6 s) and a key frame after it, far longer than
         * between two frames of a camera at a low frame rate.
         */
        const val PICTURE_OLD_AFTER_MS = 15_000L
    }
}
