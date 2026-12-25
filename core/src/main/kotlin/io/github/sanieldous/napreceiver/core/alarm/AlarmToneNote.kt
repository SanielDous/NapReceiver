package io.github.sanieldous.napreceiver.core.alarm

/**
 * F23 (review of PR #281, S3 and S6; review of PR #284, S1; issue #326): which sentence says that
 * the tone of an alarm that sounds is not heard. One choice for every place that says it: the alarm
 * screen, the home screen, the alarm notification and the test alarm in the setup and the settings,
 * so that none of them says something else than the alarm screen.
 */
public enum class AlarmToneNote {
    /** The tone does not play now; the phone vibrates, and the app starts the tone again. */
    NOT_PLAYING,

    /** The tone does not play because the alarm volume is at zero; raising it helps. */
    VOLUME_ZERO,

    /**
     * A mode such as "Do not disturb" silences alarms: neither the tone nor the vibration comes
     * through. Said whenever the mode silences alarms, also before a check found the tone missing,
     * because Android then also drops the vibration that a missing tone would bring.
     */
    SILENCED_BY_MODE,
    ;

    public companion object {
        /**
         * The sentence for an alarm that sounds, or null for none. [toneMissing]: the check of the
         * alarm tone found it not playing. [volumeZero]: the alarm volume is at zero now.
         * [silencedByMode]: a mode such as "Do not disturb" silences alarms now; it comes first,
         * since under such a mode Android reports the alarm volume as zero as well.
         */
        public fun of(toneMissing: Boolean, volumeZero: Boolean, silencedByMode: Boolean): AlarmToneNote? = when {
            silencedByMode -> SILENCED_BY_MODE
            !toneMissing -> null
            volumeZero -> VOLUME_ZERO
            else -> NOT_PLAYING
        }
    }
}
