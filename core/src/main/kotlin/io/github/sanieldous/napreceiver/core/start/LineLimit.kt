package io.github.sanieldous.napreceiver.core.start

/**
 * Issue #261 (10), review of #283: a line for the diagnostic log that anyone in front can cause
 * (another app asking the app to start monitoring) comes at most once per [periodMs], so that it
 * cannot fill the log. What it held back is counted into its next line.
 */
public class LineLimit(private val periodMs: Long = MINUTE_MS) {

    private var lastMs: Long? = null
    private var held = 0

    /** The line to write now, or null if one was written less than [periodMs] ago. */
    @Synchronized
    public fun line(text: String, nowMs: Long): String? {
        val last = lastMs
        if (last != null && nowMs - last < periodMs) {
            held++
            return null
        }
        lastMs = nowMs
        val out = if (held > 0) "$text (and $held more since the last line)" else text
        held = 0
        return out
    }

    /** Forgets what was written and held back. */
    @Synchronized
    public fun reset() {
        lastMs = null
        held = 0
    }

    public companion object {
        public const val MINUTE_MS: Long = 60_000L
    }
}
