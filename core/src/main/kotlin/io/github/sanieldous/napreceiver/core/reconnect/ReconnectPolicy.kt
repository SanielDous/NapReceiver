package io.github.sanieldous.napreceiver.core.reconnect

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * F16: waiting times between connection attempts: 1, 2, 4, 8 seconds, then [maxDelay] forever.
 * F17 (immediate attempt when the WLAN returns) is up to the caller: it simply does not wait.
 */
public class ReconnectPolicy(private val maxDelay: Duration = 10.seconds) {

    init {
        require(maxDelay >= 1.seconds) { "maxDelay must be at least one second" }
    }

    /** Delay before the given attempt. [attempt] counts from 1 after each successful connection. */
    public fun delayBefore(attempt: Int): Duration {
        require(attempt >= 1) { "attempt counts from 1" }
        if (attempt > MAX_DOUBLINGS) return maxDelay
        return minOf((1L shl (attempt - 1)).seconds, maxDelay)
    }

    /**
     * F18a: after repeated failures while the camera answers on the network, the likely reason is
     * the limit of simultaneous RTSP connections of the camera.
     */
    public fun suggestsConnectionLimit(failedAttempts: Int, cameraReachable: Boolean): Boolean =
        cameraReachable && failedAttempts >= ATTEMPTS_BEFORE_LIMIT_HINT

    private companion object {
        const val MAX_DOUBLINGS = 30
        const val ATTEMPTS_BEFORE_LIMIT_HINT = 3
    }
}
