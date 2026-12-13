package io.github.sanieldous.napreceiver.core.stream

import java.util.Base64

/**
 * F4: removes credentials from text before it is kept in a log or shown on screen.
 *
 * Two nets, both looking at the text as it came in; what either finds is removed. Patterns catch
 * what looks like a credential: the part before the `@` of an address, the value of authorization
 * headers (with the lines of Base64 that continue them), and values under names such as `user`,
 * `password` or `auth`. The user names and passwords the app knows ([KnownSecrets]) are removed in
 * every form the app puts them into an address or a request, also where no pattern reaches. Hosts,
 * ports and paths stay: they are what makes a log useful. A secret the app does not know, in a form
 * no pattern matches, stays.
 *
 * Every pattern runs in time linear in the length of the text, and lines longer than
 * [MAX_LINE_CHARS] are cut first, so that a camera with a huge line cannot stall the player.
 */
public object LogRedaction {

    public const val REMOVED: String = "<removed>"

    /** Longer lines keep their start and say how much was left out. */
    public const val MAX_LINE_CHARS: Int = 2_000

    private const val MAX_CAUSES = 8
    private const val MAX_SCHEME = 60

    private val keywords = listOf("user", "usr", "login", "pass", "pwd", "psw", "pw", "auth", "token", "key", "secret")

    // Up to the last `@` of the word: a password that was typed with a `/` or an `@` in it must
    // not survive in part. A scheme may follow anything but a letter (`...rtsp://`, `2rtsp://`);
    // its length is bounded and the rest is possessive. The match takes the rest of the word, also
    // when it holds no `@` (the group is then empty): a later scheme in the same word could only
    // find an `@` this match already reaches, and the search goes on after the word instead of
    // reading it again from every `://` in it, which took time quadratic in the length of the word.
    private val userInfo = Regex("""(?i)(?<![a-z])[a-z][a-z0-9+.-]{0,$MAX_SCHEME}+://((?:[^\s@]*+@)*+)\S*+""")

    // The value to the end of the line, and the following lines that are pure Base64: Android
    // breaks long Base64 into lines of 76 characters.
    private val authorization =
        Regex("""(?i)(?<![a-z0-9-])(?:proxy-)?authorization[ \t]*+:([^\r\n]*+(?:\r?\n[A-Za-z0-9+/=]{4,}+(?=\r?\n|$))*+)""")

    // A name of letters, digits, `_`, `.` or `-` before a `=`, read from its first character only.
    // Whether it names a credential is decided in code, which keeps the search linear.
    private val name = Regex("""(?<![A-Za-z0-9_.-])[A-Za-z0-9_.-]++=""")

    /**
     * [text] without credentials. Lines longer than [maxLineChars] are cut first; text that was cut
     * when it was written passes a larger limit, so that it is not cut a second time.
     */
    public fun redact(text: String, secrets: KnownSecrets = KnownSecrets.NONE, maxLineChars: Int = MAX_LINE_CHARS): String {
        // Where the notes of cut lines stand, by position: the text itself may hold the same words.
        val notes = ArrayList<IntRange>()
        val capped = if (text.lineSequence().any { it.length > maxLineChars }) {
            val builder = StringBuilder(text.length)
            text.lineSequence().forEachIndexed { index, line ->
                if (index > 0) builder.append('\n')
                val keep = kept(line, secrets, maxLineChars)
                if (keep == line.length) {
                    builder.append(line)
                } else {
                    builder.append(line, 0, keep)
                    val start = builder.length
                    builder.append("[${line.length - keep} characters left out]")
                    notes += start until builder.length
                }
            }
            builder.toString()
        } else {
            text
        }
        val cuts = ArrayList<Cut>()
        userInfo.findAll(capped).forEach { match ->
            val range = match.groups[1]!!.range
            if (!range.isEmpty()) cuts += Cut(range, "")
        }
        authorization.findAll(capped).forEach { match -> cuts += Cut(match.groups[1]!!.range, " $REMOVED") }
        namedValues(capped, cuts)
        secrets.ranges(capped).forEach { cuts += Cut(it, REMOVED) }
        return applied(capped, outsideNotes(capped, cuts, notes), notes)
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

    /**
     * How much of [line] is kept: all of it up to [maxLineChars], else its start. A word cut in two
     * is dropped whole, and so is a known secret the cut would fall into, found on the whole line:
     * a secret may hold spaces. No part of an address or a known secret is left at the cut.
     */
    private fun kept(line: String, secrets: KnownSecrets, maxLineChars: Int): Int {
        if (line.length <= maxLineChars) return line.length
        val known = secrets.ranges(line).toList()
        var keep = maxLineChars
        while (true) {
            if (keep > 0 && !line[keep].isWhitespace()) {
                keep = line.lastIndexOfAny(charArrayOf(' ', '\t'), keep - 1) + 1
            }
            val split = known.filter { it.first < keep && it.last >= keep }.minOfOrNull { it.first } ?: break
            keep = split
        }
        return keep
    }

    /**
     * The cuts without the notes of cut lines. A value that is removed to the end of its line (an
     * unquoted or unclosed quoted value, an authorization) would take the note along. Nothing of
     * the line itself stands in a note: the app wrote it behind what it kept. So a cut that reaches
     * into a note ends before it, and what it covers behind the note and its line break (an
     * authorization goes on over lines of Base64) stays removed. A cut that begins at a note keeps
     * nothing before it, and one that begins inside a note is left as it is.
     */
    private fun outsideNotes(text: String, cuts: List<Cut>, notes: List<IntRange>): List<Cut> {
        if (notes.isEmpty()) return cuts
        val result = ArrayList<Cut>(cuts.size)
        for (cut in cuts) {
            var first = cut.range.first
            var replacement = cut.replacement
            var index = firstNoteFrom(notes, first)
            while (index < notes.size && notes[index].first <= cut.range.last) {
                val note = notes[index]
                result += Cut(first until note.first, replacement)
                // The line break behind a note is the one the lines were joined with.
                first = note.last + 1
                if (first < text.length && text[first] == '\n') first++
                replacement = REMOVED
                index++
            }
            if (first <= cut.range.last) result += Cut(first..cut.range.last, replacement)
        }
        return result
    }

    /** The index of the first note that begins at [position] or after it, or the number of notes. */
    private fun firstNoteFrom(notes: List<IntRange>, position: Int): Int {
        var low = 0
        var high = notes.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (notes[middle].first >= position) high = middle else low = middle + 1
        }
        return low
    }

    private fun namedValues(text: String, cuts: MutableList<Cut>) {
        var from = 0
        while (true) {
            val match = name.find(text, from) ?: return
            val valueStart = match.range.last + 1
            val key = match.value.lowercase()
            if (keywords.none { it in key }) {
                from = valueStart
                continue
            }
            val valueEnd = valueEnd(text, valueStart)
            cuts += Cut(valueStart until valueEnd, REMOVED)
            from = valueEnd.coerceAtLeast(valueStart)
            if (from >= text.length) return
        }
    }

    /**
     * A quoted value to its quote, or to the end of the line if the quote is not closed (it may
     * have been cut); any other value to the next `&` or space. Read only as far as the value goes,
     * so that many values on one long line do not each read the line to its end.
     */
    private fun valueEnd(text: String, start: Int): Int {
        val quote = text.getOrNull(start)
        if (quote == '"' || quote == '\'') {
            var end = start + 1
            while (end < text.length && text[end] != quote && text[end] != '\n') end++
            return if (end < text.length && text[end] == quote) end + 1 else end
        }
        var end = start
        while (end < text.length && text[end] != '&' && !text[end].isWhitespace()) end++
        return end
    }

    private class Cut(val range: IntRange, val replacement: String)

    /**
     * Overlapping cuts become one; it keeps the replacement of a cut that covers it all. One that
     * ends right at the note of a cut line is set apart from it by a space: glued to it, the note
     * would read as the rest of an unquoted value when the line is redacted again for sharing.
     */
    private fun applied(text: String, cuts: List<Cut>, notes: List<IntRange>): String {
        if (cuts.isEmpty()) return text
        var nextNote = 0
        val sorted = cuts.filter { !it.range.isEmpty() }.sortedWith(compareBy({ it.range.first }, { -it.range.last }))
        val result = StringBuilder(text.length)
        var position = 0
        var index = 0
        while (index < sorted.size) {
            val first = sorted[index]
            var end = first.range.last
            var widest = first
            index++
            while (index < sorted.size && sorted[index].range.first <= end) {
                val next = sorted[index]
                if (next.range.last > end) {
                    end = next.range.last
                    widest = next
                }
                index++
            }
            result.append(text, position, first.range.first)
            val coversAll = widest.range.first == first.range.first && widest.range.last == end
            result.append(if (coversAll) widest.replacement else REMOVED)
            position = end + 1
            while (nextNote < notes.size && notes[nextNote].first < position) nextNote++
            if (nextNote < notes.size && notes[nextNote].first == position) result.append(' ')
        }
        return result.append(text, position, text.length).toString()
    }
}

/**
 * F4: the user names and passwords the app has used, in every form in which they can show up in a
 * log: as typed, percent-encoded as in an address, as `user:password` and as its Base64 in a Basic
 * authorization, whole and broken into lines of 76 as Android does. A new set comes from [plus]; a
 * set never changes, so it can be shared between threads. It never shows what it holds.
 *
 * Short secrets must not shred the log, so:
 * - a password of [MIN_ANYWHERE] characters or more is removed wherever it stands, a shorter one
 *   only as a whole token, that is, not glued to letters or digits. A password "1" still costs
 *   every lone "1" in the log, which is the price of not leaking it;
 * - a user name is removed only as a whole token, however long: names like `admin` or `user` are
 *   parts of words the log needs (`username=`), and a user name alone opens nothing;
 * - `user:password` and its Base64 are removed wherever they stand;
 * - a user name or short password directly before `://` is not removed: that is a scheme such as
 *   `rtsp`, and the patterns, which look at the same original text, still clean the address. A
 *   long password or `user:password` goes wherever it stands.
 */
public class KnownSecrets private constructor(private val forms: Map<String, Boolean>) {

    private val pattern: Regex? by lazy {
        if (forms.isEmpty()) {
            null
        } else {
            // Longest first, so that `user:password` goes as a whole before its parts are looked at.
            forms.entries.sortedByDescending { it.key.length }.joinToString("|") { (form, anywhere) ->
                val quoted = Regex.escape(form)
                if (anywhere) quoted else "(?<![\\p{L}\\p{N}])$quoted(?![\\p{L}\\p{N}]|://)"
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
                // Media3 asks Android for Base64 with a line break after every 76 characters.
                val chunks = basic.chunked(BASE64_LINE)
                if (chunks.size > 1) {
                    add(chunks.joinToString("\n"), anywhere = true)
                    chunks.forEach { add(it, anywhere = it.length >= MIN_ANYWHERE) }
                }
            }
        }
        if (added.keys.all { it in forms && forms[it] == added[it] }) return this
        return KnownSecrets(forms + added)
    }

    internal fun ranges(text: String): Sequence<IntRange> = pattern?.findAll(text)?.map { it.range } ?: emptySequence()

    override fun toString(): String = "KnownSecrets(<removed>)"

    public companion object {
        public const val MIN_ANYWHERE: Int = 6
        private const val BASE64_LINE = 76
        public val NONE: KnownSecrets = KnownSecrets(emptyMap())
    }
}
