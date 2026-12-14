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
}
