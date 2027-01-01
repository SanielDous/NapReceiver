package io.github.sanieldous.napreceiver.core.discovery

/**
 * F38: when to look for a camera that may have got a new address. A look is one question to the
 * devices of the home network and of the phone's own hotspot, so it is asked rarely: only after
 * attempts in a row have failed ([attemptsBeforeLook]), and with growing gaps between the looks
 * (F40: never a permanent search).
 */
public class RelocationPolicy(
    private val minAttempts: Int = 3,
    private val gapsMs: List<Long> = listOf(15_000, 30_000, 60_000),
    private val longestGapMs: Long = 300_000,
) {
    private var lastLookAtMs: Long? = null
    private var looks = 0

    /**
     * [attempt] counts the attempts to connect since the last sound. [refused] is true when the
     * camera answers at its address and refuses, for example the password: it has not moved.
     * [outsideAllNetworks] as in [attemptsBeforeLook]; asked only where it decides.
     */
    public fun due(hasDeviceId: Boolean, attempt: Int, refused: Boolean, nowMs: Long, outsideAllNetworks: () -> Boolean = { false }): Boolean {
        if (!hasDeviceId || refused || attempt < 1) return false
        if (attempt < minAttempts && attempt < attemptsBeforeLook(outsideAllNetworks())) return false
        val last = lastLookAtMs ?: return true
        return nowMs - last >= gapsMs.getOrElse(looks - 1) { longestGapMs }
    }

    /**
     * Issue #436: how many attempts must have failed before the first look. Where the stored address
     * is in none of the networks the phone is in now ([SearchRange.outsideAllNetworks]), the phone
     * has most likely changed its place and not the camera failed: one entry used at home and in the
     * hotspot. Three attempts into such an address can use up the grace period a start has (F22a).
     */
    private fun attemptsBeforeLook(outsideAllNetworks: Boolean): Int = if (outsideAllNetworks) ATTEMPTS_OUTSIDE else minAttempts

    /** To be called when a question really went out, not when there was no network to ask in. */
    public fun looked(nowMs: Long) {
        lastLookAtMs = nowMs
        looks++
    }

    /** A new outage, or a network that came back, starts with a fresh look. */
    public fun reset() {
        lastLookAtMs = null
        looks = 0
    }

    public companion object {
        /** [attemptsBeforeLook] outside all networks; 3 makes it the same as everywhere else. */
        private const val ATTEMPTS_OUTSIDE = 1

        /**
         * Where the camera with [deviceId] is now, null if that cannot be said for sure. If more
         * than one address claims to be the camera, none is believed: the sound of a baby monitor
         * must not come from a device that merely says it is the camera.
         */
        public fun addressOf(deviceId: String, answers: List<OnvifDevice>): String? {
            if (deviceId.isEmpty()) return null
            return answers.filter { it.deviceId == deviceId }.map { it.host }.distinct().singleOrNull()
        }
    }
}
