package io.github.sanieldous.napreceiver.core.stream

/** F4: removes credentials from text before it is kept in a log or shown on screen. */
public object LogRedaction {

    private val userInfo = Regex("""(?i)\b(rtsps?://)[^/@\s]*@""")
    private val authorization = Regex("""(?i)\b((?:proxy-)?authorization\s*:).*""")

    public fun redact(text: String): String =
        text.lineSequence().joinToString("\n") { line ->
            authorization.replace(userInfo.replace(line, "$1"), "$1 <removed>")
        }
}
