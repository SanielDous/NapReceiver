package io.github.sanieldous.napreceiver.core.watchdog

/**
 * Issue #312: whether the playback thread stands still, asked once a tick by a probe, a message it
 * carries out in passing. One probe is under way at a time; the next goes out at the first tick
 * that finds the last one answered.
 *
 * Late is a probe that is [lateMs] old and that [LATE_TICKS] ticks found unanswered (review of PR
 * #364). The clock alone would not do: after a standstill of the whole process the first tick may
 * run before the playback thread, find a probe that is old by the clock, and take a healthy player
 * for a stuck one. With ticks of a second and [lateMs] of 1.5 s the second tick is the first that
 * could be late anyway, so nothing is seen later than by the clock.
 *
 * Not thread-safe: one thread, once a tick.
 */
public class ThreadProbe(private val lateMs: Long) {

    private var sentAtMs: Long? = null
    private var ticksUnanswered = 0

    /**
     * Once a tick: [answeredMs] is the probe the thread carried out last, by the time it was sent.
     * [send] gets the time of the next one when one is due. Gives since when the thread owes an
     * answer, null while it is not late.
     */
    public fun tick(nowMs: Long, answeredMs: Long, send: (sentAtMs: Long) -> Unit): Long? {
        val sent = sentAtMs
        if (sent == null || sent == answeredMs) {
            sentAtMs = nowMs
            ticksUnanswered = 0
            send(nowMs)
            return null
        }
        ticksUnanswered++
        return sent.takeIf { ticksUnanswered >= LATE_TICKS && nowMs - sent >= lateMs }
    }

    public companion object {
        /** So many ticks find a probe unanswered before it is late. */
        public const val LATE_TICKS: Int = 2
    }
}
