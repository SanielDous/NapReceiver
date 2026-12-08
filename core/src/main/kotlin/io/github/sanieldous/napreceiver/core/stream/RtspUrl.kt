package io.github.sanieldous.napreceiver.core.stream

/** String handling for RTSP addresses. Deliberately free of platform URI classes. */
public object RtspUrl {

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

    /** F4: the address without credentials, safe for logs and for the screen. */
    public fun redacted(url: String): String {
        val trimmed = url.trim()
        val (start, end) = authorityRange(trimmed) ?: return trimmed
        val authority = trimmed.substring(start, end)
        if ('@' !in authority) return trimmed
        return trimmed.substring(0, start) + authority.substringAfterLast('@') + trimmed.substring(end)
    }

    public fun isRtsp(url: String): Boolean {
        val trimmed = url.trim()
        val range = authorityRange(trimmed) ?: return false
        val scheme = trimmed.substring(0, range.first - 3).lowercase()
        return (scheme == "rtsp" || scheme == "rtsps") && range.second > range.first
    }

    /** Start and end index of the part between `://` and the path. */
    private fun authorityRange(url: String): Pair<Int, Int>? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        val start = schemeEnd + 3
        val end = url.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) url.length else it }
        return start to end
    }

    private fun encode(text: String): String = buildString {
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val char = (byte.toInt() and 0xFF).toChar()
            if (char in UNRESERVED) append(char) else append('%').append("%02X".format(byte.toInt() and 0xFF))
        }
    }
}
