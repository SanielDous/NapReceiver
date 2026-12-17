package io.github.sanieldous.napreceiver.core.reconnect

/**
 * F16: whether an attempt runs once its wait is over.
 *
 * An attempt is scheduled for two reasons: the session failed or ended (an error of the player,
 * the camera ended the connection or the stream), or it still stands but brought no sound for
 * the time of an attempt (a stall without a disconnect, [AttemptTime]). Only a session that still
 * stands can come back by itself: if it is connected again, or its sound came back during the
 * wait, it is left alone, and no session that plays again is torn down. A session that failed or
 * ended cannot come back; its attempt always runs, however recent its last sound was, so that the
 * first attempt after a drop comes after the first wait (1 s) and not only once the next attempt
 * is due.
 */
public object ScheduledAttempt {
    /** Sound at most this old means a session that still stands is playing again. */
    public const val RECOVERING_MS: Long = 2_000L

    /**
     * Whether the scheduled attempt runs. [sessionAlive]: the current session has not failed or
     * ended. [connected]: the watchdog says connected. [sinceLastSoundMs]: how long ago sound was
     * last counted, at a tick of the watchdog. That sound may belong to an earlier session: the
     * time is not reset when a new session begins, so shortly after a session ended with sound
     * it is still recent. [waitsToPlay]: the session has sound and waits for the player to begin,
     * within its bound ([AttemptTime.waitsToPlay], issue #179); it is left alone too.
     */
    public fun runs(sessionAlive: Boolean, connected: Boolean, sinceLastSoundMs: Long, waitsToPlay: Boolean = false): Boolean =
        !sessionAlive || (!connected && sinceLastSoundMs >= RECOVERING_MS && !waitsToPlay)
}
