package io.github.sanieldous.napreceiver.core.start

/**
 * F28: decides when the phone's own battery deserves a warning while monitoring runs. It warns
 * once when the level falls below [threshold] off the charger, and once more when it is nearly
 * empty. It does not repeat itself while the level hovers around the threshold.
 */
public class BatteryWatch(private val threshold: Int?) {

    public enum class Warning { LOW, NEARLY_EMPTY }

    private var warned: Warning? = null

    /**
     * To be called now and then with the current level. Returns the warning that is due now, or
     * null. [percent] is null if the phone does not tell its level.
     */
    public fun update(percent: Int?, charging: Boolean): Warning? {
        if (threshold == null || percent == null) return null
        if (charging || percent >= threshold + REARM_MARGIN) {
            warned = null
            return null
        }
        if (percent >= threshold) return null
        val level = if (percent <= NEARLY_EMPTY_PERCENT) Warning.NEARLY_EMPTY else Warning.LOW
        if (warned == level || warned == Warning.NEARLY_EMPTY) return null
        warned = level
        return level
    }

    public companion object {
        public const val NEARLY_EMPTY_PERCENT: Int = 5

        /** The level has to rise this far above the threshold before a new fall warns again. */
        private const val REARM_MARGIN = 3
    }
}
