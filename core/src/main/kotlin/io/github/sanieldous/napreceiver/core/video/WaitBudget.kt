package io.github.sanieldous.napreceiver.core.video

/**
 * Issue #217, F5a: one budget for all the waits of a thread for video decoders.
 *
 * The playback thread feeds the sound as well, and the sound output runs dry once it is not fed
 * for longer than the sound it holds ahead; in the diagnostic run of issue #217 (CI run
 * 50616927676, emulator) it ran dry about 200 ms after the last feed. Each wait for a decoder is
 * bounded on its own (a set-up at most 100 ms, a release at most 150 ms, [OffThreadSetup]), but
 * waits that follow each other add up: a release and the set-up of the next decoder in one call, a
 * decoder that fails in the render that set it up. Here they share one budget: in any [windowMs],
 * the thread is granted [budgetMs] of waits for decoders in all, and a wait that would go beyond it
 * is cut short, down to no wait at all. What is not waited for goes on beside the sound, as a
 * set-up or release that takes long does anyway.
 *
 * A wait counts with what it was granted at most: a timed wait that wakes late (the thread was not
 * scheduled at once) overran no decision of the caller, and the sum of what was granted within a
 * window never exceeds [budgetMs].
 *
 * Only one thread calls in. [clock] gives milliseconds.
 */
public class WaitBudget(
    private val budgetMs: Long = BUDGET_MS,
    private val windowMs: Long = WINDOW_MS,
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MS },
) {
    /** A wait within the window: when it ended, what of it counts (at most its grant), and how long it took. */
    private class Wait(val endedAtMs: Long, val countedMs: Long, val tookMs: Long)

    private val waits = ArrayDeque<Wait>()

    /** The most that waits counted (at most what each was granted) within one window so far; for tests. */
    @Volatile
    public var mostGrantedMs: Long = 0
        private set

    /** The most the waits took within one window so far, timer and scheduling included; for the log of tests. */
    @Volatile
    public var mostTookMs: Long = 0
        private set

    /** How long the thread may wait now, at most [boundMs]: what is left of the budget. */
    public fun allowance(boundMs: Long): Long {
        expire(clock())
        return (budgetMs - waits.sumOf { it.countedMs }).coerceIn(0, boundMs.coerceAtLeast(0))
    }

    /** A wait that was granted [grantedMs] has just ended after [ms]. */
    public fun spend(ms: Long, grantedMs: Long = Long.MAX_VALUE) {
        val counted = minOf(ms, grantedMs)
        if (counted <= 0) return
        val now = clock()
        expire(now)
        waits.addLast(Wait(now, counted, ms))
        mostGrantedMs = maxOf(mostGrantedMs, waits.sumOf { it.countedMs })
        mostTookMs = maxOf(mostTookMs, waits.sumOf { it.tookMs })
    }

    private fun expire(now: Long) {
        while (waits.isNotEmpty() && now - waits.first().endedAtMs >= windowMs) waits.removeFirst()
    }

    public companion object {
        /** As long as the longest single wait, a release: alone, a wait is cut short by nothing. */
        public const val BUDGET_MS: Long = 150

        /** Several passes of the sound, which refill its output, lie between two budgets. */
        public const val WINDOW_MS: Long = 500

        private const val NANOS_PER_MS = 1_000_000L
    }
}
