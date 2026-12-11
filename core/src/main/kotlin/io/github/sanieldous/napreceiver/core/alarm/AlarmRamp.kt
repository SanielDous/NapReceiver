package io.github.sanieldous.napreceiver.core.alarm

/**
 * Section 14.3, "Alarmton schwillt an": the alarm starts quietly and grows to its full volume, so
 * that it wakes the parents without a shock. It starts well above silence: the share is a gain on
 * top of the alarm volume of the phone, and that may be set low.
 */
public object AlarmRamp {

    /** The share of the full volume the alarm starts with. */
    public const val START: Float = 0.3f

    /**
     * The share of the full volume [elapsedMs] after the alarm began. [rampSeconds] `null` means
     * the alarm is at full volume at once.
     */
    public fun volumeAt(elapsedMs: Long, rampSeconds: Int?): Float {
        if (rampSeconds == null || rampSeconds <= 0) return 1f
        val share = (elapsedMs.coerceAtLeast(0).toFloat() / (rampSeconds * 1000f)).coerceIn(0f, 1f)
        return START + (1f - START) * share
    }
}
