package io.github.sanieldous.napreceiver.core.watchdog

/**
 * F19, F19a: which sound formats of a camera count as sent continuously, so that missing decoded
 * sound alone is an outage while data still arrives (for instance the picture).
 *
 * G.711 (A-law and µ-law) sends at a fixed rate in silence too. AAC is treated the same way
 * (decision of 22.12.2026, issue #261): ordinary AAC cameras send a frame every few dozen
 * milliseconds, also in a quiet room, and without this a camera whose sound died while its picture
 * went on stayed "connected" without sound for ever. The price is the limit in spec section 7: an
 * AAC camera that sends nothing in silence alarms in a quiet room. Every other format (Opus, AMR,
 * PCM, AC-3, unknown) keeps F19a: data alone keeps a standing connection.
 *
 * The names are the MIME types Media3 1.11.1 gives the audio track of an RTSP stream
 * (`RtpPayloadFormat.getMimeTypeFromRtpMediaType`): both packings of AAC in RTP, MPEG4-GENERIC
 * (RFC 3640) and MP4A-LATM (RFC 6416), become `audio/mp4a-latm`.
 */
public object SoundFormats {

    public const val G711_A_LAW: String = "audio/g711-alaw"
    public const val G711_MU_LAW: String = "audio/g711-mlaw"
    public const val AAC: String = "audio/mp4a-latm"

    private val continuous = setOf(G711_A_LAW, G711_MU_LAW, AAC)

    /** Whether a camera with sound of [mimeType] counts as sending continuously (F19). */
    public fun sentContinuously(mimeType: String?): Boolean = mimeType?.trim()?.lowercase() in continuous
}
