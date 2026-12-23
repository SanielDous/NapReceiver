package io.github.sanieldous.napreceiver.core.stream

/** String handling for RTSP addresses. Deliberately free of platform URI classes. */
public object RtspUrl {

    private const val HEX_DIGITS = "0123456789abcdefABCDEF"
    private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

    /**
     * Puts user name and password into the address, replacing credentials that are already there.
     * Special characters are percent-encoded. Without a user name the address is returned as is.
     */
    public fun withCredentials(url: String, user: String, password: String): String {
        val trimmed = url.trim()
        val (start, end) = authorityRange(trimmed) ?: return trimmed
        if (user.isEmpty()) return trimmed
        val hostAndPort = trimmed.substring(start, end).substringAfterLast('@')
        return trimmed.substring(0, start) + encode(user) + ":" + encode(password) + "@" + hostAndPort +
            trimmed.substring(end)
    }

    /**
     * F4: the address without credentials, safe for logs and for the screen, but not to be used:
     * an address with an `@` behind the host is cut up to its last `@`, as it may hold a password
     * with a `/`, `?` or `#`. What is stored or played comes from [withoutCredentials].
     */
    public fun redacted(url: String): String {
        val trimmed = url.trim()
        val (start, end) = authorityRange(trimmed) ?: return trimmed
        if (atBehindHost(trimmed, end)) return trimmed.substring(0, start) + trimmed.substringAfterLast('@')
        return withoutCredentials(trimmed)
    }

    /**
     * F4: the address with the credentials before its host taken out, the form in which it is
     * stored. An address with an `@` behind the host stays as it is, so that [isRtsp] still refuses
     * it: cutting it would turn it into a different address that looks valid.
     */
    public fun withoutCredentials(url: String): String {
        val trimmed = url.trim()
        val (start, end) = authorityRange(trimmed) ?: return trimmed
        if (atBehindHost(trimmed, end)) return trimmed
        val authority = trimmed.substring(start, end)
        if ('@' !in authority) return trimmed
        return trimmed.substring(0, start) + authority.substringAfterLast('@') + trimmed.substring(end)
    }

    /**
     * User name and password that were typed into the address itself, decoded, or `null` if the
     * address carries none.
     */
    public fun credentialsIn(url: String): Pair<String, String>? {
        val trimmed = url.trim()
        val (start, end) = authorityRange(trimmed) ?: return null
        if (atBehindHost(trimmed, end)) return null
        val authority = trimmed.substring(start, end)
        if ('@' !in authority) return null
        val userInfo = authority.substringBeforeLast('@')
        return decode(userInfo.substringBefore(':')) to decode(userInfo.substringAfter(':', ""))
    }

    /**
     * A usable address: `rtsp://` or `rtsps://` with a host. F4: an `@` behind the host makes it
     * unusable. It nearly always means a password with a `/`, `?` or `#` typed into the address,
     * which would otherwise be taken for the host name and end up in error texts. Such a password
     * belongs in the password field, where it is encoded.
     */
    public fun isRtsp(url: String): Boolean {
        val trimmed = url.trim()
        val range = authorityRange(trimmed) ?: return false
        val scheme = trimmed.substring(0, range.first - 3).lowercase()
        return (scheme == "rtsp" || scheme == "rtsps") && range.second > range.first &&
            !atBehindHost(trimmed, range.second) && portFits(trimmed.substring(range.first, range.second))
    }

    /**
     * Review of PR #276, round 2, n3: a port written as digits must be one a socket can use
     * (1 to 65535). Otherwise the player would get it as typed (Media3 takes 554 for 0) while the
     * app's own checks took another port.
     */
    private fun portFits(authority: String): Boolean {
        val hostAndPort = authority.substringAfterLast('@')
        val port = when {
            hostAndPort.startsWith('[') -> hostAndPort.substringAfter(']', "").removePrefix(":")
            hostAndPort.count { it == ':' } == 1 -> hostAndPort.substringAfter(':')
            else -> return true
        }
        if (port.isEmpty() || port.any { it !in '0'..'9' }) return true
        return port.toIntOrNull()?.let { it in 1..65535 } == true
    }

    /**
     * F4b: whether a hand edit takes the encryption away from an address: the stored one was
     * `rtsps://` and the typed one is a usable `rtsp://` address. The password stays (the user's
     * own visible edit), and the camera page says that it now goes unencrypted.
     */
    public fun losesEncryption(storedUrl: String, typedUrl: String): Boolean =
        isSecure(storedUrl) && isRtsp(typedUrl) && !isSecure(typedUrl)

    /** F4b: whether [url] asks for RTSP over TLS (`rtsps://`). */
    public fun isSecure(url: String): Boolean = url.trim().startsWith("rtsps://", ignoreCase = true)

    /**
     * F4b: the address the player is given. Media3 1.11.1 knows no `rtsps`: it would connect to
     * port 554 and, with that scheme in the session address, drop the `RTP-Info` of every answer.
     * So an `rtsps://` address goes to it as `rtsp://` with the port of RTSPS written out (322
     * unless it names one), and the socket factory adds the TLS ([CameraTls]). The camera then
     * sees `rtsp://` in the requests that arrive encrypted. Any other address stays as it is.
     */
    public fun forPlayer(url: String): String {
        val trimmed = url.trim()
        if (!isSecure(trimmed) || !isRtsp(trimmed)) return trimmed
        val (start, end) = authorityRange(trimmed) ?: return trimmed
        val authority = trimmed.substring(start, end)
        val hostAndPort = authority.substringAfterLast('@')
        val userInfo = authority.substring(0, authority.length - hostAndPort.length)
        val bracket = if (hostAndPort.startsWith('[')) hostAndPort.indexOf(']') else -1
        val host = if (bracket >= 0) hostAndPort.substring(0, bracket + 1) else hostAndPort.substringBefore(':')
        val port = hostAndPort.substring(host.length).removePrefix(":").ifEmpty { CameraTls.DEFAULT_PORT.toString() }
        return "rtsp://$userInfo$host:$port" + trimmed.substring(end)
    }

    /**
     * F4: the forms in which [text] can show up once the app has put it into an address: as typed,
     * and percent-encoded as [withCredentials] does it, with either case of hex digits.
     */
    internal fun encodings(text: String): Set<String> {
        val encoded = encode(text)
        return setOf(text, encoded, encoded.replace(Regex("%[0-9A-F]{2}")) { it.value.lowercase() })
    }

    /**
     * F4: whether an `@` stands behind the host. Such an address may hide a password that was typed
     * with a `/`, `?` or `#` in it; it is refused and never stored.
     */
    public fun hasAtBehindHost(url: String): Boolean {
        val trimmed = url.trim()
        val (_, end) = authorityRange(trimmed) ?: return false
        return atBehindHost(trimmed, end)
    }

    private fun atBehindHost(url: String, authorityEnd: Int): Boolean = url.indexOf('@', authorityEnd) >= 0

    /** Start and end index of the part between `://` and the path. */
    private fun authorityRange(url: String): Pair<Int, Int>? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        val start = schemeEnd + 3
        val end = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
        return start to end
    }

    /** Percent-decoding that leaves anything malformed as it is. */
    private fun decode(text: String): String {
        val bytes = java.io.ByteArrayOutputStream()
        var index = 0
        while (index < text.length) {
            val hex = if (text[index] == '%' && index + 2 < text.length) text.substring(index + 1, index + 3) else ""
            if (hex.length == 2 && hex.all { it in HEX_DIGITS }) {
                bytes.write(hex.toInt(16))
                index += 3
            } else {
                val end = text.indexOf('%', index + 1).let { if (it < 0) text.length else it }
                bytes.write(text.substring(index, end).toByteArray(Charsets.UTF_8))
                index = end
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    private fun encode(text: String): String = buildString {
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val char = (byte.toInt() and 0xFF).toChar()
            if (char in UNRESERVED) append(char) else append('%').append("%02X".format(byte.toInt() and 0xFF))
        }
    }
}
