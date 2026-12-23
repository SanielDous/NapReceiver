package io.github.sanieldous.napreceiver.core.settings

import io.github.sanieldous.napreceiver.core.stream.RtspUrl

/**
 * S7, F4: whether the password stored on this phone may stay with a camera that a settings file
 * replaces. The file holds no password; the stored one is sent to every address the camera then
 * plays, the background stream included. So it stays only if every address of the file is at the
 * device it was entered for: the host of the stored main address. F4b: and a file never takes the
 * encryption away from it: if the camera was addressed with `rtsps://`, every address of the file
 * must be `rtsps://` as well, compared per role (review of PR #276, S3 and R1); `rtsp://` to
 * `rtsps://` is fine. Otherwise
 * the user enters it again, and the app says so.
 */
public object ImportedPassword {

    /**
     * True only if the main address of the file and the stored one name the same host, and the
     * background address of the file is empty or at that host too. Case and port do not count; an
     * address whose host cannot be told (no RTSP address, an `@` behind the host, a broken IPv6
     * literal) never keeps the password.
     */
    public fun mayStay(
        storedMainUrl: String,
        fileMainUrl: String,
        fileBackgroundUrl: String,
        storedBackgroundUrl: String = "",
    ): Boolean {
        val host = hostOf(storedMainUrl) ?: return false
        if (hostOf(fileMainUrl) != host) return false
        if (fileBackgroundUrl.isNotBlank() && hostOf(fileBackgroundUrl) != host) return false
        // Review of PR #276, round 2, R1: per role. A background stream the camera did not have
        // yet counts as encrypted if the main stream was.
        val backgroundWasEncrypted = RtspUrl.isSecure(storedBackgroundUrl.ifBlank { storedMainUrl })
        return keepsEncryption(RtspUrl.isSecure(storedMainUrl), fileMainUrl) &&
            keepsEncryption(backgroundWasEncrypted, fileBackgroundUrl)
    }

    /** An address that was `rtsps://` must not come back as `rtsp://`; an empty one sends nothing. */
    private fun keepsEncryption(wasEncrypted: Boolean, fileUrl: String): Boolean =
        !wasEncrypted || fileUrl.isBlank() || RtspUrl.isSecure(fileUrl)

    /**
     * The host of an RTSP address in a form to compare: lower case, an IPv6 literal with its
     * brackets. Null if the text names no host the app can tell. Two writings of the same IPv6
     * address count as two hosts; that only costs the password, never sends it elsewhere.
     */
    internal fun hostOf(url: String): String? {
        val trimmed = url.trim()
        if (!RtspUrl.isRtsp(trimmed)) return null
        val start = trimmed.indexOf("://") + 3
        val end = trimmed.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) trimmed.length else it }
        val hostAndPort = trimmed.substring(start, end).substringAfterLast('@')
        val (host, port) = if (hostAndPort.startsWith('[')) {
            val close = hostAndPort.indexOf(']')
            if (close < 0) return null
            hostAndPort.substring(0, close + 1) to hostAndPort.substring(close + 1)
        } else {
            hostAndPort.substringBefore(':') to hostAndPort.substring(hostAndPort.substringBefore(':').length)
        }
        if (port.isNotEmpty() && !(port.length > 1 && port[0] == ':' && port.drop(1).all { it in '0'..'9' })) return null
        val bare = host.removePrefix("[").removeSuffix("]")
        // Printable ASCII only, folded by hand: Unicode case folding and digits would let two
        // hosts that other parsers tell apart count as one (the Kelvin sign lowercases to "k").
        if (bare.isEmpty() || bare.any { it !in '!'..'~' || it in "[]@\\" }) return null
        return host.map { if (it in 'A'..'Z') it + ('a' - 'A') else it }.joinToString("")
    }
}
