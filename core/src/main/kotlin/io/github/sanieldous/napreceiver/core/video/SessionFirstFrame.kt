package io.github.sanieldous.napreceiver.core.video

/**
 * Issue #280, review of PR #304: to which session a rendered first frame belongs. The player
 * reports a frame on the main thread, after the playback thread drew it; a frame the old session
 * drew just before its stop can reach the main thread after the next session was set up. Since
 * a session plays without waiting for its first frame (F5), a change can begin before the old
 * session's first frame, and that frame was told as the new session's (big run 51523643807: "first
 * video frame on the screen" 5 ms into a change to the picture surface, and the new session's
 * first frame "after 7 ms"). A frame counts for the current session only if it was drawn after the
 * playback thread began that session, which it does behind the stop of the old one.
 */
public class SessionFirstFrame {

    /** When the playback thread began the current session; none yet while one is being set up. */
    @Volatile
    private var playbackSinceMs = Long.MAX_VALUE

    /** When the current session's first frame was reported; 0 if not yet. Main thread. */
    public var firstAtMs: Long = 0L
        private set

    /** Main thread, as a new session is set up: no frame is its own until its playback begins. */
    public fun sessionBegins() {
        firstAtMs = 0
        playbackSinceMs = Long.MAX_VALUE
    }

    /** Playback thread, behind the stop of the old session: from [atMs] on, frames are the new session's. */
    public fun playbackBegins(atMs: Long) {
        playbackSinceMs = atMs
    }

    /**
     * Main thread: a frame drawn at [renderTimeMs] is reported at [nowMs]. True if it belongs to the
     * current session; the first such report sets [firstAtMs].
     */
    public fun rendered(renderTimeMs: Long, nowMs: Long): Boolean {
        if (renderTimeMs <= playbackSinceMs) return false
        if (firstAtMs == 0L) firstAtMs = nowMs
        return true
    }
}
