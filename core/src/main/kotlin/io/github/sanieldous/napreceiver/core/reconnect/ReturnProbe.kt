package io.github.sanieldous.napreceiver.core.reconnect

import io.github.sanieldous.napreceiver.core.stream.anyInChain
import io.github.sanieldous.napreceiver.core.stream.connectTimedOut
import io.github.sanieldous.napreceiver.core.stream.TlsProblem
import io.github.sanieldous.napreceiver.core.stream.homeNetworkMissing
import io.github.sanieldous.napreceiver.core.stream.tlsProblem
import io.github.sanieldous.napreceiver.core.stream.vpnBlocksHomeNetwork
import io.github.sanieldous.napreceiver.core.stream.vpnWithoutNameServer
import java.net.ConnectException
import java.net.NoRouteToHostException

/**
 * F16: how one attempt to connect failed, as far as the app can tell. The log names it (no address,
 * no name), the summary of an outage counts it, and [ReturnProbe] decides by it whether the wait
 * before the next attempt may be cut short.
 */
public enum class FailureKind(public val words: String) {
    /** The camera did not answer the TCP connect within its time limit (5 s). */
    TIMEOUT("timeout"),

    /** The camera's address answered the connect with a refusal: no RTSP service at that port. */
    REFUSED("refused"),

    /** No route to the camera's address: nobody answered for it in the network. */
    NO_ROUTE("no route"),

    /** The app's own rule gave no way to the camera (N4a); nothing was sent. */
    NO_WAY("no way to the camera"),

    /** The camera answered and refused the request with an RTSP status (a refused login too). */
    RTSP_STATUS("RTSP status"),

    /** The camera took the connection and ended it, or ended the stream. */
    ENDED_BY_CAMERA("ended by the camera"),

    /** The camera took the connection, but described no stream within the time of the attempt. */
    NO_DESCRIPTION("no description in time"),

    /** The stream was described, but no sound came within the time of the attempt. */
    NO_SOUND("no sound in time"),

    /** F4b: the camera's certificate was refused (changed, or never confirmed); nothing of RTSP was sent. */
    CERTIFICATE("certificate refused"),

    /** F4b: the TLS handshake failed, or the port speaks no TLS. */
    TLS("TLS failed"),

    /** Any other error of the player. */
    PLAYER_ERROR("player error"),
    ;

    /** Whether the TCP connect itself failed: the camera, or its port, was not there. */
    public val connectFailed: Boolean get() = this == TIMEOUT || this == REFUSED || this == NO_ROUTE

    public companion object {
        /**
         * The kind of [error], an error of the player or of the connect. [rtspStatus] is the status
         * of a request the camera refused, if the caller found one; [loginRefused] a refused login.
         * A time limit that ran out at any address of a name counts as a timeout, as in
         * [connectTimedOut]. Android names an unreachable host in a [ConnectException] with
         * EHOSTUNREACH in its message, so the messages are read as well.
         */
        public fun of(error: Throwable, rtspStatus: Int? = null, loginRefused: Boolean = false): FailureKind = when {
            error.homeNetworkMissing() || error.vpnBlocksHomeNetwork() || error.vpnWithoutNameServer() -> NO_WAY
            error.tlsProblem() == TlsProblem.CHANGED || error.tlsProblem() == TlsProblem.NOT_CONFIRMED -> CERTIFICATE
            error.tlsProblem() != null -> TLS
            error.connectTimedOut() -> TIMEOUT
            error.anyInChain { it is NoRouteToHostException || it.says("EHOSTUNREACH") || it.says("ENETUNREACH") } -> NO_ROUTE
            error.anyInChain { it is ConnectException } -> REFUSED
            loginRefused || rtspStatus != null -> RTSP_STATUS
            else -> PLAYER_ERROR
        }

        private fun Throwable.says(errno: String): Boolean = message?.contains(errno) == true
    }
}

/**
 * F16: looking at the camera during the wait before the next attempt (decision of 16.12.2026,
 * overnight test of issue #116). After an attempt whose TCP connect got no answer, nobody looked
 * at the camera until the next attempt; a camera back early in a wait of 4, 8 or 10 s was found
 * only at its end. During such a wait the app knocks at the RTSP port of the camera every
 * [INTERVAL_MS]: a plain TCP connect, over a way chosen by the rule of the attempts (N4a, but never
 * through a VPN app: [knocksOn]), closed at once
 * without a byte sent. Once one is taken, the waiting attempt runs at once.
 *
 * Only after a failed connect ([FailureKind.connectFailed]): a camera that takes the connection and
 * then refuses, ends it or stays silent would take every knock, and the knocks would turn the
 * waits into a stream of attempts. After those the waits stay as they are, and they protect the
 * camera. A knock that is taken leads to one attempt; if that one fails in any other way, its wait
 * has no knocks.
 */
public object ReturnProbe {
    /** Between two knocks in the first [FAST_FOR_MS] of an outage. */
    public const val INTERVAL_MS: Long = 1_000L

    /** Between two knocks later in an outage: a camera away for minutes is no longer seconds from back. */
    public const val SLOW_INTERVAL_MS: Long = 3_000L

    /** How long an outage knocks every [INTERVAL_MS]. */
    public const val FAST_FOR_MS: Long = 120_000L

    /** How long one knock waits for the answer: a camera in the home network answers in far less. */
    public const val TIMEOUT_MS: Int = 1_000

    /**
     * Whether to knock now. [lastFailure]: how the last attempt failed, null if unknown. [outage]:
     * monitoring is on and the watchdog says interrupted or alarm. [movePending]: an address found
     * by F38 is being tried, which has two attempts of its own. [afterKnock]: the last attempt was
     * the one a knock started; whatever it failed at, its wait has no knocks, so that a camera
     * that takes connections and then fails them in a way that looks like a failed connect can
     * never turn the waits into a stream of attempts.
     */
    public fun knocks(lastFailure: FailureKind?, outage: Boolean, movePending: Boolean, afterKnock: Boolean = false): Boolean =
        outage && !movePending && !afterKnock && lastFailure?.connectFailed == true

    /**
     * N4a: whether a way allows knocking. A way that checks each connection only after the connect
     * (through a VPN app: [checksAfterConnect]) sends the connect itself before it knows where it
     * went; through a VPN over mobile data that leaves the camera's address out, that is a packet
     * over plain mobile data. The attempts go there as before, the knocks do not add to them.
     * [hasWay] false: no way, no knock.
     */
    public fun knocksOn(hasWay: Boolean, checksAfterConnect: Boolean): Boolean = hasWay && !checksAfterConnect

    /**
     * When the next knock is due during a wait that ends at [attemptAtMs], or null if the attempt
     * comes about as soon. [lastKnockAtMs] is the last knock of this wait, or its beginning;
     * [outageForMs] how long the outage has been seen.
     */
    public fun nextKnockAt(lastKnockAtMs: Long, attemptAtMs: Long, outageForMs: Long = 0L): Long? {
        val next = lastKnockAtMs + if (outageForMs < FAST_FOR_MS) INTERVAL_MS else SLOW_INTERVAL_MS
        return next.takeIf { it + MIN_LEAD_MS <= attemptAtMs }
    }

    /** A knock this close before the attempt finds nothing the attempt would not. */
    private const val MIN_LEAD_MS = 500L
}

/**
 * N4, issue #116: an outage of hours must not fill the diagnostic log with one line per attempt.
 * The first [FULL_LINES] attempts of an outage are logged each, later ones only when something
 * changed (the kind of failure, the band of the Wi-Fi, the router's answer) and every [EVERY]th
 * attempt; the summary at the end counts them all. One per outage.
 */
public class OutageLines {
    private var kind: FailureKind? = null
    private var band: String? = null
    private var router: GatewayAnswer? = null

    /** Whether the line of failed attempt [number] is written. */
    public fun attempt(number: Int, kind: FailureKind, band: String?): Boolean {
        val writes = number < FULL_LINES || kind != this.kind || band != this.band || number % EVERY == 0
        this.kind = kind
        this.band = band
        return writes
    }

    /** Whether the router's answer after attempt [number] (0: at the beginning) is written. */
    public fun router(number: Int, answer: GatewayAnswer): Boolean {
        val writes = number < FULL_LINES || answer != router
        router = answer
        return writes
    }

    public companion object {
        /** Attempts 1 to 5 are logged each. */
        public const val FULL_LINES: Int = 6

        /** Later, every this many attempts a line comes anyway. */
        public const val EVERY: Int = 20
    }
}
