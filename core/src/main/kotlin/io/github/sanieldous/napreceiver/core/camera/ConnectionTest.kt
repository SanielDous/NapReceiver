package io.github.sanieldous.napreceiver.core.camera

import io.github.sanieldous.napreceiver.core.stream.TlsPeer

public enum class TrackKind { VIDEO, AUDIO, OTHER }

/** One track of a stream as the connection test found it (F3). */
public data class StreamTrack(
    val kind: TrackKind,
    /** The format as the stream names it, e.g. `video/avc`. */
    val mimeType: String,
    /** Picture size or sample rate, empty if unknown. */
    val detail: String = "",
    /**
     * F8, F1, issue #323: a decoder of this phone takes the format, also beyond its stated
     * capabilities. A picture track no decoder takes counts as no picture, as in monitoring.
     */
    val playable: Boolean = true,
) {
    /** The name people know the format by, e.g. "H.264". */
    public val formatName: String get() = StreamFormats.name(mimeType)
}

public enum class ConnectionFailure {
    /** The camera answers, but rejects user name or password. */
    AUTHENTICATION_FAILED,

    /** Nothing answers at this address in time. */
    NO_ANSWER,

    /** As [NO_ANSWER], and the test went through a VPN app, which may send it into its tunnel (N4a). */
    NO_ANSWER_THROUGH_VPN,

    /** The phone is in no Wi-Fi and on no network cable, so the camera was not asked (N4a). */
    NO_WIFI,

    /** A VPN app refuses the way into the Wi-Fi and runs over mobile data, so the camera was not asked (N4a). */
    VPN_BLOCKS_HOME_NETWORK,

    /**
     * As [NO_ANSWER], and the test went through a VPN app over mobile data, as the settings allow
     * (N4a): the VPN may not lead into the network of the camera.
     */
    NO_ANSWER_THROUGH_VPN_OVER_MOBILE_DATA,

    /** With the VPN over mobile data allowed: no Wi-Fi, no cable, no hotspot and no usable VPN app (N4a). */
    NO_WIFI_OR_VPN,

    /**
     * With the VPN over mobile data allowed: the connection did not leave from an address of the
     * VPN and was closed before anything was sent (N4a).
     */
    NOT_IN_VPN,

    /**
     * With the VPN over mobile data allowed: the camera is stored by name and the VPN names no DNS
     * server, so the name was not looked up and the camera not asked (N4a).
     */
    VPN_WITHOUT_NAME_SERVER,

    /** The app may not reach devices in the local network (N5a). */
    PERMISSION_MISSING,

    /** The camera answers and says that it has no stream at this path (RTSP 404). */
    STREAM_NOT_FOUND,

    /** The camera answers, but the stream cannot be read. */
    STREAM_UNREADABLE,

    /** F15: monitoring is running, and a test would open a second connection to the camera. */
    MONITORING_RUNNING,

    /**
     * F4b: the camera (`rtsps://`) showed a certificate that is not remembered for it and that
     * Android does not trust; [ConnectionTestResult.Failed.certificate] is its fingerprint, for
     * the question whether to remember it. Nothing of RTSP was sent.
     */
    CERTIFICATE_NOT_CONFIRMED,

    /**
     * F4b: the camera showed another certificate than the one remembered for it; its fingerprint
     * is in [ConnectionTestResult.Failed.certificate]. Nothing of RTSP was sent.
     */
    CERTIFICATE_CHANGED,

    /** F4b: what answers at the address of an `rtsps://` camera speaks no TLS (plain RTSP, most likely). */
    NO_TLS,

    /** F4b: the TLS handshake with the camera failed. */
    TLS_FAILED,
}


/**
 * The answers of a camera that the connection test and monitoring can name. Media3's RTSP client
 * reports a refused request as the method and the status of the answer, for example
 * "DESCRIBE 404". Only that form counts: the error of a failed connect names ports, as in
 * "(port 40123)", and a local port that begins with 401 is no refused password.
 */
public object RtspAnswers {

    private val refused = Regex("\\b(?:OPTIONS|DESCRIBE|SETUP|PLAY|PAUSE|GET_PARAMETER|SET_PARAMETER|TEARDOWN) (\\d{3})\\b")

    /** The status of a refused request named in [message], or null if it names none. */
    public fun statusIn(message: String): Int? = refused.find(message)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * F22a: whether one of [messages], of an error and its causes, says the camera refused the
     * login. Media3 1.11.1 reports a 401 without a `WWW-Authenticate` header, which tells no way
     * to log in, as a malformed answer instead of "DESCRIBE 401"; that is a refusal as well.
     */
    public fun refusedLogin(messages: Sequence<String?>): Boolean =
        messages.any { message ->
            message != null && (statusIn(message) == STATUS_UNAUTHORIZED || UNAUTHORIZED_WITHOUT_CHALLENGE in message)
        }

    /** What a refused request with [status] means for the test, or null if it says nothing more. */
    public fun failureFor(status: Int): ConnectionFailure? = when (status) {
        STATUS_UNAUTHORIZED -> ConnectionFailure.AUTHENTICATION_FAILED
        STATUS_NOT_FOUND -> ConnectionFailure.STREAM_NOT_FOUND
        else -> null
    }

    private const val STATUS_UNAUTHORIZED = 401
    private const val STATUS_NOT_FOUND = 404

    /** The text of Media3's `ParserException` for a 401 that names no way to log in. */
    private const val UNAUTHORIZED_WITHOUT_CHALLENGE = "Missing WWW-Authenticate header in a 401 response"
}

/** F3: what "Test connection" found out. */
public sealed interface ConnectionTestResult {

    public data class Reachable(
        val tracks: List<StreamTrack>,
        /** F4b: the TLS connection of an `rtsps://` camera, null for plain RTSP. */
        val tls: TlsPeer? = null,
    ) : ConnectionTestResult {
        /** Without sound there is nothing to monitor (F22a). */
        public val hasAudio: Boolean get() = tracks.any { it.kind == TrackKind.AUDIO }

        /**
         * F8, F1, issue #323: a picture track this phone can play. One no decoder takes counts as
         * none: the camera is saved like one that sends sound only (issue #356: with words of its
         * own, [pictureUnplayable]).
         */
        public val hasPicture: Boolean get() = tracks.any { it.kind == TrackKind.VIDEO && it.playable }

        /**
         * Issue #356: the stream describes a picture track, but no decoder of this phone takes any
         * of them. The pages say so in words of their own ("dieses Handy kann das Bild nicht zeigen").
         */
        public val pictureUnplayable: Boolean get() = !hasPicture && tracks.any { it.kind == TrackKind.VIDEO }

        /** Issue #356: the formats of the picture tracks no decoder of this phone takes, e.g. `video/hevc`. */
        public val unplayablePictureFormats: Set<String>
            get() = tracks.filter { it.kind == TrackKind.VIDEO && !it.playable }.map { it.mimeType.trim().lowercase() }.toSet()

        /** The tracks to name on the page: a picture track no decoder takes is no picture (issue #323). */
        public val shownTracks: List<StreamTrack> get() = tracks.filter { it.kind != TrackKind.VIDEO || it.playable }
    }

    public data class Failed(
        val reason: ConnectionFailure,
        /** A short technical note for the log and for bug reports. Never contains credentials. */
        val technical: String = "",
        /**
         * F4b: the fingerprint of the certificate the camera showed, for
         * [ConnectionFailure.CERTIFICATE_NOT_CONFIRMED] and [ConnectionFailure.CERTIFICATE_CHANGED];
         * empty otherwise.
         */
        val certificate: String = "",
        /**
         * F4b: for [ConnectionFailure.CERTIFICATE_CHANGED], the certificate remembered for the
         * address, which the camera no longer showed; empty otherwise.
         */
        val rememberedCertificate: String = "",
    ) : ConnectionTestResult
}

public object StreamFormats {

    private val names = mapOf(
        "video/avc" to "H.264",
        "video/hevc" to "H.265",
        "video/mp4v-es" to "MPEG-4",
        "video/x-vnd.on2.vp8" to "VP8",
        "video/x-vnd.on2.vp9" to "VP9",
        "audio/g711-alaw" to "G.711 A-law",
        "audio/g711-mlaw" to "G.711 µ-law",
        "audio/mp4a-latm" to "AAC",
        "audio/opus" to "Opus",
        "audio/ac3" to "AC-3",
        "audio/raw" to "PCM",
        "audio/amr" to "AMR",
        "audio/amr-wb" to "AMR-WB",
    )

    /** The common name of a format, or the technical name if it has none here. */
    public fun name(mimeType: String): String {
        val key = mimeType.trim().lowercase()
        return names[key] ?: key.substringAfter('/').ifEmpty { "?" }
    }
}
