package io.github.sanieldous.napreceiver.core.start

/**
 * F28: decides when the phone's own battery deserves a warning while monitoring runs. It warns
 * once when the level falls below [threshold] off the charger. Once the battery is nearly empty
 * it warns again and keeps repeating every [repeatNearlyEmptyMs], because then little time is
 * left. It does not repeat itself while the level hovers around the threshold.
 */
public class BatteryWatch(
    private val threshold: Int?,
    private val repeatNearlyEmptyMs: Long,
) {

    public enum class Warning { LOW, NEARLY_EMPTY }

    private var warned: Warning? = null
    private var warnedAtMs = 0L

    /**
     * To be called now and then with the current level. Returns the warning that is due now, or
     * null. [percent] is null if the phone does not tell its level. [onCharger] means plugged in,
     * whether or not the level is rising yet.
     */
    public fun update(percent: Int?, onCharger: Boolean, nowMs: Long): Warning? {
        if (threshold == null || percent == null) return null
        if (onCharger || percent >= threshold + REARM_MARGIN) {
            warned = null
            return null
        }
        if (percent >= threshold) return null
        val level = if (percent <= NEARLY_EMPTY_PERCENT) Warning.NEARLY_EMPTY else Warning.LOW
        val repeatDue = level == Warning.NEARLY_EMPTY && warned == Warning.NEARLY_EMPTY &&
            nowMs - warnedAtMs >= repeatNearlyEmptyMs
        if (!repeatDue && (warned == level || warned == Warning.NEARLY_EMPTY)) return null
        warned = level
        warnedAtMs = nowMs
        return level
    }

    public companion object {
        public const val NEARLY_EMPTY_PERCENT: Int = 5

        /** The level has to rise this far above the threshold before a new fall warns again. */
        private const val REARM_MARGIN = 3
    }
}
