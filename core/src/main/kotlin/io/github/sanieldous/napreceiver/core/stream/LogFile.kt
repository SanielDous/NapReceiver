package io.github.sanieldous.napreceiver.core.stream

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * N4, issue #142: the whole diagnostic log as a text file, for sharing it or saving it. Unlike
 * [LogExcerpt] nothing is left out: Android passes a file between apps by reference, not in one
 * piece of memory. A short head says which app and which kind of phone wrote it, and when; nothing
 * in it names the household. The lines are redacted once more with every credential known by now,
 * the same way as the shared text.
 */
public object LogFile {

    public const val FIRST_LINE: String = "NapReceiver diagnostic log"

    /** What the head of the file says. The model of the phone, not the name its owner gave it. */
    public data class Head(
        val appVersion: String,
        val flavor: String,
        val androidRelease: String,
        val apiLevel: Int,
        val phoneModel: String,
        val timeZone: String,
        val written: LocalDateTime,
    )

    private val nameTime = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")
    private val headTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** `napreceiver-log-2026-12-16-031204-1.4.2.txt`: when and with which version, nothing about the phone. */
    public fun name(written: LocalDateTime, appVersion: String): String {
        val version = appVersion.replace(Regex("[^A-Za-z0-9.-]"), "_").take(MAX_VERSION_CHARS)
        return "napreceiver-log-${written.format(nameTime)}-$version.txt"
    }

    /**
     * The file: the head, an empty line, then every line in [lines]. Each line is redacted again
     * with [secrets]; lines were cut when they were written, and cutting again could split a secret
     * known by now, so the limit here is larger. A line in front says how many places were removed.
     */
    public fun text(head: Head, lines: List<LogLine>, secrets: KnownSecrets = KnownSecrets.NONE): String {
        val redacted = lines.map { LogRedaction.redact(it.text, secrets, maxLineChars = 2 * LogRedaction.MAX_LINE_CHARS) }
        val removed = redacted.sumOf { count(it, LogRedaction.REMOVED) }
        return buildString {
            appendLine(FIRST_LINE)
            appendLine("App: ${head.appVersion} (${head.flavor})")
            appendLine("Android: ${head.androidRelease} (API ${head.apiLevel})")
            appendLine("Phone: ${head.phoneModel}")
            appendLine("Written: ${head.written.format(headTime)}, time zone ${head.timeZone}")
            appendLine("Lines: ${redacted.size}. Their times are local times, without the date.")
            if (removed > 0) appendLine(LogExcerpt.removedNote(removed))
            appendLine()
            redacted.forEach { appendLine(it) }
        }
    }

    private fun count(text: String, part: String): Int {
        var found = 0
        var at = text.indexOf(part)
        while (at >= 0) {
            found++
            at = text.indexOf(part, at + part.length)
        }
        return found
    }

    private const val MAX_VERSION_CHARS = 40
}
