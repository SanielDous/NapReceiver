package io.github.sanieldous.napreceiver.core.video

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What the service does about a picture that stands on the screen; see [PictureRepair.next]. */
public enum class PictureRepairStep {
    NONE,

    /** Reconnect now, the way a renewal does (F5b): a new session brings new video. */
    RECONNECT,

    /**
     * The picture is old long enough for a reconnect, but the last one for the picture brought no
     * frame: no further one until the picture has moved again. Said once for each such time.
     */
    HELD,

    /**
     * The picture is old long enough for a reconnect, but no video arrives at all on the open
     * connection: a new one would get none either, and could not even start to play (Media3 counts
     * the buffered time of a session by its slowest track). No reconnect; said once for each time
     * the picture stands.
     */
    NO_VIDEO,
}

/**
 * F5a: the screen shows the last frame of the video for as long as no new one comes. Once the
 * session played, the video never holds the sound (sound first), so nothing stops when the video
 * does, and an old picture would stand there as if it were live: a sleeping child shown as live
 * who may have woken. So the age of the picture on the screen is watched, whatever made it stop:
 * no video data at all (the camera's video track died while its sound lives), data that gives no
 * frame (a stuck decoder, the times of the video fallen back after 13 h, F5b), or a new decoder
 * that never got a key frame.
 *
 * The video renderer says how long the picture has stood while the screen shows it and the player
 * plays ([OLD_AFTER] makes it old, and the home screen says so). The decoder restarts of
 * [VideoStallWatch] come first (6 and 16 s), for data that gives no frame. A picture that stands
 * for [reconnectAfter] gets a new connection, the way the renewal of F5b reconnects: about a second
 * without sound, no outage. Only while video arrives on the open connection but gives no frame: with
 * no video at all, a new connection would get none either, and a session whose video track stays
 * empty never starts to play, which would turn working sound into an outage. Bounded: if that brought no frame (the camera sends no video on a new
 * session either), none follows until the picture has moved again, and never two within
 * [minimumGap]. The service asks only while a renewal would be allowed: a working connection, no
 * alarm, no change under way, data and sound flowing.
 *
 * Not thread-safe; the caller passes a monotonic time.
 */
public class PictureRepair(
    private val reconnectAfter: Duration = RECONNECT_AFTER,
    private val minimumGap: Duration = MINIMUM_GAP,
) {
    private var lastReconnectAtMs: Long? = null
    private var framesAtReconnect = 0L
    private var heldSaid = false
    private var noVideoSaid = false

    /**
     * Once a tick. [stoodMs]: how long the picture on the screen has not moved while it is shown
     * and the player plays, null while that is not so. [shownFrames]: the frames shown so far in
     * this run, on the screen or the picture surface. [videoArriving]: whether video arrived on the
     * open connection just now, given to the decoder or waiting for it. [allowed]: whether a
     * reconnect may come now.
     */
    public fun next(
        nowMs: Long,
        stoodMs: Long?,
        shownFrames: Long,
        videoArriving: Boolean,
        allowed: Boolean,
    ): PictureRepairStep {
        val last = lastReconnectAtMs
        val movedSince = last == null || shownFrames > framesAtReconnect
        if (movedSince) heldSaid = false
        if (stoodMs == null || stoodMs < reconnectAfter.inWholeMilliseconds) noVideoSaid = false
        if (stoodMs == null || stoodMs < reconnectAfter.inWholeMilliseconds || !allowed) return PictureRepairStep.NONE
        if (!videoArriving) {
            if (noVideoSaid) return PictureRepairStep.NONE
            noVideoSaid = true
            return PictureRepairStep.NO_VIDEO
        }
        if (!movedSince) {
            if (heldSaid) return PictureRepairStep.NONE
            heldSaid = true
            return PictureRepairStep.HELD
        }
        if (last != null && nowMs - last < minimumGap.inWholeMilliseconds) return PictureRepairStep.NONE
        lastReconnectAtMs = nowMs
        framesAtReconnect = shownFrames
        return PictureRepairStep.RECONNECT
    }

    public companion object {
        /**
         * The picture counts as old: longer than the first decoder restart (6 s) and a key frame
         * after it, far longer than between two frames of a camera at a low frame rate. A camera
         * that shows fewer than one frame in this time is told as old as well.
         */
        public val OLD_AFTER: Duration = 15.seconds

        /** After the decoder restarts at 6, 16 and 36 s; long enough that a short gap of the video never costs sound. */
        public val RECONNECT_AFTER: Duration = 60.seconds

        /** Never two reconnects for the picture closer than this. */
        public val MINIMUM_GAP: Duration = 10.minutes
    }
}
