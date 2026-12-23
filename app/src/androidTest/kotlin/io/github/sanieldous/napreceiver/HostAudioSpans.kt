package io.github.sanieldous.napreceiver

/**
 * When a failure of the audible-sound tests is the emulator's sound device and not the app
 * ([HostAudioBroken]). Input: the times of the audio driver's write errors ("pcm_writei failed"),
 * from [LOOKBACK_MS] before a listening span to its end, and the span itself (ms, wall clock).
 *
 * Once the driver fails, the guest's sound device plays nothing until the stream closes, but now
 * and then lets out stale sound late (run 51270493699: the camera's tone, -47 dBFS, in the span
 * after the mute, while the driver had been failing since before the mute).
 */
internal object HostAudioSpans {

    /** How far before a span the driver's log is read; its errors come about every 100 ms. */
    const val LOOKBACK_MS = 5_000L

    /** A sound the ear missed is the host's if the driver failed writes inside the span. */
    fun explainsMissedSound(errorTimes: List<Long>, fromMs: Long, toMs: Long): Boolean =
        errorTimes.any { it in fromMs..toMs }

    /**
     * Sound where silence was expected is the host's only if the driver's errors began before the
     * span and went on into it: then the broken device can let out sound from before the span.
     * Errors that begin only inside the span cannot explain a sound in it; that stays the app's.
     */
    fun explainsSoundInSilence(errorTimes: List<Long>, fromMs: Long, toMs: Long): Boolean =
        errorTimes.any { it in (fromMs - LOOKBACK_MS) until fromMs } && errorTimes.any { it in fromMs..toMs }
}
