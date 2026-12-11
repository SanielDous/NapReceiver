package io.github.sanieldous.napreceiver.core.stream

/** One line of the diagnostic log. A [detail] is only kept in the detailed log (section 14.3). */
public data class LogLine(val text: String, val detail: Boolean = false)

/**
 * N4: the part of the diagnostic log that leaves the phone, through the share sheet or the
 * clipboard. Android moves shared text between apps in one piece of about a megabyte at most and
 * copies it once more for the clipboard, so the text is limited. Older details go first, so that
 * the events reach as far back as they can; then the oldest lines. The cut is made between two
 * lines, and the first line says that something was left out.
 */
public object LogExcerpt {

    /** About 200 kB as Android passes it on, twice that with the copy for the clipboard. */
    public const val MAX_SHARED_CHARS: Int = 100_000

    public const val CUT_NOTE: String = "[Older lines were left out to keep the text short enough to share.]"

    /**
     * The text to share: the newest lines as in [newest], and in front a line that says how many
     * places were removed, so that a log full of `<removed>` explains itself. [lines] must already
     * be redacted.
     */
    public fun shared(lines: List<LogLine>, maxChars: Int = MAX_SHARED_CHARS): String {
        val excerpt = newest(lines, maxChars - removedNote(Int.MAX_VALUE).length - 1)
        var removed = 0
        var at = excerpt.indexOf(LogRedaction.REMOVED)
        while (at >= 0) {
            removed++
            at = excerpt.indexOf(LogRedaction.REMOVED, at + LogRedaction.REMOVED.length)
        }
        return if (removed == 0) excerpt else removedNote(removed) + "\n" + excerpt
    }

    public fun removedNote(count: Int): String =
        "[The app removed $count places that looked like credentials; each shows as ${LogRedaction.REMOVED}.]"

    public fun newest(lines: List<LogLine>, maxChars: Int = MAX_SHARED_CHARS): String {
        var length = lines.sumOf { it.text.length + 1 } - 1
        // Once something must go, the note needs its room as well.
        val room = if (length > maxChars) maxChars - CUT_NOTE.length - 1 else maxChars
        val kept = lines.toMutableList()
        val iterator = kept.iterator()
        while (length > room && iterator.hasNext()) {
            val line = iterator.next()
            if (line.detail) {
                iterator.remove()
                length -= line.text.length + 1
            }
        }
        return newest(kept.joinToString("\n") { it.text }, maxChars, cut = kept.size < lines.size)
    }

    public fun newest(text: String, maxChars: Int = MAX_SHARED_CHARS): String = newest(text, maxChars, cut = false)

    private fun newest(text: String, maxChars: Int, cut: Boolean): String {
        if (!cut && text.length <= maxChars) return text
        val room = maxChars - CUT_NOTE.length - 1
        if (room <= 0) return CUT_NOTE.take(maxChars.coerceAtLeast(0))
        if (text.length <= room) return CUT_NOTE + "\n" + text
        val start = text.length - room
        val nextLine = text.indexOf('\n', start - 1)
        // One single line that is longer than the room: its end is better than nothing.
        val kept = if (nextLine < 0) text.substring(start) else text.substring(nextLine + 1)
        return CUT_NOTE + "\n" + kept
    }
}
