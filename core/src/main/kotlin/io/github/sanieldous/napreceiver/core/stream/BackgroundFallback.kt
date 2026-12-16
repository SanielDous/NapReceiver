package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.discovery.PickedAddress
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * F18b: how an attempt to connect failed, before the first decoded sound of its session or, for
 * [BackgroundFallback.endedEarly], soon after it. Only some of these are faults of the stream
 * itself; the others would hit the main stream alike.
 */
public enum class AttemptFailure {
    /** N4a, N5a: no way to the camera by the app's rule, a VPN, or the permission; nothing was sent. */
    NO_WAY,

    /** The camera refused the login (RTSP 401). */
    LOGIN_REFUSED,

    /**
     * Nothing answered: the connect timed out, was refused or found no route, or the other side
     * closed or failed before it described a stream (F16, F22a "Geantwortet").
     */
    NO_ANSWER,

    /**
     * The camera refused the request for this stream with a status 4xx that is about the stream:
     * 404 for an unknown path, and the like (400, 403, 410, 415, ...).
     */
    STREAM_REFUSED,

    /**
     * The camera refused with a status that says it is busy or in trouble: 5xx (503 when it has too
     * many connections, F18a), 406 Not Acceptable and 453 Not Enough Bandwidth.
     */
    CAMERA_REFUSED,

    /**
     * The stream was described, but the player could not play it, or the session ended: the camera
     * ended the connection, or the stream ended.
     */
    UNREADABLE,

    /** The stream was described without an audio track. */
    NO_AUDIO_TRACK,

    /** The stream was described, but no sound came until the attempt ran out of time (F22a, "Zeit für den Versuch"). */
    NO_SOUND,
    ;

    public companion object {
        /** The failure for a request the camera refused with RTSP [status]. */
        public fun ofRefusal(status: Int): AttemptFailure = when (status) {
            STATUS_UNAUTHORIZED -> LOGIN_REFUSED
            in BUSY -> CAMERA_REFUSED
            in CLIENT_ERRORS -> STREAM_REFUSED
            else -> CAMERA_REFUSED
        }

        private const val STATUS_UNAUTHORIZED = 401
        private val BUSY = setOf(406, 453)
        private val CLIENT_ERRORS = 400..499
    }
}

/**
 * F18b: an attempt whose session failed, with what the service knows about it: before its first
 * decoded sound, or after it ([soundArrived]).
 */
public data class FailedAttempt(
    /** The address the attempt went to. */
    val url: String,
    val failure: AttemptFailure,
    /**
     * Decoded sound of the attempt's session arrived; then it failed as an outage, not as a
     * stream, unless it ended early ([BackgroundFallback.endedEarly]).
     */
    val soundArrived: Boolean = false,
    /** How long before the failure the first decoded sound of the session came; zero without sound. */
    val soundFor: Duration = Duration.ZERO,
    /**
     * Data of the session kept arriving until the attempt ended. Only then is [AttemptFailure.NO_SOUND]
     * the stream's: a session that stalled after the answers is more likely the network.
     */
    val dataUntilEnd: Boolean = true,
    /**
     * No sign since the attempt began that the way to the camera went (F21, N4a). Without it, a read
     * error ([AttemptFailure.UNREADABLE]) or no answer is more likely the network than the stream.
     */
    val wayStood: Boolean = true,
    /**
     * F5b: the session renewed one of the same stream that had played for hours. Whatever ends it
     * is an outage of a stream that works, never the stream's own failure: the next attempt goes to
     * the same stream, as after any session that played.
     */
    val renewal: Boolean = false,
)

/** F18b: what a failed attempt means for the stream of the next one. */
public enum class FallbackStep {
    /** Nothing changes. */
    NONE,

    /**
     * The main stream from now on, and the failure is not told to the watchdog: it was no outage of
     * its own, the watchdog's clocks go on as they are, and the next attempt begins at once.
     */
    QUIET,

    /**
     * The main stream from now on, but the failure is told to the watchdog as always: the stream
     * counted as connected, and only the watchdog's own clocks may end that (the alarm then comes
     * exactly as without the fallback).
     */
    REPORTED,
}

/** The stream an attempt goes to: its address and whether only its audio track is asked for (F10b). */
public data class WantedStream(val url: String, val audioOnly: Boolean)

/**
 * F18b: falls back from a background stream of its own (F2) to the main stream when the background
 * stream itself fails, and stays there for the rest of the monitoring run. One instance per run;
 * there is no way back on purpose (see the spec for why).
 *
 * Pure logic, no clock: the watchdog keeps its own clocks, and nothing here touches them.
 */
public class BackgroundFallback {

    /** The background stream failed in this run; the main stream is used in every mode. */
    public var active: Boolean = false
        private set

    /** What failed, for the log; null while the fallback is not active. */
    public var reason: AttemptFailure? = null
        private set

    /** The fallback came from a session that brought sound and ended early ([endedEarly]). */
    public var endedEarly: Boolean = false
        private set

    /** The reason as the log names it: `ended_early` or the failure (`stream_refused`); null while not active. */
    public val logReason: String?
        get() = if (endedEarly) ENDED_EARLY else reason?.name?.lowercase()

    /**
     * The stream for the mode of now: the main stream in the foreground (F5), in the background
     * the background stream (F2) with the track selection of F10b, or the main stream with both
     * tracks once the fallback is active. The test for sound alone (F10b) was made on the
     * background stream's address, so it says nothing about the main stream.
     */
    public fun wanted(foreground: Boolean, mainUrl: String, backgroundUrl: String, audioOnlyInBackground: Boolean): WantedStream =
        if (foreground || active) {
            WantedStream(mainUrl, audioOnly = false)
        } else {
            WantedStream(backgroundUrl.ifBlank { mainUrl }, audioOnlyInBackground)
        }

    /**
     * [attempt] failed. The fallback becomes active if the attempt went to a background stream of
     * its own and either no decoded sound of its session had arrived and the failure is the
     * stream's own ([isStreamsOwn]), or the session brought sound and ended early ([endedEarly]).
     * [connected]: the watchdog counts the stream as connected; then the failure is still told to
     * it ([FallbackStep.REPORTED]). Once active, it stays; later failures give [FallbackStep.NONE].
     */
    public fun attemptFailed(attempt: FailedAttempt, mainUrl: String, backgroundUrl: String, connected: Boolean): FallbackStep {
        if (active) return FallbackStep.NONE
        if (!hasOwnBackgroundStream(mainUrl, backgroundUrl) || attempt.url != backgroundUrl) return FallbackStep.NONE
        if (attempt.renewal) return FallbackStep.NONE
        val early = attempt.soundArrived
        if (early && !endedEarly(attempt)) return FallbackStep.NONE
        if (!early && !isStreamsOwn(attempt, ownServer(mainUrl, backgroundUrl))) return FallbackStep.NONE
        active = true
        reason = attempt.failure
        endedEarly = early
        return if (connected) FallbackStep.REPORTED else FallbackStep.QUIET
    }

    public companion object {

        /**
         * F18b: a session that brought sound and ends by itself sooner than this after its first
         * sound counts as a failure of the stream. Well above the stabilisation time of 3 s (F22b):
         * a stream that ends before that never ends an outage, so every attempt to it leads to the
         * alarm, and one that lives a few seconds longer still gives an outage each time. Well
         * below the life of a stream that works: what ends one that played for longer is an outage.
         */
        public val EARLY_END: Duration = 10.seconds

        /** The reason the log names for [endedEarly]. */
        public const val ENDED_EARLY: String = "ended_early"

        /**
         * F18b: [attempt]'s session brought sound and then ended by itself, by a reason of the
         * stream, less than [EARLY_END] after its first sound: the camera ended the connection or
         * the stream, the player could not go on (both [AttemptFailure.UNREADABLE], only while the
         * way to the camera stood), or the camera refused the stream ([AttemptFailure.STREAM_REFUSED]).
         * A session that stalled ([AttemptFailure.NO_SOUND]) or got no answer is more likely the
         * network, and the reasons that would hit the main stream alike never count.
         */
        public fun endedEarly(attempt: FailedAttempt): Boolean {
            if (!attempt.soundArrived || attempt.soundFor >= EARLY_END) return false
            return when (attempt.failure) {
                AttemptFailure.STREAM_REFUSED -> true
                AttemptFailure.UNREADABLE -> attempt.wayStood
                else -> false
            }
        }

        /** F2: a background address that differs from the main one; an empty one means the main stream. */
        public fun hasOwnBackgroundStream(mainUrl: String, backgroundUrl: String): Boolean =
            backgroundUrl.isNotBlank() && backgroundUrl != mainUrl

        /**
         * Whether the background stream is surely served by another server than the main stream,
         * as a go2rtc beside the camera: another port, or two IP addresses that differ, or two
         * names that differ. A name beside an IP address may be the same camera, written twice; that
         * counts as the camera's own server. Only for another server does "no answer" say something
         * about the background stream and not about the camera.
         */
        public fun ownServer(mainUrl: String, backgroundUrl: String): Boolean {
            if (PickedAddress.portOf(mainUrl) != PickedAddress.portOf(backgroundUrl)) return true
            val mainHost = PickedAddress.hostOf(mainUrl)?.lowercase() ?: return false
            val backgroundHost = PickedAddress.hostOf(backgroundUrl)?.lowercase() ?: return false
            if (PickedAddress.isIpv4(mainHost) != PickedAddress.isIpv4(backgroundHost)) return false
            return mainHost != backgroundHost
        }

        /**
         * F18b: whether the failure of [attempt] is the background stream's own fault, so that the
         * main stream may well work. A failure that would hit the main stream alike is not: no way
         * to the camera, a refused login, a busy camera, a network that went, and, on the
         * camera's own server, no answer at all.
         */
        public fun isStreamsOwn(attempt: FailedAttempt, ownServer: Boolean): Boolean = when (attempt.failure) {
            AttemptFailure.STREAM_REFUSED,
            AttemptFailure.NO_AUDIO_TRACK -> true
            AttemptFailure.NO_SOUND -> attempt.dataUntilEnd
            AttemptFailure.UNREADABLE -> attempt.wayStood
            AttemptFailure.NO_ANSWER -> ownServer && attempt.wayStood
            AttemptFailure.NO_WAY,
            AttemptFailure.LOGIN_REFUSED,
            AttemptFailure.CAMERA_REFUSED -> false
        }
    }
}
