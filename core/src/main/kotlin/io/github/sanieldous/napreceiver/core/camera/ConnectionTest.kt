package io.github.sanieldous.napreceiver.core.camera

public enum class TrackKind { VIDEO, AUDIO, OTHER }

/** One track of a stream as the connection test found it (F3). */
public data class StreamTrack(
    val kind: TrackKind,
    /** The format as the stream names it, e.g. `video/avc`. */
    val mimeType: String,
    /** Picture size or sample rate, empty if unknown. */
    val detail: String = "",
) {
    /** The name people know the format by, e.g. "H.264". */
    public val formatName: String get() = StreamFormats.name(mimeType)
}

public enum class ConnectionFailure {
    /** The camera answers, but rejects user name or password. */
    AUTHENTICATION_FAILED,

    /** Nothing answers at this address in time. */
    NO_ANSWER,

    /** The app may not reach devices in the local network (N5a). */
    PERMISSION_MISSING,

    /** The camera answers, but the stream cannot be read. */
    STREAM_UNREADABLE,

    /** F15: monitoring is running, and a test would open a second connection to the camera. */
    MONITORING_RUNNING,
}

/** F3: what "Test connection" found out. */
public sealed interface ConnectionTestResult {

    public data class Reachable(val tracks: List<StreamTrack>) : ConnectionTestResult {
        /** Without sound there is nothing to monitor (F22a). */
        public val hasAudio: Boolean get() = tracks.any { it.kind == TrackKind.AUDIO }
    }

    public data class Failed(
        val reason: ConnectionFailure,
        /** A short technical note for the log and for bug reports. Never contains credentials. */
        val technical: String = "",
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
