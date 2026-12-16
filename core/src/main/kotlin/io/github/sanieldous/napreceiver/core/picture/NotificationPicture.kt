package io.github.sanieldous.napreceiver.core.picture

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * F11a: what decides whether the notification may show a picture of the camera right now.
 *
 * - [working]: the connection stands and nothing alarms: an old picture beside "connecting", an
 *   outage or an alarm would suggest that all is well.
 * - [inBackground]: the app is not on screen. In front, the app shows the live picture itself.
 * - [locked]: the screen is off or the lock screen shows.
 * - [lockScreenAllowed]: the user chose to see the picture on the lock screen as well.
 */
public data class PictureConditions(
    val working: Boolean,
    val inBackground: Boolean,
    val locked: Boolean,
    val lockScreenAllowed: Boolean,
) {
    /** A picture may be taken and shown. */
    public val allowed: Boolean
        get() = working && inBackground && (lockScreenAllowed || !locked)

    /** Why no picture may be taken now, for the diagnostic log; null if one may. */
    public val heldBackBy: String?
        get() = when {
            !working -> "no working connection"
            !inBackground -> "the app is in front"
            !lockScreenAllowed && locked -> "the screen is off or locked"
            else -> null
        }
}

/** F11a: what the service does on its tick; see [PictureSchedule.next]. */
public enum class PictureAction {
    NONE,
    TAKE,

    /** No video for [PictureSchedule.NO_VIDEO_LIMIT]: the picture is off for the run. */
    GIVE_UP,
}

/**
 * F11a: when the service takes a still picture of the stream for the notification, and whether the
 * notification shows the one it has. One instance belongs to one run of monitoring.
 *
 * A picture is taken about every [interval]. One that is older than [staleAfter] is no longer
 * shown, nor one taken before the conditions last stopped allowing it: after an outage, with the
 * app in front or on the lock screen, the picture goes and a fresh one is taken once it is allowed
 * again, but never sooner than [minimumGap] after the previous attempt, so that a screen switched
 * on and off does not make the service take a picture every time.
 *
 * A failure switches the picture off ([failed]). One that does not touch the sound (no frame in
 * time, a decoder without frames, no surface, an image that cannot be read, no video size) lets it
 * come back the next time the app goes to the background ([rearm]); so does opening and leaving the
 * app after a night in which the picture went (issue #116). One that held up or stopped the sound
 * (the player waited for the video, or the video decoder's error reached the player) keeps it off
 * for the run ([offForRun]), and so do [MAX_FAILED_REARMS] times that the picture came back and
 * failed again before a picture was taken.
 */
public class PictureSchedule(
    private val interval: Duration = INTERVAL,
    private val staleAfter: Duration = STALE_AFTER,
    private val minimumGap: Duration = MINIMUM_GAP,
) {
    private var lastAttemptAtMs: Long? = null
    private var takenAtMs: Long? = null

    /** A picture failed; none is taken or shown until [rearm], or the next start. */
    public var failed: Boolean = false
        private set

    /** The picture stays off until the next start: [rearm] does nothing. */
    public var offForRun: Boolean = false
        private set

    /** Times the picture came back by [rearm] and failed again before a picture was taken. */
    public var failedRearms: Int = 0
        private set

    /** Times the picture came back by [rearm] in this run. */
    public var rearms: Int = 0
        private set

    /** Came back by [rearm], and no picture since. */
    private var rearmedWithoutPicture = false

    /** Whether a picture is to be taken now. */
    public fun due(nowMs: Long, conditions: PictureConditions): Boolean {
        if (failed || !conditions.allowed) return false
        val last = lastAttemptAtMs ?: return true
        val wait = if (takenAtMs == null) minOf(interval, minimumGap) else interval
        return nowMs - last >= wait.inWholeMilliseconds
    }

    /** A picture is being taken. */
    public fun attempted(nowMs: Long) {
        lastAttemptAtMs = nowMs
    }

    private var withoutVideoSinceMs: Long? = null

    /**
     * What the service does on its tick, once a second, while the picture is on and no picture is
     * under way ([busy] false) or one is ([busy] true).
     *
     * - [video]: what the stream has to take a picture of.
     *
     * Pictures need a video size. Without one, while pictures are allowed and video is expected,
     * the clock of [NO_VIDEO_LIMIT] runs; it starts again whenever pictures are not allowed (an
     * outage, the app in front, the lock screen) or the video is there.
     */
    public fun next(nowMs: Long, conditions: PictureConditions, video: Video, busy: Boolean): PictureAction {
        if (failed) return PictureAction.NONE
        if (!conditions.allowed || video != Video.MISSING) withoutVideoSinceMs = null
        if (busy || !conditions.allowed) return PictureAction.NONE
        return when (video) {
            // A camera that sends sound alone in the background (F10b): no picture, and no failure.
            Video.NOT_EXPECTED -> PictureAction.NONE
            Video.MISSING -> {
                val since = withoutVideoSinceMs ?: nowMs.also { withoutVideoSinceMs = it }
                if (nowMs - since >= NO_VIDEO_LIMIT.inWholeMilliseconds) PictureAction.GIVE_UP else PictureAction.NONE
            }
            Video.THERE -> if (due(nowMs, conditions)) PictureAction.TAKE else PictureAction.NONE
        }
    }

    /** What the stream has to take a picture of. */
    public enum class Video {
        /** A video track with its size. */
        THERE,

        /** No video size, though one is expected. */
        MISSING,

        /** The session asks for the sound alone (F10b). */
        NOT_EXPECTED,
    }

    /** A picture was taken at [nowMs]. */
    public fun taken(nowMs: Long) {
        if (failed) return
        takenAtMs = nowMs
        rearmedWithoutPicture = false
    }

    /**
     * Taking a picture failed. [threatensSound]: the failure held up or stopped the sound, and the
     * picture stays off for the run; otherwise it may come back with [rearm]. Such a failure counts
     * also while the picture is already off for a harmless one: it then stays off for the run.
     */
    public fun fail(threatensSound: Boolean = true) {
        if (failed) {
            if (threatensSound) offForRun = true
            return
        }
        failed = true
        takenAtMs = null
        if (rearmedWithoutPicture) {
            rearmedWithoutPicture = false
            failedRearms++
        }
        if (threatensSound || failedRearms >= MAX_FAILED_REARMS) offForRun = true
    }

    /**
     * The app went to the background: a picture that failed without touching the sound comes back,
     * unless it is off for the run. True if it came back; the next picture is due at once.
     */
    public fun rearm(): Boolean {
        if (!failed || offForRun) return false
        failed = false
        lastAttemptAtMs = null
        withoutVideoSinceMs = null
        rearmedWithoutPicture = true
        rearms++
        return true
    }

    /**
     * Whether the notification shows the picture now. The conditions are to be passed whenever
     * they may have changed: a picture they do not allow is dropped for good.
     */
    public fun shows(nowMs: Long, conditions: PictureConditions): Boolean {
        val taken = takenAtMs ?: return false
        if (failed || !conditions.allowed || nowMs - taken > staleAfter.inWholeMilliseconds) {
            takenAtMs = null
            return false
        }
        return true
    }

    public companion object {
        /**
         * The second line of defence, at the start of a wait of the player while the picture is
         * on. In the background the video renderer counts as ready at all times ([tapOn]); if it
         * said it was not ready all the same ([videoReady] false), the player waits for the
         * video and the sound stops with it, so the picture goes at once, at the first such wait.
         */
        public fun waitIsTheVideos(tapOn: Boolean, videoReady: Boolean): Boolean = tapOn && !videoReady

        /**
         * The same, for any cause the design did not foresee: the camera's data came in through a
         * window of [WAIT_CHECK] and went on coming for [DATA_FLOW] after it, the connection
         * stands, and the player still waits ([stillWaiting]). A wait for the network ends by
         * itself once the data comes in, or has no data; a lost connection is the watchdog's
         * business. Any such wait while the picture is on ends it, the first one.
         *
         * [bytes] are the byte counts of the camera's data, taken every [WAIT_LOOK] since the wait
         * began, oldest first; the service looks again as long as the player waits, so the two
         * windows slide along with the wait: a wait whose first second had no data (a gap of the
         * Wi-Fi) is judged from the moment the data comes back. Data that only came back just
         * before a look is no proof: the player needs half a second of media before it plays
         * again (its rebuffer threshold). So the data must have come in already in the first
         * window, and the player had all of [DATA_FLOW] to resume.
         */
        public fun waitWithDataArriving(stillWaiting: Boolean, connected: Boolean, bytes: List<Long>): Boolean {
            if (!stillWaiting || !connected || bytes.size < WAIT_SAMPLES) return false
            val end = bytes.last()
            val check = bytes[bytes.size - 1 - LOOKS_IN_FLOW]
            val start = bytes[bytes.size - WAIT_SAMPLES]
            return check > start && end > check
        }

        /** The first window of [waitWithDataArriving]. */
        public val WAIT_CHECK: Duration = 1.seconds

        /** How often the service takes the byte count while the player waits. */
        public val WAIT_LOOK: Duration = 500.milliseconds

        private val LOOKS_IN_FLOW: Int get() = (DATA_FLOW / WAIT_LOOK).toInt()

        /** The byte counts [waitWithDataArriving] needs: both windows, and their start. */
        public val WAIT_SAMPLES: Int get() = ((WAIT_CHECK + DATA_FLOW) / WAIT_LOOK).toInt() + 1

        /**
         * The second window of [waitWithDataArriving]: three times the half second of media the
         * player needs to play again, so that data back at the very end of the first window has
         * time to end a wait for the network. Together with [WAIT_CHECK] shorter than the
         * shortest detection time of 3 s.
         */
        public val DATA_FLOW: Duration = 1500.milliseconds

        /**
         * A video decoder in the background that gives no frame for [DECODER_STALL_LIMIT] while
         * video waits for it ([videoWaiting]) is stuck: it goes, and the picture with it. The video
         * of a whole night would gather in memory otherwise. The limit leaves room for a camera
         * with a key frame only every few seconds, after which a new decoder gives its first frame.
         */
        public fun decoderStalled(sinceLastFrameMs: Long, videoWaiting: Boolean): Boolean =
            videoWaiting && sinceLastFrameMs >= DECODER_STALL_LIMIT.inWholeMilliseconds

        public val DECODER_STALL_LIMIT: Duration = 20.seconds

        /** Times the picture may come back by [rearm] and fail again before it stays off for the run. */
        public const val MAX_FAILED_REARMS: Int = 3

        /** About once a minute (issue #17). */
        public val INTERVAL: Duration = 1.minutes

        /** A picture older than this would tell of a time that is long past. */
        public val STALE_AFTER: Duration = 2.minutes

        /** The least time between two pictures, also when the last one was dropped. */
        public val MINIMUM_GAP: Duration = 15.seconds

        /**
         * How long a picture may take from the request to the frame. Nothing waits for it, the
         * decoder draws into the picture surface anyway; it covers the key frame that a new
         * session or a new decoder starts with.
         */
        public val CAPTURE_TIMEOUT: Duration = 10.seconds

        /**
         * Connected in the background for this long without a video size to take a picture of,
         * the picture is off for the run: the decoder would run all night for nothing.
         */
        public val NO_VIDEO_LIMIT: Duration = 30.seconds

        /** The widest picture, in pixels. Wider frames are scaled down. */
        public const val MAX_WIDTH: Int = 640

        /** The step in both directions that brings a frame of [width] pixels to at most [MAX_WIDTH]. */
        public fun scaleStep(width: Int): Int = if (width <= MAX_WIDTH) 1 else (width + MAX_WIDTH - 1) / MAX_WIDTH
    }
}
