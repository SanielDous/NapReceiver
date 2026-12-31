package io.github.sanieldous.napreceiver.core.video

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What the video renderer does on a render; see [VideoStallWatch.next]. */
public enum class VideoStallAction {
    NONE,

    /** The picture stood still too long: the decoder goes, and a new one starts with the next key frame. */
    RESTART_DECODER,

    /**
     * A frame came again after one or more restarts or tries; [VideoStallWatch.restartsBeforeRecovery]
     * says how many.
     */
    RECOVERED,

    /**
     * Restarts did not help, too many were needed in this session, or a decoder tried after a
     * rest gave no frame ([VideoStallWatch.offBecause]): the decoder goes and rests, as after
     * [VideoStallWatch.failed]. No further action comes before [VideoStallWatch.retry] or
     * [VideoStallWatch.endSession].
     */
    GIVE_UP,
}

/**
 * F5a, issues #140, #116 and #180: one schedule for everything that brings the picture back
 * without touching the sound, so that the video renderer can mend it.
 *
 * **A picture that stands still.** The renderer asks on each of its renders. It is [watching]
 * while the player plays (so the sound runs), the decoder is wanted and the frames have somewhere
 * to go (the screen or the picture surface). [frames] are the frames it has drawn so far; any
 * change, also back to fewer with a new session, is a frame. Video waits for the decoder if it
 * took some in since the last frame ([inputs], the buffers it took so far) or the player holds
 * some for it ([sourceReady]): a stream that sends no video for a while gives it nothing to draw,
 * and that is no stall. Without a frame for [firstRestartAfter], the decoder is restarted; a new
 * decoder begins with the next key frame. If that brings no frame either, the next restart follows
 * after [retryAfter], and each one after that waits twice as long as the one before, up to
 * [longestWait]. After [maxRestartsInARow] restarts without a frame, or once a session needed
 * [maxRestartsPerSession] restarts in all, the watch gives up ([VideoStallAction.GIVE_UP]). The
 * clock and the count in a row start anew whenever the renderer is not [watching], when the
 * frames go to another output ([outputChanged]), and when the renderer has no decoder running
 * ([decoderRunning]) other than while the decoder of the watch's own restart is being set up. That
 * time counts toward the next wait, and the count stays, so that a slow set-up neither hides the
 * recovery nor keeps a decoder that stays stuck from the next restart or from giving up; a set-up
 * that never ends holds the watch for good (the renderer tells it as hanging). A decoder that came
 * only after a long set-up gets at least [firstRestartAfter] from its arrival before the next
 * restart or the end, room for a key frame.
 *
 * **A short wait of the player.** The player that waits ([playerWaiting], it buffers) is not
 * watched; but a wait shorter than [shortestBuffering] says nothing about the picture and is no
 * event (N8): the clock runs on, the count and its back-off stay, and no restart comes while it
 * lasts; the first render after it goes on with the schedule. Only a wait of [shortestBuffering]
 * or more counts as buffering ([buffering]) and starts the clock and the count anew, as anything
 * else that is not [watching] does at once. So short waits neither keep a decoder that stays stuck
 * from giving up nor bring restarts of their own; the renderer keeps the notice of an old picture
 * through them the same way.
 *
 * **A decoder that rests.** A decoder that failed ([failed]: an error of MediaCodec, at its set-up
 * or later) or that the watch gave up on rests: none runs. A reconnect would interrupt the sound,
 * and the video is never worth that; so the renderer tries a new decoder instead, once [retryDue]
 * says so, and only while the screen shows the picture (the app in front; the renderer decides).
 * The first try comes [firstTryAfter] after the decoder went, each further one waits twice as
 * long as the one before, up to [longestRest]: 3, 6, 12, 24, then every 30 s. Once the session
 * has used [maxRestartsPerSession] restarts and tries, every rest is [longestRest] long; after
 * [maxTriesInFront] tries since the app last came to the front ([tryAtOnce]), every rest is
 * [longRest] long, so that a decoder that fails all night is released a few times an hour, not a
 * hundred. A tried decoder that gives no frame while video comes in rests again
 * ([VideoStallAction.GIVE_UP]); it waits [retryAfter] for its first frame, each further try twice
 * as long as the one before (10, 20, 40 s, up to [longestWait]), so that a camera with rare key
 * frames is not locked out. One that fails rests again as well. The first frame ends it all: the
 * next rest begins at [firstTryAfter] again.
 *
 * [sinceLastFrameMs] is the time since the last frame, which restarts do not reset; the picture
 * surface gives up on it after [io.github.sanieldous.napreceiver.core.picture.PictureSchedule.DECODER_STALL_LIMIT].
 */
public class VideoStallWatch(
    private val firstRestartAfter: Duration = FIRST_RESTART_AFTER,
    private val retryAfter: Duration = RETRY_AFTER,
    private val longestWait: Duration = LONGEST_WAIT,
    private val maxRestartsInARow: Int = MAX_RESTARTS_IN_A_ROW,
    private val maxRestartsPerSession: Int = MAX_RESTARTS_PER_SESSION,
    private val firstTryAfter: Duration = FIRST_TRY_AFTER,
    private val longestRest: Duration = LONGEST_REST,
    private val maxTriesInFront: Int = MAX_TRIES_IN_FRONT,
    private val longRest: Duration = LONG_REST,
    private val shortestBuffering: Duration = SHORTEST_BUFFERING,
) {
    /** Tries since the session began or the app last came to the front ([tryAtOnce]). */
    public var triesInFront: Int = 0
        private set

    private var lastFrameAtMs: Long? = null
    private var lastRestartAtMs: Long? = null
    private var lastFrames: Long? = null
    private var inputsAtMark = 0L

    /** The watch restarted the decoder, and no new one has run since; see [next]. */
    private var awaitingNewDecoder = false

    /** When the decoder of the last restart first ran, until the next frame; see [next]. */
    private var newDecoderAtMs: Long? = null

    /** Since when the player waits, while it does; see [buffering]. */
    private var playerWaitsSinceMs: Long? = null

    /** When the decoder rests, when the next try is due; see [retryDue]. */
    private var tryAtMs = 0L

    /** When the running decoder was tried, while it has given no frame; null otherwise. */
    private var triedAtMs: Long? = null

    /** Restarts and tries in this session, until [endSession]. */
    public var sessionRestarts: Int = 0
        private set

    /** Why the decoder rests, or null while it runs or may run. */
    public var offBecause: String? = null
        private set

    /** Restarts since the last frame. */
    public var restarts: Int = 0
        private set

    /** Decoders tried after a rest since the last frame. */
    public var tries: Int = 0
        private set

    /** The running decoder is a try that has given no frame yet. */
    public val trying: Boolean
        get() = triedAtMs != null

    /** The restarts or tries it took, when [next] last said [VideoStallAction.RECOVERED]. */
    public var restartsBeforeRecovery: Int = 0
        private set

    /** The time from the last restart or try to the frame, when [next] last said [VideoStallAction.RECOVERED]. */
    public var recoveryMs: Long = 0
        private set

    /**
     * Whether the player has waited for [shortestBuffering] or more by [nowMs], as last told to
     * [next]: buffering in the sense of F5a. A shorter wait is not.
     */
    public fun buffering(nowMs: Long): Boolean =
        playerWaitsSinceMs?.let { nowMs - it >= shortestBuffering.inWholeMilliseconds } ?: false

    /** Time since the last frame, or since the watch began; 0 while not watching. */
    public fun sinceLastFrameMs(nowMs: Long): Long = lastFrameAtMs?.let { nowMs - it } ?: 0

    public fun next(
        nowMs: Long,
        watching: Boolean,
        frames: Long,
        inputs: Long,
        sourceReady: Boolean,
        decoderRunning: Boolean = true,
        playerWaiting: Boolean = false,
    ): VideoStallAction {
        playerWaitsSinceMs = if (playerWaiting) playerWaitsSinceMs ?: nowMs else null
        if (!watching || offBecause != null) {
            reset()
            return VideoStallAction.NONE
        }
        if (playerWaiting) {
            // N8: a short wait is no event; the schedule goes on after it. A long one starts it anew.
            if (buffering(nowMs)) reset()
            return VideoStallAction.NONE
        }
        if (!decoderRunning) {
            // The decoder of a restart is being set up: the watch waits for it, with its clock and count.
            if (!awaitingNewDecoder) reset()
            return VideoStallAction.NONE
        }
        if (awaitingNewDecoder) {
            awaitingNewDecoder = false
            newDecoderAtMs = nowMs
        }
        val previous = lastFrames
        lastFrames = frames
        if (previous == null || lastFrameAtMs == null) {
            lastFrameAtMs = nowMs
            inputsAtMark = inputs
            return VideoStallAction.NONE
        }
        if (frames != previous) return frame(nowMs, inputs)
        if (inputs == inputsAtMark && !sourceReady) {
            // Nothing to draw, so nothing stands still; the clock starts when video comes again.
            lastFrameAtMs = nowMs
            lastRestartAtMs = null
            newDecoderAtMs = null
            return VideoStallAction.NONE
        }
        val since = maxOf(lastFrameAtMs ?: nowMs, lastRestartAtMs ?: Long.MIN_VALUE)
        val wait = if (trying) tryWait(tries) else waitBefore(restarts)
        if (nowMs - since < wait.inWholeMilliseconds) return VideoStallAction.NONE
        // A decoder whose set-up took most of the wait is not released before it could get a key frame.
        val newDecoderAt = newDecoderAtMs
        if (newDecoderAt != null && nowMs - newDecoderAt < firstRestartAfter.inWholeMilliseconds) return VideoStallAction.NONE
        val giveUp = when {
            trying -> "the decoder tried again gave no frame in ${wait.inWholeSeconds} s"
            restarts >= maxRestartsInARow -> "$restarts restarts in a row brought no frame"
            sessionRestarts >= maxRestartsPerSession -> "$sessionRestarts restarts in this session"
            else -> null
        }
        if (giveUp != null) {
            rest(nowMs, giveUp)
            return VideoStallAction.GIVE_UP
        }
        restarts++
        sessionRestarts++
        lastRestartAtMs = nowMs
        inputsAtMark = inputs
        awaitingNewDecoder = true
        return VideoStallAction.RESTART_DECODER
    }

    private fun frame(nowMs: Long, inputs: Long): VideoStallAction {
        lastFrameAtMs = nowMs
        inputsAtMark = inputs
        val restarted = restarts
        val restartAt = lastRestartAtMs
        val tried = tries
        val triedAt = triedAtMs
        restarts = 0
        lastRestartAtMs = null
        newDecoderAtMs = null
        tries = 0
        triedAtMs = null
        val since = restartAt ?: triedAt
        if (since == null || restarted + tried == 0) return VideoStallAction.NONE
        restartsBeforeRecovery = restarted + tried
        recoveryMs = nowMs - since
        return VideoStallAction.RECOVERED
    }

    /** How long the watch waits for a frame after [done] restarts before the next one. */
    public fun waitBefore(done: Int): Duration {
        if (done == 0) return firstRestartAfter
        var wait = retryAfter
        repeat(done - 1) {
            wait *= 2
            if (wait >= longestWait) return longestWait
        }
        return minOf(wait, longestWait)
    }

    /** How long a decoder tried as try number [made] waits for its first frame: 10, 20, 40 s, up to [longestWait]. */
    public fun tryWait(made: Int): Duration = waitBefore(maxOf(made, 1))

    /**
     * How long the decoder rests before the next try, with [made] tries made since the last frame:
     * 3, 6, 12, 24, then 30 s; [longestRest] once the session has used all its restarts; [longRest]
     * after [maxTriesInFront] tries since the app came to the front.
     */
    public fun restBefore(made: Int): Duration {
        if (triesInFront >= maxTriesInFront) return longRest
        if (sessionRestarts >= maxRestartsPerSession) return longestRest
        var rest = firstTryAfter
        repeat(made) {
            rest *= 2
            if (rest >= longestRest) return longestRest
        }
        return minOf(rest, longestRest)
    }

    /**
     * The decoder failed at [nowMs] for [reason], such as an error of MediaCodec: it rests, and the
     * next try is due after [restBefore]. A decoder that rests already keeps its time.
     */
    public fun failed(nowMs: Long, reason: String) {
        if (offBecause != null) return
        rest(nowMs, reason)
    }

    private fun rest(nowMs: Long, reason: String) {
        offBecause = reason
        triedAtMs = null
        tryAtMs = nowMs + restBefore(tries).inWholeMilliseconds
        reset()
    }

    /** Milliseconds until the next try is due, while the decoder rests; 0 otherwise. */
    public fun nextTryInMs(nowMs: Long): Long = if (offBecause == null || tryAtMs <= nowMs) 0 else tryAtMs - nowMs

    /** Whether the decoder rests and its next try is due. */
    public fun retryDue(nowMs: Long): Boolean = offBecause != null && nowMs >= tryAtMs

    /**
     * The app came to the front: a decoder that rests is tried at once, not after the rest of its
     * time, and the count toward [longRest] starts anew.
     */
    public fun tryAtOnce() {
        triesInFront = 0
        if (offBecause != null) tryAtMs = Long.MIN_VALUE
    }

    /**
     * A decoder may run again at once, for another output (the picture surface of the
     * notification), with the restarts of a picture that stands still as for any decoder: no try.
     */
    public fun resume() {
        if (offBecause == null) return
        offBecause = null
        triedAtMs = null
        reset()
    }

    /**
     * A new decoder is tried at [nowMs], where it rested; false if it did not. It counts as a
     * restart of the session. A frame is [VideoStallAction.RECOVERED]; none for [retryAfter] while
     * video comes in, and it rests again.
     */
    public fun retry(nowMs: Long): Boolean {
        if (offBecause == null) return false
        offBecause = null
        reset()
        tries++
        triesInFront++
        sessionRestarts++
        triedAtMs = nowMs
        return true
    }

    /**
     * The frames go to another output with a decoder of its own (the screen or the picture
     * surface): its clock and the count in a row start anew, also while the decoder of a restart
     * was still being set up for the old output. A rest and the tries stay.
     */
    public fun outputChanged() {
        reset()
    }

    /** The session ended: the next one starts with no restarts, no tries and no rest. */
    public fun endSession() {
        reset()
        playerWaitsSinceMs = null
        sessionRestarts = 0
        offBecause = null
        tries = 0
        triesInFront = 0
        triedAtMs = null
    }

    private fun reset() {
        lastFrameAtMs = null
        lastRestartAtMs = null
        lastFrames = null
        restarts = 0
        awaitingNewDecoder = false
        newDecoderAtMs = null
    }

    public companion object {
        /**
         * Long enough for a key frame that a frame lost in the network leaves the decoder waiting
         * for (cameras send one every 1 to 4 seconds), short enough that a parent who looks sees
         * the picture move again soon.
         */
        public val FIRST_RESTART_AFTER: Duration = 6.seconds

        /** A new decoder needs a key frame; this gives it room for several. */
        public val RETRY_AFTER: Duration = 10.seconds

        public val LONGEST_WAIT: Duration = 5.minutes

        /** After 6, 16, 36 and 76 s without a frame; the watch gives up at 156 s. */
        public const val MAX_RESTARTS_IN_A_ROW: Int = 4

        /**
         * A picture that keeps freezing and coming back costs a release of a decoder each time; a
         * session that needs this many has something else wrong, and from then on each rest is
         * [LONGEST_REST] long.
         */
        public const val MAX_RESTARTS_PER_SESSION: Int = 10

        /**
         * A decoder that failed is tried again after this rest: a hardware decoder that another app
         * took is often free again within seconds, and a parent who looks sees the picture soon.
         */
        public val FIRST_TRY_AFTER: Duration = 3.seconds

        /** The tries back off to one every 30 s, which costs next to nothing. */
        public val LONGEST_REST: Duration = 30.seconds

        /** About ten minutes of tries (3, 9, 21, 45, 75 s, then every 30 s) with the app in front. */
        public const val MAX_TRIES_IN_FRONT: Int = 20

        /** After that a try every 5 minutes, until the app comes to the front again. */
        public val LONG_REST: Duration = 5.minutes

        /**
         * N8: an interruption shorter than this is acceptable and no event; a wait of the player
         * that long or longer is buffering (F5a, an interpretation the owner confirmed on
         * 30.12.2026, #264 and #389).
         */
        public val SHORTEST_BUFFERING: Duration = 1.seconds
    }
}
