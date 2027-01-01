package io.github.sanieldous.napreceiver.core.alarm

/**
 * F23, decision of 22.12.2026 (issue #261, point 6): while an alarm sounds, the app looks again and
 * again whether its tone really plays. Starting a tone does not tell whether it plays, and a tone
 * that played can stop later (its player dies, the audio system restarts). A tone that does not
 * play makes the phone vibrate and is started again: at once on the first checks, then once a
 * minute, so that a phone that cannot play any tone is not asked every few seconds and the log
 * stays short.
 *
 * Plain state, one instance per alarm; the caller plays, vibrates and writes the log.
 */
public class AlarmToneCheck {

    /** What the caller does now, and when it looks next. */
    public data class Verdict(
        /** Start the tone again (and vibrate, which a missing tone always does). */
        val restart: Boolean,
        /** The tone does not play now: the phone vibrates, and the screens say so. */
        val missing: Boolean,
        /** Milliseconds until the next check. */
        val nextCheckMs: Long,
        /** A line for the diagnostic log, or null. */
        val log: String?,
    )

    /** The tone does not play now, as far as the last start or check knows. */
    public var missing: Boolean = false
        private set

    /**
     * A check has seen the tone play since the alarm began. Starting a tone does not count: only a
     * check knows whether it plays. Tells a test alarm whose tone never played from one whose tone
     * stopped (O12).
     */
    public var playedOnce: Boolean = false
        private set

    private var attempts = 0
    private var lastAttemptMs = 0L
    private var checks = 0

    /**
     * The alarm began, and its tone [playing] started or did not. [volumeZero]: the alarm volume of
     * the phone is at zero, the reason Android gives no tone; the log says so instead of blaming
     * the sound.
     */
    public fun started(playing: Boolean, nowMs: Long, volumeZero: Boolean = false): Verdict {
        attempts = 0
        checks = 0
        lastAttemptMs = nowMs
        missing = !playing
        playedOnce = false
        val log = when {
            playing -> null
            volumeZero -> "alarm sound did not start: the alarm volume is 0, vibrating; trying again in ${CONFIRM_MS / 1000} s"
            else -> "alarm sound could not be started, vibrating; trying again in ${CONFIRM_MS / 1000} s"
        }
        return Verdict(restart = false, missing = missing, nextCheckMs = CONFIRM_MS, log = log)
    }

    /**
     * A check found the tone [playing] or not. [newChance]: something that kept the tone silent has
     * changed since the last start (the alarm volume left zero), so a new start is worth it now,
     * not only at the next minute. [volumeZero]: the alarm volume is at zero now (see [started]).
     */
    public fun checked(playing: Boolean, nowMs: Long, newChance: Boolean = false, volumeZero: Boolean = false): Verdict {
        checks++
        if (playing) {
            playedOnce = true
            val log = if (missing) "alarm sound plays again (after $attempts new start${if (attempts == 1) "" else "s"})" else null
            missing = false
            attempts = 0
            return Verdict(restart = false, missing = false, nextCheckMs = INTERVAL_MS, log = log)
        }
        val wasMissing = missing
        missing = true
        val restart = attempts < QUICK_ATTEMPTS || newChance || nowMs - lastAttemptMs >= SLOW_ATTEMPT_MS
        if (!restart) return Verdict(restart = false, missing = true, nextCheckMs = INTERVAL_MS, log = null)
        attempts++
        lastAttemptMs = nowMs
        val log = buildString {
            append(if (wasMissing) "alarm sound still not playing" else "alarm sound is not playing (check $checks)")
            if (volumeZero) append(": the alarm volume is 0")
            append(", vibrating, starting it again (attempt $attempts)")
            if (attempts == QUICK_ATTEMPTS) append("; from now on once a minute")
        }
        return Verdict(restart = true, missing = true, nextCheckMs = CONFIRM_MS, log = log)
    }

    public companion object {
        /** After a start: a moment later the player knows whether it plays. */
        public const val CONFIRM_MS: Long = 2_000L

        /** Between two checks while the tone plays, or while it waits for its next start. */
        public const val INTERVAL_MS: Long = 10_000L

        /** New starts in a row, one per check, before they come once a minute. */
        public const val QUICK_ATTEMPTS: Int = 3

        /** Between two new starts once the quick ones are used up. */
        public const val SLOW_ATTEMPT_MS: Long = 60_000L
    }
}
