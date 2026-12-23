package io.github.sanieldous.napreceiver.core.discovery

import io.github.sanieldous.napreceiver.core.stream.CameraTls
import io.github.sanieldous.napreceiver.core.stream.RtspUrl

/**
 * What picking a camera from the search does to a stream address. The search knows where the
 * camera is, not which stream it offers there: an address that is already typed keeps its path and
 * only moves to the new place.
 */
public object PickedAddress {

    public const val DEFAULT_PORT: Int = 554

    /** F4b: the port an address names, or the usual one of its scheme: 554, or 322 for `rtsps://`. */
    private fun defaultPortOf(scheme: String): Int = if (scheme.equals("rtsps://", ignoreCase = true)) CameraTls.DEFAULT_PORT else DEFAULT_PORT

    /** Host of an RTSP address, null if the text is none. */
    public fun hostOf(url: String): String? = PATTERN.find(url.trim())?.groupValues?.get(HOST)

    /** Port of an RTSP address, the usual one if it names none. */
    public fun portOf(url: String): Int {
        val groups = PATTERN.find(url.trim())?.groupValues ?: return DEFAULT_PORT
        return groups[PORT].toIntOrNull()?.takeIf { it in 1..65535 } ?: defaultPortOf(groups[SCHEME])
    }

    /**
     * F4b, review of PR #276 (S2): a stream the camera named, [found], in the form the user keeps.
     * The camera names its streams as `rtsp://` (ONVIF, the template probe); for a camera the user
     * entered with `rtsps://`, the encrypted address of the same stream is kept: the one of
     * [current] that is `rtsps://` at the same host with the same path. Any other stays as found,
     * and the page says that it is unencrypted ([plainBeside]).
     */
    public fun keepingEncryption(found: String, current: List<String>): String {
        if (RtspUrl.isSecure(found)) return found
        val groups = PATTERN.find(found.trim())?.groupValues ?: return found
        return current.firstOrNull { address ->
            val other = PATTERN.find(address.trim())?.groupValues
            RtspUrl.isSecure(address) && other != null &&
                other[HOST].equals(groups[HOST], ignoreCase = true) && other[REST].ifEmpty { "/" } == groups[REST].ifEmpty { "/" }
        }?.trim() ?: found
    }

    /** F4b: whether one of [current] is `rtsps://` and one of [found] is not: choosing it drops the encryption. */
    public fun plainBeside(found: List<String>, current: List<String>): Boolean =
        current.any(RtspUrl::isSecure) && found.any { !RtspUrl.isSecure(it) }

    /** Whether [host] is written as an IPv4 address and not as a name. */
    public fun isIpv4(host: String): Boolean =
        host.split('.').let { parts -> parts.size == 4 && parts.all { it.length in 1..3 && it.all(Char::isDigit) && it.toInt() <= 255 } }

    /** Whether the address names a stream, that is more than the place of the camera. */
    public fun hasPath(url: String): Boolean =
        PATTERN.find(url.trim())?.groupValues?.get(REST).orEmpty().trimStart('/').isNotEmpty()

    /**
     * [url] moved to [host]. The port stays if the camera answered on it or the port search found
     * nothing; otherwise the first port that answered is taken. Text that is no RTSP address
     * becomes the plain address of the camera. F4b: an `rtsps://` address keeps its port: the port
     * search only knows plain RTSP.
     */
    public fun moved(url: String, host: String, ports: List<Int>): String {
        val match = PATTERN.find(url.trim())
            ?: return "rtsp://$host:${ports.firstOrNull() ?: DEFAULT_PORT}/"
        val groups = match.groupValues
        val oldPort = groups[PORT].toIntOrNull() ?: defaultPortOf(groups[SCHEME])
        val secure = groups[SCHEME].equals("rtsps://", ignoreCase = true)
        val port = if (secure || ports.isEmpty() || oldPort in ports) oldPort else ports.first()
        return groups[SCHEME] + groups[USER] + host + ":" + port + groups[REST].ifEmpty { "/" }
    }

    /**
     * The stream a camera names, at the place the user knows the camera at: port and path come
     * from [uri], the host is [host], and a user name in it is dropped. Null if [uri] is no RTSP
     * address the app can use.
     */
    public fun streamAt(uri: String, host: String): String? {
        val groups = PATTERN.find(uri.trim())?.groupValues ?: return null
        val port = groups[PORT].ifEmpty { defaultPortOf(groups[SCHEME]).toString() }.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return groups[SCHEME].lowercase() + host + ":" + port + groups[REST].ifEmpty { "/" }
    }

    private val PATTERN = Regex("^(rtsps?://)([^/@]*@)?([^/:?#\\[\\]@]+)(?::(\\d{1,5}))?([/?#].*)?$", RegexOption.IGNORE_CASE)
    private const val SCHEME = 1
    private const val USER = 2
    private const val HOST = 3
    private const val PORT = 4
    private const val REST = 5
}
