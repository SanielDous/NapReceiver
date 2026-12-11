package io.github.sanieldous.napreceiver.core.discovery

import java.security.MessageDigest

/** The paths one manufacturer uses for the large and the small stream of its cameras (O6). */
public data class StreamTemplate(val maker: String, val mainPath: String, val backgroundPath: String)

/** What a camera wants for a sign-in with a digest. */
public data class DigestChallenge(val realm: String, val nonce: String, val qopAuth: Boolean, val opaque: String?)

/**
 * F37: for a camera that does not answer ONVIF, the usual paths of the manufacturers are asked
 * with RTSP DESCRIBE. The password is never sent, only a digest of it; a server that wants the
 * password itself (Basic) is not answered.
 */
public object RtspProbe {

    public val TEMPLATES: List<StreamTemplate> = listOf(
        StreamTemplate("Tapo", "/stream1", "/stream2"),
        StreamTemplate("Reolink", "/h264Preview_01_main", "/h264Preview_01_sub"),
        StreamTemplate("Reolink", "/Preview_01_main", "/Preview_01_sub"),
        StreamTemplate("Hikvision", "/Streaming/Channels/101", "/Streaming/Channels/102"),
        StreamTemplate("Dahua", "/cam/realmonitor?channel=1&subtype=0", "/cam/realmonitor?channel=1&subtype=1"),
    )

    /** The address of a stream, without the port if it is the usual one. */
    public fun url(host: String, port: Int, path: String): String =
        // Nothing in a host may end the line of a request.
        if (host.any { it <= ' ' || it == '"' }) "rtsp://invalid$path" else
        "rtsp://$host" + (if (port == DEFAULT_PORT) "" else ":$port") + path

    public fun describe(url: String, cseq: Int, authorization: String? = null): String =
        "DESCRIBE $url RTSP/1.0\r\nCSeq: $cseq\r\nAccept: application/sdp\r\n" +
            (authorization?.let { "Authorization: $it\r\n" } ?: "") + "\r\n"

    /** The status of an RTSP answer, null if it is none. */
    public fun statusOf(head: String): Int? =
        STATUS.find(head)?.groupValues?.get(1)?.toIntOrNull()

    /** The digest the server asks for; null if it asks for none this code can give (MD5). */
    public fun challengeOf(head: String): DigestChallenge? {
        for (line in head.lineSequence()) {
            val value = line.substringAfter(':', "").trim()
            if (!line.startsWith("WWW-Authenticate:", ignoreCase = true) || !value.startsWith("Digest ", ignoreCase = true)) continue
            val fields = mutableMapOf<String, String>()
            // The first value of a name counts: a second challenge in the same line must not replace it.
            FIELD.findAll(value.substring(6)).forEach { fields.putIfAbsent(it.groupValues[1].lowercase(), it.groupValues[2].ifEmpty { it.groupValues[3] }) }
            val algorithm = fields["algorithm"]
            if (algorithm != null && !algorithm.equals("MD5", ignoreCase = true)) continue
            val realm = fields["realm"] ?: continue
            val nonce = fields["nonce"]?.takeIf { it.isNotEmpty() } ?: continue
            if (listOf(realm, nonce, fields["opaque"].orEmpty()).any { text -> text.any { it < ' ' || it == '"' } }) continue
            val qop = fields["qop"]
            // A server that only offers a kind of protection this code does not know is not answered.
            if (qop != null && qop.split(',').none { it.trim().equals("auth", ignoreCase = true) }) continue
            return DigestChallenge(realm, nonce, qopAuth = qop != null, opaque = fields["opaque"])
        }
        return null
    }

    /** The Authorization value for [method] on [url]. Null for a user name that cannot be written. */
    public fun authorization(
        user: String,
        password: String,
        challenge: DigestChallenge,
        method: String,
        url: String,
        cnonce: String,
    ): String? {
        if (user.any { it < ' ' || it == '"' || it == ':' }) return null
        val ha1 = md5("$user:${challenge.realm}:$password")
        val ha2 = md5("$method:$url")
        val response = if (challenge.qopAuth) {
            md5("$ha1:${challenge.nonce}:$NONCE_COUNT:$cnonce:auth:$ha2")
        } else {
            md5("$ha1:${challenge.nonce}:$ha2")
        }
        return buildString {
            append("Digest username=\"$user\", realm=\"${challenge.realm}\", nonce=\"${challenge.nonce}\", uri=\"$url\", response=\"$response\"")
            if (challenge.qopAuth) append(", qop=auth, nc=$NONCE_COUNT, cnonce=\"$cnonce\"")
            challenge.opaque?.let { append(", opaque=\"$it\"") }
        }
    }

    /** Whether a refusal only means that the nonce is too old; the password was right then. */
    public fun isStale(head: String): Boolean = STALE.containsMatchIn(head)

    /** The length of what follows the head, 0 if it names none. */
    public fun contentLengthOf(head: String): Int =
        LENGTH.find(head)?.groupValues?.get(1)?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    private fun md5(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private const val DEFAULT_PORT = 554
    private const val NONCE_COUNT = "00000001"
    private val STATUS = Regex("^RTSP/1\\.\\d (\\d{3})(?: |\r|\n|$)")
    private val FIELD = Regex("(?<=[\\s,])([A-Za-z]+)\\s*=\\s*(?:\"([^\"]*)\"|([^,\\s]+))")
    private val STALE = Regex("(?im)^WWW-Authenticate:.*[\\s,]stale\\s*=\\s*\"?true")
    private val LENGTH = Regex("(?im)^Content-Length:\\s*(\\d{1,9})\\s*$")
}
