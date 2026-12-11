package io.github.sanieldous.napreceiver.core.discovery

/**
 * F38: when to look for a camera that may have got a new address. A look is one question to the
 * devices of the home network, so it is asked rarely: only after several attempts in a row have
 * failed, and then not again for a while (F40: never a permanent search).
 */
public class RelocationPolicy(
    private val minAttempts: Int = 3,
    private val gapMs: Long = 60_000,
) {
    private var lastLookAtMs: Long? = null

    /**
     * [attempt] counts the attempts to connect since the last sound. [refused] is true when the
     * camera answers at its address and refuses, for example the password: it has not moved.
     */
    public fun due(hasDeviceId: Boolean, attempt: Int, refused: Boolean, nowMs: Long): Boolean {
        if (!hasDeviceId || refused || attempt < minAttempts) return false
        val last = lastLookAtMs ?: return true
        return nowMs - last >= gapMs
    }

    public fun looked(nowMs: Long) {
        lastLookAtMs = nowMs
    }

    public companion object {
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
