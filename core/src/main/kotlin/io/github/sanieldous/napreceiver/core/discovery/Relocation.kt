package io.github.sanieldous.napreceiver.core.discovery

/**
 * F38: when to look for a camera that may have got a new address. A look is one question to the
 * devices of the home network and of the phone's own hotspot, so it is asked rarely: only after
 * several attempts in a row have failed, and with growing gaps between the looks (F40: never a
 * permanent search). One extra look may come before them ([earlyLookDue]).
 */
public class RelocationPolicy(
    private val minAttempts: Int = 3,
    private val gapsMs: List<Long> = listOf(15_000, 30_000, 60_000),
    private val longestGapMs: Long = 300_000,
) {
    private var lastLookAtMs: Long? = null
    private var looks = 0
    private var earlyLookDone = false

    /**
     * [attempt] counts the attempts to connect since the last sound. [refused] is true when the
     * camera answers at its address and refuses, for example the password: it has not moved.
     * [outsideAllNetworks] as in [earlyLookDue]; asked only where it decides.
     */
    public fun due(hasDeviceId: Boolean, attempt: Int, refused: Boolean, nowMs: Long, outsideAllNetworks: () -> Boolean = { false }): Boolean {
        if (!hasDeviceId || refused) return false
        if (attempt < minAttempts) return earlyLookDue(attempt, outsideAllNetworks)
        val last = lastLookAtMs ?: return true
        return nowMs - last >= gapsMs.getOrElse(looks - 1) { longestGapMs }
    }

    /**
     * Issue #436: one look before the others, after [ATTEMPTS_OUTSIDE] failed attempts, where the
     * stored address is in none of the networks the phone is in now ([SearchRange.outsideAllNetworks]).
     * The phone has then most likely changed its place and not the camera failed: one entry used at
     * home and in the hotspot. Three attempts into such an address can use up the grace period a
     * start has (F22a). It is an extra look: the others come when they would without it.
     */
    private fun earlyLookDue(attempt: Int, outsideAllNetworks: () -> Boolean): Boolean =
        !earlyLookDone && attempt >= ATTEMPTS_OUTSIDE && outsideAllNetworks()

    /**
     * To be called when a question really went out, not when there was no network to ask in.
     * [attempt] is the one the look was [due] at, not the one that runs when it ends.
     */
    public fun looked(attempt: Int, nowMs: Long) {
        if (attempt < minAttempts) {
            earlyLookDone = true
            return
        }
        lastLookAtMs = nowMs
        looks++
    }

    /** A new outage, or a network that came back, starts with a fresh look. */
    public fun reset() {
        lastLookAtMs = null
        looks = 0
        earlyLookDone = false
    }

    public companion object {
        /** [earlyLookDue]; 3 takes the early look out. */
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
