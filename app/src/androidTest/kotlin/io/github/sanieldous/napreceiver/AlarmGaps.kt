package io.github.sanieldous.napreceiver

/**
 * How the audible-sound tests judge whether the alarm "goes on": by the gaps between loud quarter
 * seconds the ear heard, plain logic so that [AlarmGapsTest] can check it without an emulator.
 *
 * The bound [MAX_GAP_MS] exists because of Android's looping player. The app plays the alarm as a
 * looping `Ringtone`, a `MediaPlayer`: the phone's alarm sound (on the emulator about 1 s of beep in
 * a 1.9 s file) and then the player's restart of the loop, 0.7 to 1.6 s on the emulator (run
 * 51273484357). The ear hears beep, gap, beep; the longest gap measured there was about 2.5 s.
 * These loop pauses are a known limit of the platform player: by the owner's decision (issue #292,
 * 23.12.2026) the alarm stays on Android's Ringtone player, so [MAX_GAP_MS] stays at 3.5 s.
 */
internal object AlarmGaps {

    /** The longest stretch without a loud quarter second the alarm may leave. A known limit of the platform player (issue #292). */
    const val MAX_GAP_MS = 3_500L

    /** One measure of the ear: a quarter second. */
    const val QUARTER_MS = 250L

    /**
     * How long a stretch of the alarm is listened to at once: at least three loops of the looping
     * player at the longest loop measured on the emulator (about 3.25 s, run 51273484357), with room.
     */
    const val SPAN_MS = 11_000L

    /**
     * The longest run of quarter seconds below [loudDbfs] in [quartersDbfs], in ms. A run at the
     * start or the end counts as well, as far as it was heard: a gap reaching past the recording is
     * at least that long.
     */
    fun longestGapMs(quartersDbfs: List<Double>, loudDbfs: Double): Long {
        var longest = 0
        var run = 0
        for (level in quartersDbfs) {
            run = if (level >= loudDbfs) 0 else run + 1
            longest = maxOf(longest, run)
        }
        return longest * QUARTER_MS
    }

    /** The alarm goes on: something was heard, and no gap is longer than [maxGapMs]. */
    fun goesOn(quartersDbfs: List<Double>, loudDbfs: Double, maxGapMs: Long = MAX_GAP_MS): Boolean =
        quartersDbfs.any { it >= loudDbfs } && longestGapMs(quartersDbfs, loudDbfs) <= maxGapMs
}
