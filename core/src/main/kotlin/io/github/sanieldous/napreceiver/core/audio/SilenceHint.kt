package io.github.sanieldous.napreceiver.core.audio

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * F29a: tells when the camera has delivered no sound for a long time although the connection is
 * fine. A privacy mode, a muted or a broken microphone cannot be seen in the stream, so this is
 * the only sign of them. The result is a quiet hint, never an alarm.
 *
 * Time only counts while the stream is connected; an outage is the watchdog's business. The
 * class holds no clock: the caller passes a monotonic time with every update.
 *
 * @param after silence after which the hint is due, `null` switches the hint off
 * @param thresholdDbfs a level above this counts as sound
 */
public class SilenceHint(
    private val after: Duration?,
    private val thresholdDbfs: Double = DEFAULT_THRESHOLD_DBFS,
) {

    init {
        require(after == null || after > Duration.ZERO) { "after must be positive" }
    }

    private var silentMs = 0L
    private var lastUpdateMs: Long? = null

    /** How long the connected stream has been silent. */
    public val silentFor: Duration
        get() = silentMs.milliseconds

    /** True while the hint is to be shown. */
    public val due: Boolean
        get() = after != null && silentMs.milliseconds >= after

    /**
     * Call regularly, about once a second.
     *
     * @param nowMs monotonic time
     * @param connected true while the watchdog reports a working connection
     * @param loudestDbfs loudest level since the previous update, `null` if no audio arrived
     * @return [due]
     */
    public fun update(nowMs: Long, connected: Boolean, loudestDbfs: Double?): Boolean {
        val previous = lastUpdateMs
        if (!connected) {
            // The time of an outage does not count, and the time before it is kept.
            lastUpdateMs = null
            return due
        }
        lastUpdateMs = nowMs
        if (loudestDbfs != null && loudestDbfs > thresholdDbfs) {
            silentMs = 0
        } else if (previous != null && nowMs > previous) {
            silentMs += nowMs - previous
        }
        return due
    }

    /** Forget everything, for a new start of monitoring. */
    public fun reset() {
        silentMs = 0
        lastUpdateMs = null
    }

    public companion object {
        /**
         * Well above the resting level of a camera that gates quiet sound (the tested camera
         * rests at -69 dBFS) and below quiet speech.
         */
        public const val DEFAULT_THRESHOLD_DBFS: Double = -55.0
    }
}
