package io.github.sanieldous.napreceiver.core.discovery

import java.security.MessageDigest
import java.util.Base64

/** One stream a camera offers through ONVIF (F37). */
public data class OnvifProfile(
    val token: String,
    val name: String,
    /** 0 if the camera does not tell. */
    val width: Int = 0,
    val height: Int = 0,
    /** Issue #132: the encoding of its video encoder as announced, e.g. "H264" or "JPEG"; empty if not named. */
    val videoEncoding: String = "",
    /** Issue #132: whether the profile names an audio encoder; an announcement, not a proof. */
    val announcesAudio: Boolean = false,
)

/**
 * F37: the questions that tell which streams a camera offers, and the reading of the answers.
 * The order is: [capabilities] (where is the media service), [profiles] (which streams),
 * [streamUri] for each of them.
 *
 * The password never travels as it is: the sign-in is the digest of WS-Security, made of the
 * password, a random value and the time. As with discovery, the answers are read with plain text
 * search and never handed to an XML parser.
 */
public object OnvifMedia {

    /** Longer answers are not read. */
    public const val MAX_ANSWER_CHARS: Int = 262_144

    /** A camera lists a handful of profiles; more than this is not believed. */
    public const val MAX_PROFILES: Int = 16

    public fun capabilities(): String = envelope(
        header = "",
        body = """<tds:GetCapabilities xmlns:tds="http://www.onvif.org/ver10/device/wsdl">""" +
            """<tds:Category>Media</tds:Category></tds:GetCapabilities>""",
    )

    public fun profiles(signIn: String): String = envelope(
        header = signIn,
        body = """<trt:GetProfiles xmlns:trt="http://www.onvif.org/ver10/media/wsdl"/>""",
    )

    public fun streamUri(signIn: String, profileToken: String): String = envelope(
        header = signIn,
        body = """<trt:GetStreamUri xmlns:trt="http://www.onvif.org/ver10/media/wsdl">""" +
            """<trt:StreamSetup>""" +
            """<tt:Stream xmlns:tt="http://www.onvif.org/ver10/schema">RTP-Unicast</tt:Stream>""" +
            """<tt:Transport xmlns:tt="http://www.onvif.org/ver10/schema"><tt:Protocol>RTSP</tt:Protocol></tt:Transport>""" +
            """</trt:StreamSetup>""" +
            """<trt:ProfileToken>${escaped(profileToken)}</trt:ProfileToken>""" +
            """</trt:GetStreamUri>""",
    )

    /**
     * The sign-in for one request. [nonce] are fresh random bytes, [created] is the time in UTC
     * like `2026-12-11T20:15:00Z`. Empty without a user name: some cameras answer without one.
     */
    public fun signIn(user: String, password: String, nonce: ByteArray, created: String): String {
        if (user.isEmpty()) return ""
        val digest = MessageDigest.getInstance("SHA-1").run {
            update(nonce)
            update(created.toByteArray(Charsets.UTF_8))
            update(password.toByteArray(Charsets.UTF_8))
            digest()
        }
        val encoder = Base64.getEncoder()
        return """<wsse:Security e:mustUnderstand="1" """ +
            """xmlns:wsse="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd" """ +
            """xmlns:wsu="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd">""" +
            """<wsse:UsernameToken>""" +
            """<wsse:Username>${escaped(user)}</wsse:Username>""" +
            """<wsse:Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest">""" +
            """${encoder.encodeToString(digest)}</wsse:Password>""" +
            """<wsse:Nonce EncodingType="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary">""" +
            """${encoder.encodeToString(nonce)}</wsse:Nonce>""" +
            """<wsu:Created>${escaped(created)}</wsu:Created>""" +
            """</wsse:UsernameToken></wsse:Security>"""
    }

    /** Address of the media service from the answer to [capabilities], null if it names none. */
    public fun mediaAddress(answer: String): String? {
        if (answer.length > MAX_ANSWER_CHARS) return null
        val media = MEDIA.find(answer)?.let { answer.substring(it.range.first) } ?: return null
        return XADDR.find(media)?.groupValues?.get(1)?.let(::unescaped)?.trim()
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    /** The streams from the answer to [profiles]. */
    public fun profilesOf(answer: String): List<OnvifProfile> {
        if (answer.length > MAX_ANSWER_CHARS) return emptyList()
        val starts = PROFILE.findAll(answer).map { it.range.first }.take(MAX_PROFILES).toList()
        return starts.mapIndexedNotNull { index, start ->
            val part = answer.substring(start, starts.getOrNull(index + 1) ?: answer.length)
            val tag = part.substringBefore('>')
            val token = TOKEN.find(tag)?.groupValues?.get(1)?.let(::unescaped).orEmpty()
            if (token.isEmpty()) return@mapIndexedNotNull null
            // The first resolution of a profile belongs to its video encoder.
            val resolution = RESOLUTION.find(part)
            OnvifProfile(
                token = token,
                name = NAME.find(part)?.groupValues?.get(1)?.let(::unescaped)?.let(::cleaned).orEmpty(),
                width = resolution?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                height = resolution?.groupValues?.get(2)?.toIntOrNull() ?: 0,
                videoEncoding = VIDEO_ENCODER.find(part)?.value?.let { ENCODING.find(it) }?.groupValues?.get(1)?.trim()
                    ?.takeIf { it.length <= MAX_ENCODING_CHARS && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '-' } }
                    .orEmpty(),
                announcesAudio = AUDIO_ENCODER.containsMatchIn(part),
            )
        }
    }

    /** The RTSP address from the answer to [streamUri], null if it names none. */
    public fun streamUriOf(answer: String): String? {
        if (answer.length > MAX_ANSWER_CHARS) return null
        return URI.find(answer)?.groupValues?.get(1)?.let(::unescaped)?.trim()
            ?.takeIf { it.length <= MAX_URI_CHARS && it.startsWith("rtsp://", ignoreCase = true) }
            ?.takeIf { it.none { c -> c.isWhitespace() || c < ' ' || c.category == CharCategory.FORMAT } }
    }

    /** Whether the camera refused the sign-in: by HTTP status or by the fault it names. */
    public fun isSignInRefused(httpStatus: Int, answer: String): Boolean =
        httpStatus == 401 || REFUSED.any { answer.contains(it, ignoreCase = true) }

    private fun envelope(header: String, body: String): String =
        """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope">""" +
            """<e:Header>$header</e:Header><e:Body>$body</e:Body></e:Envelope>"""

    private fun escaped(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    private fun unescaped(text: String): String =
        text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    private fun cleaned(text: String): String =
        text.filter { it >= ' ' && it.category != CharCategory.FORMAT && it.category != CharCategory.CONTROL }.trim().take(MAX_NAME_CHARS)

    private const val PREFIX = "(?:[A-Za-z0-9_.-]+:)?"
    private val MEDIA = Regex("<${PREFIX}Media[\\s>]")
    private val XADDR = Regex("<${PREFIX}XAddr(?:\\s[^>]*)?>([^<]*)</")
    private val PROFILE = Regex("<${PREFIX}Profiles\\s")
    private val TOKEN = Regex("\\stoken\\s*=\\s*\"([^\"]*)\"")
    private val NAME = Regex("<${PREFIX}Name(?:\\s[^>]*)?>([^<]*)</")
    private val RESOLUTION = Regex(
        "<${PREFIX}Resolution(?:\\s[^>]*)?>\\s*<${PREFIX}Width(?:\\s[^>]*)?>\\s*(\\d{1,5})\\s*</[^>]*>\\s*" +
            "<${PREFIX}Height(?:\\s[^>]*)?>\\s*(\\d{1,5})\\s*</",
    )
    // The video encoder of a profile, up to its end, and the encoding named in it.
    private val VIDEO_ENCODER = Regex("<${PREFIX}VideoEncoderConfiguration[\\s>][\\s\\S]*?</${PREFIX}VideoEncoderConfiguration>")
    private val ENCODING = Regex("<${PREFIX}Encoding(?:\\s[^>]*)?>([^<]*)</")
    private val AUDIO_ENCODER = Regex("<${PREFIX}AudioEncoderConfiguration[\\s>]")
    private const val MAX_ENCODING_CHARS = 16
    private val URI = Regex("<${PREFIX}Uri(?:\\s[^>]*)?>([^<]*)</")
    private val REFUSED = listOf("NotAuthorized", "FailedAuthentication", "Sender not Authorized")
    private const val MAX_NAME_CHARS = 60
    private const val MAX_URI_CHARS = 512
}
