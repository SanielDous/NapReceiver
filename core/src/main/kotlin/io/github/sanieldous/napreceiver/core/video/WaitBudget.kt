package io.github.sanieldous.napreceiver.core.video

/**
 * Issue #217, F5a: one budget for all the waits of a thread for video decoders.
 *
 * The playback thread feeds the sound as well, and the sound output holds only a short lead of
 * sound (about a quarter of a second on a live stream). Each wait for a decoder is bounded on its
 * own (a set-up at most 100 ms, a release at most 150 ms, [OffThreadSetup]), but waits that follow
 * each other with no pass of the sound in between add up: a release and the set-up of the next
 * decoder in one call, a decoder that fails in the render that set it up. Here they share one
 * budget: in any [windowMs], the thread waits for decoders [budgetMs] in all, and a wait that
 * would go beyond it is cut short, down to no wait at all. What is not waited for goes on beside
 * the sound, as a set-up or release that takes long does anyway.
 *
 * Only one thread calls in. [clock] gives milliseconds.
 */
public class WaitBudget(
    private val budgetMs: Long = BUDGET_MS,
    private val windowMs: Long = WINDOW_MS,
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MS },
) {
    /** The waits within the window: when each ended, and how long it was. */
    private val waits = ArrayDeque<Pair<Long, Long>>()

    /** How long the thread may wait now, at most [boundMs]: what is left of the budget. */
    public fun allowance(boundMs: Long): Long {
        val now = clock()
        while (waits.isNotEmpty() && now - waits.first().first >= windowMs) waits.removeFirst()
        val spent = waits.sumOf { it.second }
        return (budgetMs - spent).coerceIn(0, boundMs.coerceAtLeast(0))
    }

    /** A wait of [ms] has just ended. */
    public fun spend(ms: Long) {
        if (ms > 0) waits.addLast(clock() to ms)
    }

    public companion object {
        /** As long as the longest single wait, a release: alone, a wait is cut short by nothing. */
        public const val BUDGET_MS: Long = 150

        /** Several passes of the sound, which refill its output, lie between two budgets. */
        public const val WINDOW_MS: Long = 500

        private const val NANOS_PER_MS = 1_000_000L
    }
}
