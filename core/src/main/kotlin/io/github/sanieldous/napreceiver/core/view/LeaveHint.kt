package io.github.sanieldous.napreceiver.core.view

import io.github.sanieldous.napreceiver.core.audio.Hearing
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState

/**
 * F9a, issue #195: the short hint when the user leaves the app while monitoring runs, as a
 * confirmation that it goes on in the background. It says only what is true right now: that the
 * sound keeps playing only while the connection stands and the user hears the monitor.
 */
public enum class LeaveHint {
    /** Connected, and the user hears the monitor: "Sound keeps playing". */
    SOUND_PLAYS,

    /** Connected, the user muted the monitor (F11): "Monitoring continues, muted". */
    MUTED,

    /** Connected, the media volume of the phone is at zero: "Monitoring continues, volume zero". */
    VOLUME_ZERO,

    /**
     * After a working connection, connecting again or interrupted, and the app tries again:
     * "Monitoring continues".
     */
    MONITORING_CONTINUES,
    ;

    public companion object {
        /**
         * The shortest time between two hints. Someone who looks into another app and comes back
         * within a minute has seen the hint shortly before; a minute later it is new again.
         */
        public const val MIN_GAP_MS: Long = 60_000

        /**
         * What to say when the app goes out of sight, or null for nothing.
         *
         * How it left: [changingConfiguration] (Android builds the screen anew, for example after a
         * turn), [openedByApp] (the app itself opened what came in front: its settings pages, a
         * browser, a file or share dialog), [screenOn] false (the screen went off) and [locked]
         * (the phone is locked): nobody left the app on purpose, or nobody would see the hint.
         *
         * What runs: [state] of the watchdog, [connectedOnce] whether this monitoring has had a
         * working connection (F22a; a run resumed after the death of the process counts, as the
         * watchdog counts it, F41), [hearing] whether the user hears the monitor, [alarm] while an alarm is
         * on, sounding or acknowledged, or a test alarm sounds, [inCall] during a call (it comes
         * in front by itself, and what is heard then is not sure), [stopping] once the user asked
         * to end monitoring.
         *
         * [nowMs] and [lastShownMs] (null before the first hint) on one monotonic clock: a hint
         * comes [MIN_GAP_MS] after the last one at the earliest.
         */
        public fun whenLeaving(
            changingConfiguration: Boolean,
            openedByApp: Boolean,
            screenOn: Boolean,
            locked: Boolean,
            state: WatchdogState,
            connectedOnce: Boolean,
            hearing: Hearing,
            alarm: Boolean,
            inCall: Boolean,
            stopping: Boolean,
            nowMs: Long,
            lastShownMs: Long?,
        ): LeaveHint? {
            if (changingConfiguration || openedByApp || !screenOn || locked) return null
            if (lastShownMs != null && nowMs - lastShownMs < MIN_GAP_MS) return null
            return of(state, connectedOnce, hearing, alarm = alarm, inCall = inCall, stopping = stopping)
        }

        /** What is true to say about monitoring right now, see [whenLeaving]. */
        public fun of(
            state: WatchdogState,
            connectedOnce: Boolean,
            hearing: Hearing,
            alarm: Boolean,
            inCall: Boolean,
            stopping: Boolean,
        ): LeaveHint? =
            when {
                stopping || alarm || inCall -> null
                // F22a: a start that never connected ends without an alarm if it fails (a wrong
                // password, a camera that does not answer). Nothing runs yet that could go on.
                !connectedOnce -> null
                state == WatchdogState.OFF || state == WatchdogState.ALARM -> null
                state == WatchdogState.CONNECTED -> when (hearing) {
                    Hearing.HEARD -> SOUND_PLAYS
                    Hearing.MUTED -> MUTED
                    Hearing.VOLUME_ZERO -> VOLUME_ZERO
                    // Only during a call, which says nothing already; kept apart in case one ever
                    // comes without [inCall].
                    Hearing.PAUSED_FOR_CALL, Hearing.QUIETER_FOR_CALL, Hearing.SOUND_ON_DURING_CALL -> null
                }
                // Connecting again or interrupted after a working connection: monitoring runs, the
                // alarm comes if the camera stays away, but no sound plays.
                else -> MONITORING_CONTINUES
            }
    }
}
