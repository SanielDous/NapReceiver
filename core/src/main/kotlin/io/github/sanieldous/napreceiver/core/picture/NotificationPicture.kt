package io.github.sanieldous.napreceiver.core.picture

import kotlin.time.Duration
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
 * A failure, of whatever kind, switches the picture off for the run ([failed]).
 */
public class PictureSchedule(
    private val interval: Duration = INTERVAL,
    private val staleAfter: Duration = STALE_AFTER,
    private val minimumGap: Duration = MINIMUM_GAP,
) {
    private var lastAttemptAtMs: Long? = null
    private var takenAtMs: Long? = null

    /** A picture failed in this run; none is taken or shown until the next start. */
    public var failed: Boolean = false
        private set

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
        if (!failed) takenAtMs = nowMs
    }

    /** Taking a picture failed: no picture for the rest of the run. */
    public fun fail() {
        failed = true
        takenAtMs = null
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
         * Whether a wait of the player that began [sinceGiveBackMs] after the frames of the last
         * picture went back may be the picture's. In Media3 1.11.1 the renderer counts as ready
         * for [VIDEO_JOINING_TIME] after its output changed; a wait for the video can only begin
         * when that runs out, and then it does not end by itself. Earlier or later waits are the
         * network's. A picture under way ends after [CAPTURE_TIMEOUT], well before the joining
         * time runs out after the lend, so it has no window of its own.
         */
        public fun waitMayBeThePictures(sinceGiveBackMs: Long): Boolean =
            sinceGiveBackMs >= (VIDEO_JOINING_TIME - JOINING_MARGIN).inWholeMilliseconds &&
                sinceGiveBackMs <= WATCH_AFTER_CAPTURE.inWholeMilliseconds

        /** How much earlier than the joining time a wait counts, for the timing of the threads. */
        public val JOINING_MARGIN: Duration = 1.seconds

        /** About once a minute (issue #17). */
        public val INTERVAL: Duration = 1.minutes

        /** A picture older than this would tell of a time that is long past. */
        public val STALE_AFTER: Duration = 2.minutes

        /** The least time between two pictures, also when the last one was dropped. */
        public val MINIMUM_GAP: Duration = 15.seconds

        /**
         * How long the video renderer counts as ready after its output changed, before it has a
         * frame on the new one (Media3's default, set on the renderer by the service). Past it,
         * the player waits for the video, and the sound stops with it.
         */
        public val VIDEO_JOINING_TIME: Duration = 5.seconds

        /**
         * How long a picture may take from the switch of the output to the frame. Half the
         * joining time: the frames go back long before a decoder without a frame for the picture
         * could make the player wait.
         */
        public val CAPTURE_TIMEOUT: Duration = VIDEO_JOINING_TIME / 2

        /**
         * After the frames went back, the renderer joins its old output again and needs a frame
         * within the joining time. Until this much later, a wait of the player counts against
         * the picture.
         */
        public val WATCH_AFTER_CAPTURE: Duration = VIDEO_JOINING_TIME + 2.seconds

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
