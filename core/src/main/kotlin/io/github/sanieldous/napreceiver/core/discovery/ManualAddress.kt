package io.github.sanieldous.napreceiver.core.discovery

import io.github.sanieldous.napreceiver.core.stream.CameraTls
import io.github.sanieldous.napreceiver.core.stream.RtspUrl

/**
 * Issue #114, camera variant A, "by hand": the stream address typed as address, port and path in
 * fields of their own, with a path suggested for the manufacturers the app knows (O6, the same
 * paths the question for streams tries, [RtspProbe.TEMPLATES]). The app puts the parts together.
 */
public object ManualAddress {

    /**
     * The parts of an address as the fields show them. The port is text, as typed. [secure]: the
     * address began with `rtsps://` (F4b); the fields keep it, so that splitting an address never
     * turns an encrypted one into a plain one.
     */
    public data class Parts(val host: String, val port: String, val path: String, val secure: Boolean = false)

    /** The manufacturers with a known path, in the order of [RtspProbe.TEMPLATES]. */
    public val makers: List<String> = RtspProbe.TEMPLATES.map { it.maker }.distinct()

    /** The path of the large stream of [maker], the first one known for it; null for any other. */
    public fun suggestedPath(maker: String): String? = RtspProbe.TEMPLATES.firstOrNull { it.maker == maker }?.mainPath

    /**
     * The address made of the parts, or an empty text if there is no usable address in them: no
     * host, a host with characters no address has, or a port outside 1 to 65535. An empty port is
     * the usual one (554, or 322 with [secure], F4b). The path gets its leading slash if it has none.
     */
    public fun compose(host: String, port: String, path: String, secure: Boolean = false): String {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || cleanHost.any { it.isWhitespace() || it in FORBIDDEN_IN_HOST }) return ""
        val usual = if (secure) CameraTls.DEFAULT_PORT else PickedAddress.DEFAULT_PORT
        val number = port.trim().ifEmpty { usual.toString() }.toIntOrNull()
        if (number == null || number !in 1..MAX_PORT) return ""
        val cleanPath = path.trim()
        val rest = when {
            cleanPath.isEmpty() -> "/"
            cleanPath.first() in "/?" -> cleanPath
            else -> "/$cleanPath"
        }
        return (if (secure) "rtsps://" else "rtsp://") + "$cleanHost:$number$rest"
    }

    /**
     * The parts of an RTSP address, for the fields; null if the text is none. Credentials in the
     * address are not part of them: they belong in their own fields (F4).
     */
    public fun split(url: String): Parts? {
        val host = PickedAddress.hostOf(url) ?: return null
        val rest = PATTERN.find(url.trim())?.groupValues?.get(REST).orEmpty()
        return Parts(host, PickedAddress.portOf(url).toString(), rest, RtspUrl.isSecure(url))
    }

    /** User name, password and address after [takeCredentials]; [moved]: credentials were taken out. */
    public data class Taken(val url: String, val user: String, val password: String, val moved: Boolean)

    /**
     * F4: the user name and password in a pasted address go to their own fields, and the address
     * keeps only the rest. The sign-in is what stands before the last `@` before the host, so that
     * a password with an `@` stays whole. A part that is empty in the address never empties a field
     * that is already filled: `rtsp://tester@192.0.2.10` keeps the password typed before.
     */
    public fun takeCredentials(typed: String, user: String, password: String): Taken {
        val credentials = RtspUrl.credentialsIn(typed.trim()) ?: return Taken(typed, user, password, moved = false)
        return Taken(
            url = RtspUrl.withoutCredentials(typed.trim()),
            user = credentials.first.ifEmpty { user },
            password = credentials.second.ifEmpty { password },
            moved = true,
        )
    }

    private const val MAX_PORT = 65_535
    private const val FORBIDDEN_IN_HOST = "/?#@:[]"
    private val PATTERN = Regex("^rtsps?://(?:[^/@]*@)?[^/:?#\\[\\]@]+(?::\\d{1,5})?([/?#].*)?$", RegexOption.IGNORE_CASE)
    private const val REST = 1
}
