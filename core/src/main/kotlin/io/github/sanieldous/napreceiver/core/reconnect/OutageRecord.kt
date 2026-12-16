package io.github.sanieldous.napreceiver.core.reconnect

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException

/**
 * N4, issue #116: what one outage looked like, for one line in the diagnostic log when it is over.
 * Never an address, a name or an SSID: counts, kinds and times only.
 *
 * [sinceMs] is the last healthy moment of the stream (the watchdog's outage time), [detectedAtMs]
 * when the outage was seen.
 */
public class OutageRecord(public val sinceMs: Long, public val detectedAtMs: Long) {
    private val kinds = LinkedHashMap<FailureKind, Int>()

    /** The attempts that failed during the outage. */
    public var failedAttempts: Int = 0
        private set

    /** The knocks at the camera's port during the waits ([ReturnProbe]). */
    public var knocks: Int = 0
        private set

    /** Whether the alarm came during the outage. */
    public var alarm: Boolean = false
        private set

    public fun attemptFailed(kind: FailureKind) {
        failedAttempts++
        kinds[kind] = (kinds[kind] ?: 0) + 1
    }

    /**
     * The attempt counted as [from] failed as [to] after all: an attempt that ran out before its
     * connect gave up ([FailureKind.NO_DESCRIPTION]) learns later that the connect got no answer.
     */
    public fun amend(from: FailureKind, to: FailureKind) {
        val count = kinds[from] ?: return
        if (count == 1) kinds.remove(from) else kinds[from] = count - 1
        kinds[to] = (kinds[to] ?: 0) + 1
    }

    public fun knocked() {
        knocks++
    }

    public fun alarmCame() {
        alarm = true
    }

    /** The kinds of the failed attempts with their counts, in the order they first came. */
    public fun kindsText(): String =
        if (kinds.isEmpty()) "none" else kinds.entries.joinToString { (kind, count) -> "${kind.words} $count" }

    /** The line for the end of the outage at [nowMs], with the guess about a restart of the camera. */
    public fun summary(nowMs: Long, restart: RestartVerdict): String =
        "outage over: ${seconds(nowMs - sinceMs)} s from the last data to the return " +
            "(seen after ${seconds(detectedAtMs - sinceMs)} s), " +
            "failed attempts $failedAttempts (${kindsText()}), knocks $knocks, " +
            "alarm ${if (alarm) "yes" else "no"}, camera restarted: ${restart.words}"

    private fun seconds(ms: Long): String {
        val tenths = (ms.coerceAtLeast(0L) + TENTH_MS / 2) / TENTH_MS
        return "${tenths / TENTHS}.${tenths % TENTHS}"
    }

    private companion object {
        const val TENTH_MS = 100L
        const val TENTHS = 10L
    }
}

/** Whether the camera restarted during an outage, as far as its description of the stream tells. */
public enum class RestartVerdict(public val words: String) {
    LIKELY("likely"),
    UNLIKELY("unlikely"),
    UNKNOWN("unknown"),
}

/**
 * The `o=` line of the camera's description of a stream (SDP, RFC 4566): session id and version.
 * Many RTSP servers (live555 among them) write the time they set the stream up there, so a new
 * value after an outage is a sign that the server, and so the camera, started again. Others write
 * fixed values or new ones for every session; [CameraRestarts] tells these apart.
 */
public data class SdpOrigin(val sessionId: String, val sessionVersion: String) {
    public companion object {
        /**
         * The origin in [text], an RTSP message with its body as Media3 logs it, or null if it holds
         * none. The address in that line is never kept.
         */
        public fun find(text: String): SdpOrigin? = text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("o=") }
            ?.removePrefix("o=")
            ?.split(' ')
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.size >= ORIGIN_FIELDS }
            ?.let { SdpOrigin(it[1], it[2]) }

        /** Username, id, version, network type, address type, address. */
        private const val ORIGIN_FIELDS = 3
    }
}

/**
 * Compares the origin of each stream's sessions that came to "connected" with the one before.
 * Only a stream whose origin stayed the same over a reconnect before can say "restarted": for a
 * server that writes a new origin into every session, a new one means nothing. Kept per stream:
 * the main and the background stream may have origins of their own. The keys stay in memory.
 */
public class CameraRestarts {
    private class Seen(val origin: SdpOrigin, val stable: Boolean?)

    private val streams = HashMap<String, Seen>()

    /** A session of [stream] is connected with [origin]; the verdict against the one before. */
    public fun connected(stream: String, origin: SdpOrigin?): RestartVerdict {
        if (origin == null) return RestartVerdict.UNKNOWN
        val before = streams[stream]
        val verdict = when {
            before == null -> RestartVerdict.UNKNOWN
            before.origin == origin -> RestartVerdict.UNLIKELY
            before.stable == true -> RestartVerdict.LIKELY
            else -> RestartVerdict.UNKNOWN
        }
        streams[stream] = Seen(origin, stable = before?.let { it.origin == origin })
        return verdict
    }
}

/**
 * What Android tells about the Wi-Fi without the location permission: signal, link speed and
 * frequency; never the name of the network or of the access point (both are hidden without it).
 * Null where Android gave nothing.
 */
public data class WifiLink(val rssiDbm: Int?, val linkMbps: Int?, val frequencyMhz: Int?) {
    /** For the log, such as "Wi-Fi -61 dBm, 5 GHz, 433 Mbit/s". */
    public fun words(): String {
        val parts = listOfNotNull(
            rssiDbm?.let { "$it dBm" },
            band()?.let { "$it GHz" },
            linkMbps?.let { "$it Mbit/s" },
        )
        return if (parts.isEmpty()) "Wi-Fi unknown" else "Wi-Fi " + parts.joinToString()
    }

    /** The band of [frequencyMhz], or null. */
    public fun band(): String? = when (frequencyMhz) {
        null -> null
        in 2_400..2_500 -> "2.4"
        in 4_900..5_899 -> "5"
        in 5_925..7_125 -> "6"
        else -> null
    }

    public companion object {
        /**
         * From the values of Android's `WifiInfo`, which marks unknown ones with values outside of
         * what a link can have (an RSSI of -127, a speed or frequency of -1).
         */
        public fun of(rssiDbm: Int, linkMbps: Int, frequencyMhz: Int): WifiLink = WifiLink(
            rssiDbm.takeIf { it in MIN_RSSI..MAX_RSSI },
            linkMbps.takeIf { it > 0 },
            frequencyMhz.takeIf { it > 0 },
        )

        private const val MIN_RSSI = -126
        private const val MAX_RSSI = 0
    }
}

/**
 * Whether the router of the home network answered a TCP connect: a connection taken or refused
 * are both an answer, so the Wi-Fi itself carries packets. No answer says only that: a router may
 * drop connects to its DNS port, so it is no proof that the Wi-Fi is down.
 */
public enum class GatewayAnswer(public val words: String) {
    ANSWERS("answers"),
    /** Some routers drop connects to a closed port; so this says no more than that. */
    SILENT("no answer at its DNS port"),
    UNKNOWN("unknown"),
    ;

    public companion object {
        /** From how the connect ended: [error] null if it was taken. */
        public fun of(error: Throwable?): GatewayAnswer = when {
            error == null -> ANSWERS
            error is SocketTimeoutException -> SILENT
            error is NoRouteToHostException || error.says("EHOSTUNREACH") || error.says("ENETUNREACH") -> SILENT
            error is ConnectException -> ANSWERS
            else -> UNKNOWN
        }

        private fun Throwable.says(errno: String): Boolean =
            generateSequence(this) { it.cause }.any { it.message?.contains(errno) == true }
    }
}
