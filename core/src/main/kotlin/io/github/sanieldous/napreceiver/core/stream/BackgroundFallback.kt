package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.discovery.PickedAddress

/**
 * F18b: how an attempt to connect ended before the first decoded sound of its session. Only some
 * of these are faults of the stream itself; the others would hit the main stream alike.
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

    /** The camera refused the request for this stream with a status 4xx other than 401, as 404 for an unknown path. */
    STREAM_REFUSED,

    /** The camera refused with a status of its own trouble (5xx, as 503 when it is busy, F18a). */
    CAMERA_REFUSED,

    /** The stream was described, but the player could not play it, or the session ended before any sound. */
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
            in CLIENT_ERRORS -> STREAM_REFUSED
            else -> CAMERA_REFUSED
        }

        private const val STATUS_UNAUTHORIZED = 401
        private val CLIENT_ERRORS = 400..499
    }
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
     * An attempt to [url] ended with [failure]. Returns true if this makes the fallback active
     * now: the attempt went to a background stream of its own, no decoded sound of its session
     * had arrived ([soundArrived] false), and the failure is the stream's own ([isStreamsOwn]).
     * Once active, it stays; later failures return false.
     */
    public fun attemptFailed(
        url: String,
        failure: AttemptFailure,
        soundArrived: Boolean,
        mainUrl: String,
        backgroundUrl: String,
    ): Boolean {
        if (active || soundArrived) return false
        if (!hasOwnBackgroundStream(mainUrl, backgroundUrl) || url != backgroundUrl) return false
        if (!isStreamsOwn(failure, ownServer(mainUrl, backgroundUrl))) return false
        active = true
        reason = failure
        return true
    }

    public companion object {

        /** F2: a background address that differs from the main one; an empty one means the main stream. */
        public fun hasOwnBackgroundStream(mainUrl: String, backgroundUrl: String): Boolean =
            backgroundUrl.isNotBlank() && backgroundUrl != mainUrl

        /**
         * Whether the background stream is served by another server than the main stream: another
         * host or port, as a go2rtc beside the camera. Only then does "no answer" say something
         * about the background stream and not about the camera.
         */
        public fun ownServer(mainUrl: String, backgroundUrl: String): Boolean {
            val mainHost = PickedAddress.hostOf(mainUrl)?.lowercase()
            val backgroundHost = PickedAddress.hostOf(backgroundUrl)?.lowercase()
            return mainHost != backgroundHost || PickedAddress.portOf(mainUrl) != PickedAddress.portOf(backgroundUrl)
        }

        /**
         * F18b: whether [failure] is the background stream's own fault, so that the main stream
         * may well work. A failure that would hit the main stream alike is not: no way to the
         * camera, a refused login, a camera in trouble (5xx) and, on the camera's own server, no
         * answer at all.
         */
        public fun isStreamsOwn(failure: AttemptFailure, ownServer: Boolean): Boolean = when (failure) {
            AttemptFailure.STREAM_REFUSED,
            AttemptFailure.UNREADABLE,
            AttemptFailure.NO_AUDIO_TRACK,
            AttemptFailure.NO_SOUND -> true
            AttemptFailure.NO_ANSWER -> ownServer
            AttemptFailure.NO_WAY,
            AttemptFailure.LOGIN_REFUSED,
            AttemptFailure.CAMERA_REFUSED -> false
        }
    }
}
