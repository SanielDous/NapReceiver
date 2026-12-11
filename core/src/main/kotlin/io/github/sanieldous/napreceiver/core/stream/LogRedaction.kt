package io.github.sanieldous.napreceiver.core.stream

/**
 * F4: removes credentials from text before it is kept in a log or shown on screen.
 *
 * Removed are the part before the `@` of an address, the value of authorization headers, and the
 * values of user names and passwords that some cameras expect inside the path or the query of the
 * address (`user=...&password=...`). Hosts, ports and paths stay: they are what makes a log useful.
 */
public object LogRedaction {

    // Up to the last `@` of the word: a password that was typed with a `/` or an `@` in it must
    // not survive in part. A path with an `@` loses what stands before it, which is the safe side.
    private val userInfo = Regex("""(?i)\b([a-z][a-z0-9+.-]*://)\S*@""")
    private val authorization = Regex("""(?i)\b((?:proxy-)?authorization\s*:).*""")
    private val namedValue =
        Regex("""(?i)\b(user(?:name)?|usr|login|pass(?:word|wd)?|pwd|token)=(?:"[^"]*"|[^&\s;,"']*)""")

    public fun redact(text: String): String =
        text.lineSequence().joinToString("\n") { line ->
            val withoutUserInfo = userInfo.replace(line, "$1")
            namedValue.replace(authorization.replace(withoutUserInfo, "$1 <removed>"), "$1=<removed>")
        }
}
