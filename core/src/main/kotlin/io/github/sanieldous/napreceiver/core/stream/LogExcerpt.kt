package io.github.sanieldous.napreceiver.core.stream

/**
 * N4: the part of the diagnostic log that is handed to the share sheet of the phone. Android moves
 * shared text between apps in one piece of about a megabyte at most, so the text is limited: the
 * newest lines are kept, and the cut is made between two lines.
 */
public object LogExcerpt {

    /**
     * About 300 kB as Android passes it on. The log holds 1000 lines, which stay far below this
     * unless single lines are unusually long.
     */
    public const val MAX_SHARED_CHARS: Int = 150_000

    public fun newest(text: String, maxChars: Int = MAX_SHARED_CHARS): String {
        if (text.length <= maxChars) return text
        if (maxChars <= 0) return ""
        val cut = text.length - maxChars
        if (text[cut - 1] == '\n') return text.substring(cut)
        val nextLine = text.indexOf('\n', cut)
        // One single line that is longer than the limit: its end is better than nothing.
        return if (nextLine < 0) text.substring(cut) else text.substring(nextLine + 1)
    }
}
