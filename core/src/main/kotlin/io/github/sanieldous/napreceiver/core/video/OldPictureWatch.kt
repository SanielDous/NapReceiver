package io.github.sanieldous.napreceiver.core.video

/** What the renderer does on a render; see [OldPictureWatch.next]. */
public enum class OldPictureChange {
    NONE,

    /** A frame came (or the watch began): the renderer notes its counts from here. */
    MOVED,

    /** A frame came after the picture was told as old: the notice goes; noted from here as [MOVED]. */
    MOVES_AGAIN,

    /** No frame for the time given: the home screen says that the picture is not up to date. */
    OLD,

    /** The watch ended while the picture was told as old: the notice goes. */
    ENDED,
}

/**
 * F5a: the age of the picture on the screen, whatever stopped it, for the video renderer. It
 * is watched while the screen shows the picture ([shown]) and the player plays. A wait of the player
 * shorter than [VideoStallWatch.SHORTEST_BUFFERING] is no event (N8, an interpretation the owner
 * confirmed on 30.12.2026, #264 and #389): the clock runs on and a notice stays; but a new notice
 * is told only while the player plays ([started]), never in the first second of what may become a
 * real buffering.
 * A wait of that length or more ([buffering]) ends the watch, as anything else that is not
 * [shown] does.
 */
public class OldPictureWatch(private val oldAfterMs: Long) {
    /** The picture is told as old. */
    public var old: Boolean = false
        private set

    /** Since when the picture stands, while watched. */
    public var stoodSinceMs: Long = 0L
        private set

    /** How long the picture had stood, when [next] last said [OldPictureChange.MOVES_AGAIN]. */
    public var stoodForMs: Long = 0L
        private set

    private var framesAtMove: Long? = null

    public fun next(nowMs: Long, shown: Boolean, started: Boolean, buffering: Boolean, frames: Long): OldPictureChange {
        if (!shown || (!started && buffering)) return if (end()) OldPictureChange.ENDED else OldPictureChange.NONE
        val atMove = framesAtMove
        if (atMove == null || frames != atMove) {
            val wasOld = old && atMove != null
            if (wasOld) stoodForMs = nowMs - stoodSinceMs
            old = false
            framesAtMove = frames
            stoodSinceMs = nowMs
            return if (wasOld) OldPictureChange.MOVES_AGAIN else OldPictureChange.MOVED
        }
        if (!old && started && nowMs - stoodSinceMs >= oldAfterMs) {
            old = true
            return OldPictureChange.OLD
        }
        return OldPictureChange.NONE
    }

    /** The watch ends (also with the session): true if the picture was told as old, so the notice goes. */
    public fun end(): Boolean {
        framesAtMove = null
        stoodSinceMs = 0L
        val wasOld = old
        old = false
        return wasOld
    }
}
