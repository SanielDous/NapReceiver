package io.github.sanieldous.napreceiver.core.discovery

/**
 * What picking a camera from the search does to a stream address. The search knows where the
 * camera is, not which stream it offers there: an address that is already typed keeps its path and
 * only moves to the new place.
 */
public object PickedAddress {

    public const val DEFAULT_PORT: Int = 554

    /** Host of an RTSP address, null if the text is none. */
    public fun hostOf(url: String): String? = PATTERN.find(url.trim())?.groupValues?.get(HOST)

    /** Port of an RTSP address, the usual one if it names none. */
    public fun portOf(url: String): Int =
        PATTERN.find(url.trim())?.groupValues?.get(PORT)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT

    /** Whether [host] is written as an IPv4 address and not as a name. */
    public fun isIpv4(host: String): Boolean =
        host.split('.').let { parts -> parts.size == 4 && parts.all { it.length in 1..3 && it.all(Char::isDigit) && it.toInt() <= 255 } }

    /** Whether the address names a stream, that is more than the place of the camera. */
    public fun hasPath(url: String): Boolean =
        PATTERN.find(url.trim())?.groupValues?.get(REST).orEmpty().trimStart('/').isNotEmpty()

    /**
     * [url] moved to [host]. The port stays if the camera answered on it or the port search found
     * nothing; otherwise the first port that answered is taken. Text that is no RTSP address
     * becomes the plain address of the camera.
     */
    public fun moved(url: String, host: String, ports: List<Int>): String {
        val match = PATTERN.find(url.trim())
            ?: return "rtsp://$host:${ports.firstOrNull() ?: DEFAULT_PORT}/"
        val groups = match.groupValues
        val oldPort = groups[PORT].toIntOrNull() ?: DEFAULT_PORT
        val port = if (ports.isEmpty() || oldPort in ports) oldPort else ports.first()
        return groups[SCHEME] + groups[USER] + host + ":" + port + groups[REST].ifEmpty { "/" }
    }

    /**
     * The stream a camera names, at the place the user knows the camera at: port and path come
     * from [uri], the host is [host], and a user name in it is dropped. Null if [uri] is no RTSP
     * address the app can use.
     */
    public fun streamAt(uri: String, host: String): String? {
        val groups = PATTERN.find(uri.trim())?.groupValues ?: return null
        val port = groups[PORT].ifEmpty { DEFAULT_PORT.toString() }.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return groups[SCHEME].lowercase() + host + ":" + port + groups[REST].ifEmpty { "/" }
    }

    private val PATTERN = Regex("^(rtsps?://)([^/@]*@)?([^/:?#\\[\\]@]+)(?::(\\d{1,5}))?([/?#].*)?$", RegexOption.IGNORE_CASE)
    private const val SCHEME = 1
    private const val USER = 2
    private const val HOST = 3
    private const val PORT = 4
    private const val REST = 5
}
