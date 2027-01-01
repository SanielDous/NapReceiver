package io.github.sanieldous.napreceiver.core.video

/** What [SoundFirstStart.next] answers when the player asks whether a session may start to play. */
public enum class StartAnswer {
    /** Not yet: wait. */
    WAIT,

    /** Every track has buffered what the player's own rule asks for: start, as Media3 would. */
    BUFFERED,

    /**
     * Not every track has buffered that much, but every renderer has been ready for
     * [SoundFirstStart.longestWaitMs]: start on the sound, the picture joins when it comes.
     */
    WITHOUT_THE_PICTURE,
}

/**
 * F5, issue #280 and step B of issue #179 (decision of 23.12.2026): a new session never waits for
 * its picture. Media3 starts a session only once every track has buffered its share
 * (`bufferForPlaybackMs`): it counts the buffer as the least of all tracks. A video track buffers
 * nothing until its first key frame, and nothing at all when Media3 does not take the camera's key
 * frames for such (H.265 with CRA key frames, #280) or the camera sends no picture (#179). The
 * sound would then wait for the next key frame, or for ever.
 *
 * The player asks this rule only while every renderer is ready (the audio renderer has sound at
 * hand; the video renderer counts as ready before its first frame, see GatedVideoRenderer). If the
 * player's own rule says yes, so does this one. Otherwise it waits at most [longestWaitMs] from the
 * first of an unbroken run of such questions and then starts all the same, so that the sound that
 * arrived meanwhile is the reserve that `bufferForPlaybackMs` would have given. A pause between two
 * questions longer than [ASK_GAP_MS] (a renderer was not ready in between) begins the run anew.
 *
 * Every wait that Media3 does not count as a rebuffer: the start of each session, and a wait after
 * a reset of the position or after Media3's own retry. A wait that began while the player played
 * ([rebuffering], READY to BUFFERING because a renderer ran dry) keeps the player's own rule
 * (issue #290). Nothing here touches the watchdog: an outage is seen from the data and the decoded
 * sound, never from the player's state.
 */
public class SoundFirstStart(public val longestWaitMs: Long = LONGEST_WAIT_MS) {

    /** When the present run of questions began; null outside one. */
    private var askedSinceMs: Long? = null
    private var lastAskedMs = 0L

    /**
     * The answer to the player at [nowMs]; [buffered] is the player's own answer (every track has
     * buffered its share), [rebuffering] whether the player waits after it played.
     */
    public fun next(nowMs: Long, buffered: Boolean, rebuffering: Boolean): StartAnswer {
        if (buffered || rebuffering) {
            askedSinceMs = null
            return if (buffered) StartAnswer.BUFFERED else StartAnswer.WAIT
        }
        val since = askedSinceMs?.takeIf { nowMs - lastAskedMs <= ASK_GAP_MS } ?: nowMs
        lastAskedMs = nowMs
        if (nowMs - since >= longestWaitMs) {
            askedSinceMs = null
            return StartAnswer.WITHOUT_THE_PICTURE
        }
        askedSinceMs = since
        return StartAnswer.WAIT
    }

    /** A new session (or none): the next question begins a new run. */
    public fun reset() {
        askedSinceMs = null
    }

    public companion object {
        /** As long as Media3's `bufferForPlaybackMs` of the app: the sound's reserve at the start. */
        public const val LONGEST_WAIT_MS: Long = 250L

        /** Media3 asks every 10 ms while it waits; a longer pause means a renderer was not ready. */
        public const val ASK_GAP_MS: Long = 100L
    }
}
