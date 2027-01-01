package io.github.sanieldous.napreceiver.core.alarm

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * O8, O12 (decision of 12.12.2026, issues #92 and #93): the test alarm goes the way of the real
 * one, through the service, with its sound, vibration, volume, notification and alarm screen. It
 * must never stand beside monitoring or beside an alarm of the service, so that it can neither be
 * taken for a real alarm nor cover one.
 */
public object TestAlarm {

    /** The test ends by itself after this long, if nobody acknowledges it. */
    public val LIMIT: Duration = 1.minutes

    /** Why a test alarm does not start; null if it may. */
    public fun refusal(monitoring: Boolean, alarmSounding: Boolean, testSounding: Boolean): Refusal? = when {
        monitoring -> Refusal.MONITORING
        alarmSounding -> Refusal.ALARM
        testSounding -> Refusal.ALREADY_SOUNDING
        else -> null
    }

    /** Why a test alarm does not start. */
    public enum class Refusal {
        /** Monitoring runs: a test beside it could be taken for a real alarm, or cover one. */
        MONITORING,

        /** An alarm of the service sounds, for example the one that says monitoring ended (F41). */
        ALARM,

        /** A test alarm sounds already; it is not started a second time. */
        ALREADY_SOUNDING,
    }

    /** How a test alarm ended. */
    public enum class End {
        /** Acknowledged, in the app, on the alarm screen or in the notification. */
        ACKNOWLEDGED,

        /** Nobody acknowledged it within [LIMIT]. */
        BY_ITSELF,

        /** Monitoring started: the test gives way first. */
        MONITORING_STARTED,

        /** The service ended, for example because it was stopped. */
        STOPPED,

        /** It could not start, see [Refusal]; or Android did not let the service show it. */
        NOT_STARTED,
    }

    /**
     * F23, O12: what the tone of a test alarm did, said with the note on its end. A test alarm is
     * there to find out whether the alarm is heard, so a tone that did not play when it ended is
     * said, not only on the alarm screen while it sounds (review of PR #281, S3).
     */
    public enum class ToneAtEnd {
        /** The tone played when the test ended, or nothing said otherwise: nothing to add. */
        PLAYING,

        /** No check ever saw the tone play: the test only vibrated. */
        NEVER_PLAYED,

        /** The tone played for a while but did not play any more when the test ended. */
        STOPPED_PLAYING,

        /** The tone did not play when the test ended, and the alarm volume of the phone is at zero. */
        VOLUME_OFF,

        /**
         * A mode such as "Do not disturb" silenced alarms when the test ended: neither its tone nor
         * its vibration came through (review of PR #284, S1). Nothing is said about a vibration.
         */
        SILENCED_BY_MODE,
    }

    /**
     * How to say the tone of a test alarm that ends now. [missing]: the tone does not play now, as
     * the check of the alarm tone (F23) last found. [playedOnce]: a check saw it play during this
     * test. [volumeZero]: the alarm volume of the phone is at zero now, which is the reason then.
     * [silencedByMode]: a mode such as "Do not disturb" silences alarms now; it comes first, as on
     * the alarm screen ([AlarmToneNote]), since Android reports the alarm volume as zero under it.
     */
    public fun toneAtEnd(missing: Boolean, playedOnce: Boolean, volumeZero: Boolean, silencedByMode: Boolean = false): ToneAtEnd = when {
        silencedByMode -> ToneAtEnd.SILENCED_BY_MODE
        !missing -> ToneAtEnd.PLAYING
        volumeZero -> ToneAtEnd.VOLUME_OFF
        playedOnce -> ToneAtEnd.STOPPED_PLAYING
        else -> ToneAtEnd.NEVER_PLAYED
    }
}
