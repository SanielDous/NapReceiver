package io.github.sanieldous.napreceiver.core.view

/**
 * A duration as people read it on a clock: "12 min 34 s" instead of "754 s". Below a minute only
 * seconds, below an hour minutes and seconds, from an hour on hours and minutes.
 */
public sealed interface ElapsedTime {

    public data class Seconds(val seconds: Long) : ElapsedTime

    public data class Minutes(val minutes: Long, val seconds: Long) : ElapsedTime

    public data class Hours(val hours: Long, val minutes: Long) : ElapsedTime

    public companion object {

        /** [totalSeconds] split for display. A negative count is shown as no time at all. */
        public fun of(totalSeconds: Long): ElapsedTime {
            val total = totalSeconds.coerceAtLeast(0)
            return when {
                total < SECONDS_PER_MINUTE -> Seconds(total)
                total < SECONDS_PER_HOUR -> Minutes(total / SECONDS_PER_MINUTE, total % SECONDS_PER_MINUTE)
                else -> Hours(total / SECONDS_PER_HOUR, total % SECONDS_PER_HOUR / SECONDS_PER_MINUTE)
            }
        }

        private const val SECONDS_PER_MINUTE = 60L
        private const val SECONDS_PER_HOUR = 3_600L
    }
}
