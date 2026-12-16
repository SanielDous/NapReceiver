package io.github.sanieldous.napreceiver.core.video

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What the video renderer does on a render; see [VideoStallWatch.next]. */
public enum class VideoStallAction {
    NONE,

    /** The picture stood still too long: the decoder goes, and a new one starts with the next key frame. */
    RESTART_DECODER,

    /** A frame came again after one or more restarts; [VideoStallWatch.restartsBeforeRecovery] says how many. */
    RECOVERED,
}

/**
 * F5a, issues #140 and #116: notices a picture that stands still while the stream plays, so that
 * the video renderer can mend it without touching the sound.
 *
 * The renderer asks on each of its renders. It is [watching] while the player plays (so the sound
 * runs), the decoder is wanted and the frames have somewhere to go (the screen or the picture
 * surface). [frames] are the frames it has drawn so far; any change, also back to fewer with a new
 * session, is a frame. Video waits for the decoder if it took some in since the last frame
 * ([inputs], the buffers it took so far) or the player holds some for it ([sourceReady]): a stream
 * that sends no video for a while gives it nothing to draw, and that is no stall.
 *
 * Without a frame for [firstRestartAfter], the decoder is restarted; a new decoder begins with the
 * next key frame. If that brings no frame either, the next restart follows after [retryAfter], and
 * each one after that waits twice as long as the one before, up to [longestWait]. There is no
 * other remedy and no end to it: a reconnect would interrupt the sound, and the video is never
 * worth that. The clock and the count start anew whenever the renderer is not [watching].
 *
 * [sinceLastFrameMs] is the time since the last frame, which restarts do not reset; the picture
 * surface gives up on it after [io.github.sanieldous.napreceiver.core.picture.PictureSchedule.DECODER_STALL_LIMIT].
 */
public class VideoStallWatch(
    private val firstRestartAfter: Duration = FIRST_RESTART_AFTER,
    private val retryAfter: Duration = RETRY_AFTER,
    private val longestWait: Duration = LONGEST_WAIT,
) {
    private var lastFrameAtMs: Long? = null
    private var lastRestartAtMs: Long? = null
    private var lastFrames: Long? = null
    private var inputsAtMark = 0L

    /** Restarts since the last frame. */
    public var restarts: Int = 0
        private set

    /** The restarts it took, when [next] last said [VideoStallAction.RECOVERED]. */
    public var restartsBeforeRecovery: Int = 0
        private set

    /** The time from the last restart to the frame, when [next] last said [VideoStallAction.RECOVERED]. */
    public var recoveryMs: Long = 0
        private set

    /** Time since the last frame, or since the watch began; 0 while not watching. */
    public fun sinceLastFrameMs(nowMs: Long): Long = lastFrameAtMs?.let { nowMs - it } ?: 0

    public fun next(nowMs: Long, watching: Boolean, frames: Long, inputs: Long, sourceReady: Boolean): VideoStallAction {
        if (!watching) {
            reset()
            return VideoStallAction.NONE
        }
        val previous = lastFrames
        lastFrames = frames
        if (previous == null || lastFrameAtMs == null) {
            lastFrameAtMs = nowMs
            inputsAtMark = inputs
            return VideoStallAction.NONE
        }
        if (frames != previous) {
            lastFrameAtMs = nowMs
            inputsAtMark = inputs
            val restarted = restarts
            val restartAt = lastRestartAtMs
            restarts = 0
            lastRestartAtMs = null
            if (restarted == 0 || restartAt == null) return VideoStallAction.NONE
            restartsBeforeRecovery = restarted
            recoveryMs = nowMs - restartAt
            return VideoStallAction.RECOVERED
        }
        if (inputs == inputsAtMark && !sourceReady) {
            // Nothing to draw, so nothing stands still; the clock starts when video comes again.
            lastFrameAtMs = nowMs
            lastRestartAtMs = null
            return VideoStallAction.NONE
        }
        val since = maxOf(lastFrameAtMs ?: nowMs, lastRestartAtMs ?: Long.MIN_VALUE)
        if (nowMs - since < waitBefore(restarts).inWholeMilliseconds) return VideoStallAction.NONE
        restarts++
        lastRestartAtMs = nowMs
        inputsAtMark = inputs
        return VideoStallAction.RESTART_DECODER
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

    private fun reset() {
        lastFrameAtMs = null
        lastRestartAtMs = null
        lastFrames = null
        restarts = 0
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
    }
}
