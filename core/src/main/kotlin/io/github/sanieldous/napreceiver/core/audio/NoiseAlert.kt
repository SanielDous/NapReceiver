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
}

/**
 * F33a: while the sound of the monitor cannot be heard well, a noise from the camera is reported
 * by a vibration. Not thread-safe; the caller passes a monotonic time.
 *
 * @param thresholdDbfs a level from this on counts as a noise
 * @param gapMs the shortest time between two vibrations, so that crying does not buzz without end
 */
public class NoiseAlert(
    private val thresholdDbfs: Double = DEFAULT_THRESHOLD_DBFS,
    private val gapMs: Long = 4_000,
) {
    private var lastAtMs: Long? = null

    /**
     * [loudestDbfs] is the loudest level since the last call. Returns true if the phone should
     * vibrate now. While [active] is false nothing is reported and the gap starts afresh.
     */
    public fun update(nowMs: Long, active: Boolean, loudestDbfs: Double): Boolean {
        if (!active) {
            lastAtMs = null
            return false
        }
        if (loudestDbfs.isNaN() || loudestDbfs < thresholdDbfs) return false
        val last = lastAtMs
        if (last != null && nowMs - last < gapMs) return false
        lastAtMs = nowMs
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
