package io.github.sanieldous.napreceiver.core.reconnect

/**
 * F22a: how long one attempt to connect may wait for its first sound before the next one begins.
 */
public object AttemptTime {
    /** An attempt that produced no sound within this time counts as failed, error or not. */
    public const val USUAL_MS: Long = 5_000L

    /** The longest an attempt whose camera described its stream may wait for its sound. */
    public const val LONGEST_MS: Long = 15_000L

    /**
     * A camera may need several seconds from PLAY to its first sound, so an attempt whose camera
     * described its stream gets [LONGEST_MS], independent of the grace period, but no more than
     * leaves room for two attempts within it, and never less than [USUAL_MS]. With the shortest
     * grace period (10 s) that is 5 s: no longer than any other attempt.
     */
    public fun longestMs(gracePeriodSeconds: Int): Long =
        (gracePeriodSeconds * 1_000L / 2).coerceIn(USUAL_MS, LONGEST_MS)

    /**
     * The time the attempt may run without sound before the next one is scheduled. The longer
     * bound is for the wait for the first sound only: [described] the camera described the stream,
     * and no sound of this session came yet ([soundArrived]). A session that played and then went
     * silent gets [USUAL_MS] from its last sound, however young it is; before, a camera that went
     * silent a few seconds after a connect got its next attempt only [LONGEST_MS] after that connect.
     *
     * Issue #179, review of PR 181: sound that the player only buffers, because it waits for the
     * first key frame of the video, is no sound [played]. Such a session gets the longer bound as
     * well, counted from the start of the attempt, as long as its data still arrives
     * ([dataFlowing]); before, it was replaced 5 s after its sound ended, and the next session
     * waited for a key frame again. One whose data stopped is dead and gets [USUAL_MS], as before.
     */
    public fun boundMs(
        described: Boolean,
        soundArrived: Boolean,
        played: Boolean,
        dataFlowing: Boolean,
        gracePeriodSeconds: Int,
    ): Long =
        if (described && (!soundArrived || (!played && dataFlowing))) longestMs(gracePeriodSeconds) else USUAL_MS

    /**
     * The last sign of life of the current session that the time of an attempt counts from
     * ([ScheduledAttempt.runs], and the service's check for a stuck attempt): its last sound, as
     * before, unless its data from the network has stopped for the detection time ([detectionMs]).
     * Then the sound the player still plays is what it held of a connection that is gone, and the
     * time counts from the last packet ([lastDataAtMs]), as the outage does (decision of
     * 23.12.2026, issue #301; review of PR #302). So the first attempt comes as long after the
     * outage was seen as before, and the room for coming back within the grace period stays the
     * same. [lastDataAtMs] is 0 while no data of the session was counted: then the sound counts.
     */
    public fun lastSignOfLifeMs(lastSoundAtMs: Long, lastDataAtMs: Long, nowMs: Long, detectionMs: Long): Long =
        if (lastDataAtMs > 0 && nowMs - lastDataAtMs >= detectionMs) minOf(lastSoundAtMs, lastDataAtMs) else lastSoundAtMs

    /**
     * Issue #179: the session has sound but the player has not begun to play it, its data still
     * arrives, and it is still within the longer bound of [boundMs] since the attempt began
     * ([sinceAttemptMs]). A scheduled attempt does not replace it ([ScheduledAttempt.runs]).
     */
    public fun waitsToPlay(
        described: Boolean,
        soundArrived: Boolean,
        played: Boolean,
        dataFlowing: Boolean,
        sinceAttemptMs: Long,
        gracePeriodSeconds: Int,
    ): Boolean = described && soundArrived && !played && dataFlowing && sinceAttemptMs < longestMs(gracePeriodSeconds)
}
