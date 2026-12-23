package io.github.sanieldous.napreceiver.core.alarm

/**
 * F23, issue #292: whether the alarm's own sound output really plays, read from the playback head
 * of its track. The head counts the frames the sound system has taken from the track; while the
 * tone sounds it grows all the time, also across the loop of the sound, and it stands still when
 * the track is paused, starved or its output is stuck. A tone counts as missing when its head has
 * not grown for [stallMs].
 *
 * Android gives the head as a 32-bit number that is meant unsigned and wraps (after about 27 hours
 * at 44.1 kHz); a step across the wrap counts as growth. A head that goes back (a track that was
 * flushed) is no growth.
 *
 * The caller samples the head every [SAMPLE_MS] or so and reads [advancing] when it checks the tone.
 * Plain state, one instance per track.
 */
public class TrackProgress(private val stallMs: Long = STALL_MS) {

    private var lastHead: Long? = null
    private var lastGrowthMs: Long? = null

    /** Frames the head grew in all, since the first sample; for tests and the log. */
    public var framesPlayed: Long = 0
        private set

    /** Takes the head [rawHead] as Android returns it, read at [nowMs]. */
    public fun sample(nowMs: Long, rawHead: Int) {
        val head = rawHead.toLong() and MASK
        val previous = lastHead
        lastHead = head
        if (previous == null) return
        val step = (head - previous) and MASK
        if (step in 1 until HALF) {
            framesPlayed += step
            lastGrowthMs = nowMs
        }
    }

    /** The head grew within the last [stallMs] before [nowMs]; false before it ever grew. */
    public fun advancing(nowMs: Long): Boolean = lastGrowthMs?.let { nowMs - it <= stallMs } ?: false

    public companion object {
        /** No growth for this long, and the tone counts as missing. */
        public const val STALL_MS: Long = 1_000L

        /** How often the caller reads the head while the alarm runs. */
        public const val SAMPLE_MS: Long = 250L

        private const val MASK = 0xFFFF_FFFFL
        private const val HALF = 0x8000_0000L
    }
}
