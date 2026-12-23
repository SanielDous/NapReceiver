package io.github.sanieldous.napreceiver.core.audio

import io.github.sanieldous.napreceiver.core.settings.CallBehavior
import io.github.sanieldous.napreceiver.core.settings.NoiseVibration

/**
 * F33: how loud the monitor plays on this phone. During a call it is paused or turned down; the
 * user's own mute wins over everything. The watchdog and the alarm never depend on this.
 */
public object MonitorVolume {

    /** The share of the volume that is left while the monitor is turned down during a call. */
    public const val DUCKED: Float = 0.2f

    public fun of(mutedByUser: Boolean, inCall: Boolean, callBehavior: CallBehavior): Float = when {
        mutedByUser -> 0f
        !inCall -> 1f
        callBehavior == CallBehavior.DUCK -> DUCKED
        else -> 0f
    }
}

/**
 * F11, F33: whether the user hears the monitor on this phone, and if not, why. Only [HEARD] lets
 * the state say that sound arrives and is heard; every other value is said in the state itself
 * (section 8.1, "Medienkarte", decision of 12.12.2026 in issue #93).
 */
public enum class Hearing {
    HEARD,
    MUTED,
    PAUSED_FOR_CALL,
    QUIETER_FOR_CALL,

    /** The player plays, but the media volume of the phone is at zero or muted. */
    VOLUME_ZERO,

    /**
     * The user asked for the sound during a call and the player plays it, but Android may keep
     * media silent during a phone call: the app cannot promise that it is heard (F33).
     */
    SOUND_ON_DURING_CALL,
    ;

    public companion object {
        /**
         * [callHolds] is true while a call keeps the monitor paused or turned down, that is during
         * a call unless the user asked for the sound. [volume] is the volume the player has now.
         * [mediaVolumeZero] is true while the media volume of the phone, for the output the sound
         * goes to now, is at zero or muted. The reasons the app set itself come first: they end by
         * themselves or with the button of the app, the media volume only with the phone's keys.
         * [inCall] is true during a call, also one the user asked to hear; a media volume of zero
         * is sure silence and comes before a call that may or may not be heard: before the sound
         * the user switched on during a call, and before a call that only turns it down. Only a
         * call that pauses it says the call, which is what keeps it silent first.
         */
        public fun of(
            mutedByUser: Boolean,
            callHolds: Boolean,
            volume: Float,
            mediaVolumeZero: Boolean = false,
            inCall: Boolean = callHolds,
        ): Hearing =
            when {
                mutedByUser -> MUTED
                callHolds && volume == 0f -> PAUSED_FOR_CALL
                callHolds -> if (mediaVolumeZero) VOLUME_ZERO else QUIETER_FOR_CALL
                // Whatever else made the player silent: silence is always said.
                volume == 0f -> MUTED
                mediaVolumeZero -> VOLUME_ZERO
                inCall -> SOUND_ON_DURING_CALL
                else -> HEARD
            }
    }
}

/** F33a: whether a noise from the camera is to be reported by a vibration right now. */
public object NoiseReport {

    /**
     * The sound of the monitor counts as not heard during a call (Android may silence it even
     * when the app plays it), while the user has muted it, and while the media volume of the
     * phone is at zero.
     */
    public fun wanted(mode: NoiseVibration, inCall: Boolean, mutedByUser: Boolean, mediaVolumeZero: Boolean): Boolean =
        when (mode) {
            NoiseVibration.ALWAYS -> true
            NoiseVibration.WHEN_INAUDIBLE -> inCall || mutedByUser || mediaVolumeZero
            NoiseVibration.NEVER -> false
        }

    /**
     * Whether a noise from the camera would make the phone vibrate right now. Besides [wanted]
     * this needs sound from the camera whose level can be measured, and no alarm: while the alarm
     * is on or its sound still plays, the vibration of a noise is left out. The app and the media
     * card say this to the user, so it must be the same check that decides the vibration.
     * [vibrationSilenced]: a mode of "Do not disturb" that silences alarms drops the vibration as
     * well (AOSP, `ZenModeHelper.applyRestrictions` for `USAGE_ALARM`, review of #284, M1), so no
     * vibration is promised then.
     */
    public fun active(
        mode: NoiseVibration,
        inCall: Boolean,
        mutedByUser: Boolean,
        mediaVolumeZero: Boolean,
        connected: Boolean,
        measurable: Boolean,
        alarm: Boolean,
        vibrationSilenced: Boolean = false,
    ): Boolean = connected && measurable && !alarm && !vibrationSilenced && wanted(mode, inCall, mutedByUser, mediaVolumeZero)
}

/**
 * F33a: a noise from the camera is reported by a vibration. A noise that lasts, such as a fan or
 * a white-noise machine, must not make the phone buzz all night: after [burst] vibrations in a
 * row the gap grows to [longGapMs], until the room has been quiet for [quietMs]. Not thread-safe;
 * the caller passes a monotonic time.
 *
 * @param thresholdDbfs a level from this on counts as a noise
 * @param gapMs the shortest time between two vibrations
 */
public class NoiseAlert(
    private val thresholdDbfs: Double = DEFAULT_THRESHOLD_DBFS,
    private val gapMs: Long = 4_000,
    private val burst: Int = 3,
    private val longGapMs: Long = 60_000,
    private val quietMs: Long = 10_000,
) {
    private var lastAtMs: Long? = null
    private var lastNoiseAtMs: Long? = null
    private var inARow = 0

    /**
     * [loudestDbfs] is the loudest level since the last call. Returns true if the phone should
     * vibrate now. While [active] is false nothing is reported and everything starts afresh.
     */
    public fun update(nowMs: Long, active: Boolean, loudestDbfs: Double): Boolean {
        if (!active) {
            lastAtMs = null
            lastNoiseAtMs = null
            inARow = 0
            return false
        }
        if (loudestDbfs.isNaN() || loudestDbfs < thresholdDbfs) return false
        val lastNoise = lastNoiseAtMs
        if (lastNoise != null && nowMs - lastNoise >= quietMs) inARow = 0
        lastNoiseAtMs = nowMs
        val last = lastAtMs
        val gap = if (inARow >= burst) longGapMs else gapMs
        if (last != null && nowMs - last < gap) return false
        lastAtMs = nowMs
        inARow++
        return true
    }

    public companion object {
        /**
         * A first assumption: well above the resting level of a quiet room as the camera hears
         * it, and below a crying child. To be checked with the real camera.
         */
        public const val DEFAULT_THRESHOLD_DBFS: Double = -40.0
    }
}
