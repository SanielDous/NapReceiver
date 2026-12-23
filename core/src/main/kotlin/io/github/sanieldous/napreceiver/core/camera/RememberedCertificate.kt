package io.github.sanieldous.napreceiver.core.camera

import io.github.sanieldous.napreceiver.core.settings.ImportedPassword
import io.github.sanieldous.napreceiver.core.stream.CameraTls
import io.github.sanieldous.napreceiver.core.stream.CertificateFingerprint
import io.github.sanieldous.napreceiver.core.stream.RtspUrl

/**
 * F4b: a certificate the user accepted for an `rtsps://` address of a camera, and the place it was
 * shown at: host and port ([endpoint]). A camera may have two such places, its main and its
 * background stream (F2), each with its own certificate (review of PR #276, S6).
 */
public data class AcceptedCertificate(
    /** Where it was accepted: host (as [ImportedPassword] compares hosts) and port, "host:port". */
    val endpoint: String,
    /** 64 hex digits ([CertificateFingerprint]). */
    val fingerprint: String,
) {
    /** Whether it belongs to [url]: an `rtsps://` address at the same host and port. */
    public fun holdsFor(url: String): Boolean = RememberedCertificates.endpointOf(url) == endpoint

    override fun toString(): String = "AcceptedCertificate($endpoint, ${CertificateFingerprint.short(fingerprint)})"

    public companion object {
        /** The certificate [fingerprint] accepted at [url]; null if it is no `rtsps://` address or no fingerprint. */
        public fun at(url: String, fingerprint: String): AcceptedCertificate? {
            val endpoint = RememberedCertificates.endpointOf(url) ?: return null
            val hex = CertificateFingerprint.normalized(fingerprint) ?: return null
            return AcceptedCertificate(endpoint, hex)
        }
    }
}

/**
 * F4b, S7: the certificates remembered for one camera, one for each place (host and port) of its
 * `rtsps://` addresses. They are kept beside the camera on this phone, never in its settings: no
 * settings file carries one, so that a file can never bring a certificate nobody saw here.
 *
 * One stays only while an address of the camera still names its place ([keptFor]): a new host or
 * port, by the page of the camera or by a settings file, or an address that is no longer
 * `rtsps://`, takes it away, and the next check asks again.
 */
public data class RememberedCertificates(val pins: Map<String, String> = emptyMap()) {

    /** The certificate remembered for [url]; empty if none is. */
    public fun pinFor(url: String): String = endpointOf(url)?.let(pins::get).orEmpty()

    /** The one remembered for [url], with its place; null if none is. */
    public fun at(url: String): AcceptedCertificate? = endpointOf(url)?.let { place -> pins[place]?.let { AcceptedCertificate(place, it) } }

    /** These with [accepted] in place of what was remembered at its place. */
    public fun with(accepted: AcceptedCertificate): RememberedCertificates = RememberedCertificates(pins + (accepted.endpoint to accepted.fingerprint))

    /** Those whose place is still that of the camera's [mainUrl] or [backgroundUrl]. */
    public fun keptFor(mainUrl: String, backgroundUrl: String): RememberedCertificates {
        val places = setOfNotNull(endpointOf(mainUrl), endpointOf(backgroundUrl))
        return RememberedCertificates(pins.filterKeys { it in places })
    }

    public fun isEmpty(): Boolean = pins.isEmpty()

    /** As stored: "host:port=fingerprint" entries, separated by spaces. */
    public fun encoded(): String = pins.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value}" }

    override fun toString(): String = "RememberedCertificates(${pins.entries.joinToString { "${it.key}=${CertificateFingerprint.short(it.value)}" }})"

    public companion object {
        /** What [encoded] wrote; entries that are no place and fingerprint are left out. */
        public fun decoded(text: String?): RememberedCertificates = RememberedCertificates(
            text.orEmpty().split(' ').mapNotNull { entry ->
                val place = entry.substringBeforeLast('=', "")
                val hex = CertificateFingerprint.normalized(entry.substringAfterLast('=', ""))
                if (place.isEmpty() || hex == null) null else place to hex
            }.toMap(),
        )

        /**
         * The place of an `rtsps://` address, "host:port" with the host as [ImportedPassword]
         * compares hosts and the port 322 if it names none; null for any other address.
         */
        public fun endpointOf(url: String): String? {
            if (!RtspUrl.isSecure(url)) return null
            val host = ImportedPassword.hostOf(url) ?: return null
            val trimmed = url.trim()
            val start = trimmed.indexOf("://") + 3
            val end = trimmed.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) trimmed.length else it }
            val hostAndPort = trimmed.substring(start, end).substringAfterLast('@')
            val afterHost = if (hostAndPort.startsWith('[')) hostAndPort.substringAfter(']') else hostAndPort.substringAfter(':', "").let { if (it.isEmpty()) "" else ":$it" }
            // hostOf accepted the address, so a port, if any, is ":" and digits.
            val port = afterHost.removePrefix(":").toIntOrNull()?.takeIf { it in 1..65535 } ?: CameraTls.DEFAULT_PORT
            return "$host:$port"
        }
    }
}
