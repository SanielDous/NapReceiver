package io.github.sanieldous.napreceiver.core.stream

import java.util.Base64

/**
 * F4: removes credentials from text before it is kept in a log or shown on screen.
 *
 * Two nets. First the user names and passwords the app knows ([KnownSecrets]) are replaced, in
 * every form the app puts them into an address or a request, wherever the camera or the player
 * repeats them. Then patterns catch what looks like a credential: the part before the `@` of an
 * address, the value of authorization headers, and values under names such as `user`, `password`
 * or `auth` in the path or the query. Hosts, ports and paths stay: they are what makes a log
 * useful. A secret the app does not know, in a form no pattern matches, stays.
 */
public object LogRedaction {

    public const val REMOVED: String = "<removed>"

    private const val MAX_CAUSES = 8

    // Up to the last `@` of the word: a password that was typed with a `/` or an `@` in it must
    // not survive in part. A path with an `@` loses what stands before it, which is the safe side.
    private val userInfo = Regex("""(?i)\b([a-z][a-z0-9+.-]*://)\S*@""")
    private val authorization = Regex("""(?i)\b((?:proxy-)?authorization\s*:).*""")

    // No word boundary, so that `_password=` and `loginName=` count too. The value runs to the
    // next `&` or space, as a password may hold `;`, `,` or quotes; a quoted value to its quote.
    private val namedValue = Regex(
        """(?i)([a-z0-9_.-]*(?:user|usr|login|pass|pwd|psw|pw|auth|token|key|secret)[a-z0-9_.-]*=)""" +
            """(?:"[^"]*"|'[^']*'|[^&\s]*)""",
    )

    public fun redact(text: String, secrets: KnownSecrets = KnownSecrets.NONE): String =
        secrets.removeFrom(text).lineSequence().joinToString("\n") { line ->
            val withoutUserInfo = userInfo.replace(line, "$1")
            val withoutHeader = authorization.replace(withoutUserInfo, "$1 $REMOVED")
            namedValue.replace(withoutHeader) { it.groupValues[1] + REMOVED }
        }

    /**
     * The text of a log entry: [message], then the class and message of each cause of [throwable].
     * Not redacted yet; error texts may quote an address or a host, so pass it to [redact].
     */
    public fun withCauses(message: String, throwable: Throwable?): String = buildString {
        append(message)
        var cause = throwable
        var depth = 0
        while (cause != null && depth < MAX_CAUSES) {
            append("\n  caused by ").append(cause.javaClass.simpleName).append(": ").append(cause.message)
            cause = cause.cause
            depth++
        }
    }
}

/**
 * F4: the user names and passwords the app has used, in every form in which they can show up in a
 * log: as typed, percent-encoded as in an address, as `user:password` and as its Base64 in a Basic
 * authorization. A new set comes from [plus]; a set never changes, so it can be shared between
 * threads. It never shows what it holds.
 *
 * Short secrets must not shred the log, so:
 * - a password of [MIN_ANYWHERE] characters or more is removed wherever it stands, a shorter one
 *   only as a whole token, that is, not glued to letters or digits. A password "1" still costs
 *   every lone "1" in the log, which is the price of not leaking it;
 * - a user name is removed only as a whole token, however long: names like `admin` or `user` are
 *   parts of words the log needs (`username=`), and a user name alone opens nothing;
 * - `user:password` and its Base64 are removed wherever they stand.
 */
public class KnownSecrets private constructor(private val forms: Map<String, Boolean>) {

    private val pattern: Regex? by lazy {
        if (forms.isEmpty()) {
            null
        } else {
            // Longest first, so that `user:password` goes as a whole before its parts are looked at.
            forms.entries.sortedByDescending { it.key.length }.joinToString("|") { (form, anywhere) ->
                if (anywhere) Regex.escape(form) else "(?<![\\p{L}\\p{N}])${Regex.escape(form)}(?![\\p{L}\\p{N}])"
            }.let(::Regex)
        }
    }

    public val isEmpty: Boolean get() = forms.isEmpty()

    /** This set and [user] and [password] in all their forms. Blank values are left out. */
    public fun plus(user: String, password: String): KnownSecrets {
        val added = mutableMapOf<String, Boolean>()
        fun add(form: String, anywhere: Boolean) {
            if (form.isNotBlank()) added[form] = anywhere || added[form] == true || forms[form] == true
        }
        val users = if (user.isBlank()) emptySet() else RtspUrl.encodings(user)
        val passwords = if (password.isBlank()) emptySet() else RtspUrl.encodings(password)
        users.forEach { add(it, anywhere = false) }
        passwords.forEach { add(it, anywhere = password.length >= MIN_ANYWHERE) }
        for (u in users) {
            for (p in passwords) {
                add("$u:$p", anywhere = true)
                val basic = Base64.getEncoder().encodeToString("$u:$p".toByteArray(Charsets.UTF_8))
                add(basic, anywhere = true)
                add(basic.trimEnd('='), anywhere = true)
            }
        }
        if (added.keys.all { it in forms && forms[it] == added[it] }) return this
        return KnownSecrets(forms + added)
    }

    internal fun removeFrom(text: String): String = pattern?.replace(text, LogRedaction.REMOVED) ?: text

    override fun toString(): String = "KnownSecrets(<removed>)"

    public companion object {
        public const val MIN_ANYWHERE: Int = 6
        public val NONE: KnownSecrets = KnownSecrets(emptyMap())
    }
}
