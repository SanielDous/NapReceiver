package io.github.sanieldous.napreceiver.core.video

/**
 * Issue #217, F5a: one budget for all the waits of a thread for video decoders.
 *
 * The playback thread feeds the sound as well, and the sound output runs dry once it is not fed
 * for longer than the sound it holds ahead. That lead is not a fixed size: Media3 1.11.1 gives the
 * AudioTrack room for 500 ms of PCM, but on a live stream it holds only what came in ahead of the
 * clock; in the diagnostic run of issue #217 it ran dry about 200 ms after the last feed. Each wait
 * for a decoder is bounded on its own (a set-up at most 100 ms, a release at most 150 ms,
 * [OffThreadSetup]), but waits that follow each other add up: a release and the set-up of the next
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

    /** The most the thread waited for decoders within one window so far; for tests. */
    @Volatile
    public var mostSpentMs: Long = 0
        private set

    /** How long the thread may wait now, at most [boundMs]: what is left of the budget. */
    public fun allowance(boundMs: Long): Long = (budgetMs - spent(clock())).coerceIn(0, boundMs.coerceAtLeast(0))

    /** A wait of [ms] has just ended. */
    public fun spend(ms: Long) {
        if (ms <= 0) return
        val now = clock()
        waits.addLast(now to ms)
        mostSpentMs = maxOf(mostSpentMs, spent(now))
    }

    /** What the waits within the window up to [now] came to. */
    private fun spent(now: Long): Long {
        while (waits.isNotEmpty() && now - waits.first().first >= windowMs) waits.removeFirst()
        return waits.sumOf { it.second }
    }

    public companion object {
        /** As long as the longest single wait, a release: alone, a wait is cut short by nothing. */
        public const val BUDGET_MS: Long = 150

        /** Several passes of the sound, which refill its output, lie between two budgets. */
        public const val WINDOW_MS: Long = 500

        private const val NANOS_PER_MS = 1_000_000L
    }
}
