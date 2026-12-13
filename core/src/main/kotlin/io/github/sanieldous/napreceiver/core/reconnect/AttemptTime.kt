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
}
