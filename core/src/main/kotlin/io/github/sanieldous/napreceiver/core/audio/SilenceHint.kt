package io.github.sanieldous.napreceiver.core.audio

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * F29a: tells when the camera has delivered no sound for a long time although the connection is
 * fine. A privacy mode, a muted or a broken microphone cannot be seen in the stream, so this is
 * the only sign of them. The result is a quiet hint, never an alarm.
 *
 * Time only counts while the stream is connected; an outage is the watchdog's business, and the
 * hint is not due during one. The silence before an outage is kept, so that a flapping connection
 * cannot hide a muted camera; the reported time is therefore connected time. The class holds no
 * clock: the caller passes a monotonic time with every update. Not thread-safe.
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
    private var connected = false

    /** How long the connected stream has been silent. */
    public val silentFor: Duration
        get() = silentMs.milliseconds

    /** True while the hint is to be shown. */
    public val due: Boolean
        get() = connected && after != null && silentMs.milliseconds >= after

    /**
     * Call regularly, about once a second.
     *
     * @param nowMs monotonic time in milliseconds
     * @param connected true while the watchdog reports a working connection
     * @param loudestDbfs loudest level since the previous update, `null` if no audio arrived
     * @return [due]
     */
    public fun update(nowMs: Long, connected: Boolean, loudestDbfs: Double?): Boolean {
        val previous = lastUpdateMs
        this.connected = connected
        lastUpdateMs = if (connected) nowMs else null
        if (loudestDbfs != null && loudestDbfs > thresholdDbfs) {
            // A sound proves that the microphone works, whatever the watchdog thinks of the
            // connection at this moment.
            silentMs = 0
        } else if (connected && previous != null && nowMs > previous) {
            // A long gap means that nobody listened, e.g. because the device slept. Only the
            // time that was really observed counts as silence.
            silentMs += minOf(nowMs - previous, MAX_STEP_MS)
        }
        return due
    }

    /** Forget everything, for a new start of monitoring. */
    public fun reset() {
        silentMs = 0
        lastUpdateMs = null
        connected = false
    }

    public companion object {
        /**
         * Well above the resting level of a camera that gates quiet sound (the tested camera
         * rests at -69 dBFS) and below quiet speech.
         */
        public const val DEFAULT_THRESHOLD_DBFS: Double = -55.0

        /** Longest time a single update may add; updates are expected about once a second. */
        public const val MAX_STEP_MS: Long = 5_000
    }
}
