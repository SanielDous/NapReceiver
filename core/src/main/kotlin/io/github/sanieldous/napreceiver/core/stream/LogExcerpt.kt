package io.github.sanieldous.napreceiver.core.stream

/**
 * One line of the diagnostic log. A [detail] is only kept in the detailed log (section 14.3). A
 * [start] is the line that begins a monitoring, with the settings it runs with: wherever the log is
 * cut, the newest one stays (issue #142).
 */
public data class LogLine(val text: String, val detail: Boolean = false, val start: Boolean = false)

/**
 * N4: the part of the diagnostic log that leaves the phone as text, through the share sheet.
 * Android moves shared text between apps in one piece of about a megabyte at most, so the text is
 * limited; the whole log goes as a file ([LogFile]). Older details go first, so that the events
 * reach as far back as they can; then the oldest lines. The cut is made between two lines; the
 * first line says how many lines were left out, and the newest line that began a monitoring
 * follows it, so that the settings of the run are never lost (issue #142).
 */
public object LogExcerpt {

    /** About 200 kB as Android passes it on, twice that with the copy for the clipboard. */
    public const val MAX_SHARED_CHARS: Int = 100_000

    /** In front of a single line that had to be cut within itself. */
    public const val CUT_NOTE: String = "[Older lines were left out to keep the text short enough to share.]"

    /**
     * In front of the text when whole lines were left out: by the log itself, which keeps a limited
     * number, and to keep the text short enough to share. One count for both (issue #142).
     */
    public fun cutNote(count: Long): String =
        "[$count older lines were left out; the log as a file holds every line still on the phone.]"

    /**
     * The text to share: the newest lines as in [newest], and in front a line that says how many
     * places were removed, so that a log full of `<removed>` explains itself. [lines] must already
     * be redacted. [leftOutBefore] lines were already let go by the log itself; the note counts them too.
     */
    public fun shared(lines: List<LogLine>, maxChars: Int = MAX_SHARED_CHARS, leftOutBefore: Long = 0): String {
        val excerpt = newest(lines, maxChars - removedNote(Int.MAX_VALUE).length - 1, leftOutBefore)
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

    public fun newest(lines: List<LogLine>, maxChars: Int = MAX_SHARED_CHARS, leftOutBefore: Long = 0): String {
        var length = lines.sumOf { it.text.length + 1 } - 1
        if (length <= maxChars && leftOutBefore == 0L) return lines.joinToString("\n") { it.text }
        // The note needs its room as well; its number has at most as many digits as this one.
        val room = maxChars - cutNote(leftOutBefore + lines.size).length - 1
        val start = lines.lastOrNull { it.start }
        val left = BooleanArray(lines.size)
        var leftOut = 0
        // Details first, then any line, each time the oldest. The newest start of a monitoring
        // stays; everything older goes before anything newer, so it ends up right after the note.
        for (details in listOf(true, false)) {
            for (index in lines.indices) {
                if (length <= room) break
                val line = lines[index]
                if (left[index] || (details && !line.detail) || line === start) continue
                left[index] = true
                leftOut++
                length -= line.text.length + 1
            }
        }
        val kept = lines.filterIndexed { index, _ -> !left[index] }.joinToString("\n") { it.text }
        // A single line longer than the room: its end is better than nothing.
        if (length > room) return newest(kept, maxChars, cut = true)
        return cutNote(leftOutBefore + leftOut) + "\n" + kept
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
