package io.github.sanieldous.napreceiver.playback

import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import io.github.sanieldous.napreceiver.core.stream.KnownSecrets
import io.github.sanieldous.napreceiver.core.stream.LogExcerpt
import io.github.sanieldous.napreceiver.core.stream.LogFile
import io.github.sanieldous.napreceiver.core.stream.LogLine
import io.github.sanieldous.napreceiver.core.stream.LogRedaction
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.video.OffThreadSetup
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * N4: diagnosis stays on the device. The log lives in memory only, holds the last lines of the
 * player and the RTSP exchange, and has credentials removed where they are recognised (F4). It
 * leaves the phone only when the user shares or saves it from the settings (issue #142).
 */
object DiagnosticLog {

    /**
     * Issue #142: a night of 12 hours writes about 720 summary lines in the compact log, one per
     * minute, plus its events; 3000 lines hold that with room to spare. The details of the
     * detailed log have their own 1000.
     */
    private const val MAX_EVENTS = 3000
    private const val MAX_DETAILS = 1000
    private const val TAG_RTSP = "RtspClient"
    private const val TAG_LOG = "Log"

    /** Issue #142: the first line after the user cleared the log. */
    const val CLEARED_LINE = "log cleared by the user"

    /** The number of the line about lines let go: below every line written. */
    private const val DROPPED_NUMBER = -1L
    private const val SHARED_LINE_CHARS = 2 * LogRedaction.MAX_LINE_CHARS
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    /**
     * Events and details have a ring each, so that the details of the detailed log cannot push the
     * events out, which reach back many hours. [text] merges both in the order they were written.
     */
    private val events = ArrayDeque<Entry>()
    private val details = ArrayDeque<Entry>()
    private var written = 0L

    /** Issue #142: how many lines the rings let go since the log was cleared. */
    private var dropped = 0L

    /** Issue #142: the newest line that began a monitoring; it stays when its ring lets it go. */
    private var lastStart: Entry? = null

    /** F4: never shown. Replaced as a whole under [secretsLock], read without a lock. */
    @Volatile
    private var secrets = KnownSecrets.NONE
    private val secretsLock = Any()

    private class Entry(val number: Long, val line: LogLine)

    @Volatile
    var version: Int = 0
        private set

    /**
     * Verbose keeps the whole RTSP exchange and every sample of the data rate. Compact, the
     * default, keeps events and one summary line per minute, so that hours fit into the log.
     *
     * It follows the setting "Diagnose-Log" (spec section 14.3) and nothing else: the app screen
     * sets it when the setting is read or changed, the service when monitoring starts.
     */
    @Volatile
    var verbose: Boolean = false

    /**
     * F4: [user] and [password] are removed from every line written from now on, in all the forms
     * the app puts them into an address or a request, also where no pattern would find them. They
     * stay known until the app ends. Call it before credentials are used, from any thread.
     */
    fun protect(user: String, password: String) {
        synchronized(secretsLock) { secrets = secrets.plus(user, password) }
    }

    /** F4: like [protect], for the credentials inside an address the player is given. */
    fun protectCredentialsIn(url: String) {
        RtspUrl.credentialsIn(url)?.let { (user, password) -> protect(user, password) }
    }

    /** F4: [text] without credentials, for anything that is shown or kept beside this log. */
    fun redact(text: String): String = LogRedaction.redact(text, secrets)

    /**
     * A [detail] is only kept in the detailed log. Lines of the RTSP exchange always are details.
     * A [start] begins a monitoring and names its settings: the newest one is never let go.
     */
    fun add(tag: String, message: String, throwable: Throwable? = null, detail: Boolean = false, start: Boolean = false) {
        val isDetail = detail || tag == TAG_RTSP
        if (!verbose && isDetail) return
        val time = LocalTime.now().format(timeFormat)
        val redacted = redact(LogRedaction.withCauses(message, throwable))
        synchronized(events) {
            val ring = if (isDetail) details else events
            val max = if (isDetail) MAX_DETAILS else MAX_EVENTS
            redacted.lineSequence().forEachIndexed { index, line ->
                val entry = Entry(written++, LogLine("$time $tag: $line", isDetail, start = start && index == 0))
                if (entry.line.start) lastStart = entry
                ring.addLast(entry)
                if (ring.size > max) {
                    ring.removeFirst()
                    dropped++
                }
            }
            version++
        }
    }

    fun text(): String = lines().joinToString("\n") { it.text }

    /** Tests: the lines of the compact log alone, without the details, as a release build keeps them. */
    @VisibleForTesting
    fun eventsText(): String = synchronized(events) { events.joinToString("\n") { it.line.text } }

    /**
     * A line of Media3. Issue #180: the two lines Media3 writes when a video decoder fails (with a
     * line for each cause) are details: the renderer logs the error once itself, and a decoder
     * that is tried all night must not push the lines of an outage out of the log. When the error
     * only says that a set-up goes on off the playback thread, they are no error and are dropped.
     */
    fun addMedia3(tag: String, message: String, throwable: Throwable?) {
        val decoderError = (tag == "MediaCodecRenderer" && message.startsWith("Failed to initialize decoder")) ||
            (tag == "MediaCodecVideoRenderer" && message.startsWith("Video codec error"))
        if (decoderError && throwable != null && OffThreadSetup.stillSettingUp(throwable)) return
        add(tag, message, throwable, detail = decoderError)
    }

    /**
     * N4: what leaves the phone when the user shares or copies the log: redacted once more with all
     * credentials known by now, then limited in length, and the notes in front are written last.
     */
    fun sharedText(): String {
        val (leftOut, kept) = synchronized(events) { leftOut() to entries(withNote = false) }
        return LogExcerpt.shared(
            // The lines were cut when they were written; cutting again could split a secret known by now.
            kept.map { it.line.copy(text = LogRedaction.redact(it.line.text, secrets, maxLineChars = SHARED_LINE_CHARS)) },
            // One note for the lines the log let go and those left out to share: the first count stays.
            leftOutBefore = leftOut,
        )
    }

    /** Issue #142: the whole log as a file, redacted once more like [sharedText], but without a limit. */
    fun fileText(head: LogFile.Head): String = LogFile.text(head, lines(), secrets)

    /** One line as the settings show it; [number] stays the same for the line as long as it is kept. */
    class Shown(val number: Long, val text: String)

    /** Issue #142: every line, the oldest first, for the view of the log in the settings. */
    fun shown(): List<Shown> = entries().map { Shown(it.number, it.line.text) }

    fun clear() = synchronized(events) {
        events.clear()
        details.clear()
        dropped = 0
        lastStart = null
        version++
    }

    /**
     * Issue #142: "Clear log" in the settings. A running monitoring is not touched; its next lines
     * follow the first line, which tells whoever reads the log later that older lines were removed.
     * The line that began a monitoring that still runs follows it, with the settings of that run.
     */
    fun clearByUser(monitoring: Boolean = MonitorMode.state != WatchdogState.OFF) {
        synchronized(events) {
            val start = lastStart
            clear()
            add(TAG_LOG, CLEARED_LINE)
            if (monitoring && start != null) {
                val entry = Entry(written++, start.line)
                events.addLast(entry)
                lastStart = entry
            }
        }
    }

    private fun lines(): List<LogLine> = entries().map { it.line }

    /**
     * Both rings in the order they were written. Once lines were let go, a line in front says how
     * many, and the newest start of a monitoring follows it if its ring let it go as well.
     */
    private fun entries(withNote: Boolean = true): List<Entry> = synchronized(events) {
        val kept = (events + details).sortedBy { it.number }
        val start = pinnedStart()
        val leftOut = leftOut()
        buildList {
            if (withNote && leftOut > 0) add(Entry(DROPPED_NUMBER, LogLine("[$leftOut older lines no longer fit into the log and were left out.]")))
            if (start != null) add(start)
            addAll(kept)
        }
    }

    /** The newest start of a monitoring once its ring let it go; never a line that is still in a ring. */
    private fun pinnedStart(): Entry? = lastStart?.takeIf { pinned ->
        events.none { it.number == pinned.number } && details.none { it.number == pinned.number }
    }

    /** The lines the rings let go and that are not shown again: the start that stays is not counted. */
    private fun leftOut(): Long = dropped - if (pinnedStart() != null) 1 else 0

    /** Routes everything Media3 logs into this log instead of logcat. */
    @OptIn(UnstableApi::class)
    fun captureMedia3() {
        Log.setLogger(
            object : Log.Logger {
                override fun d(tag: String, message: String, throwable: Throwable?) = forward(tag, message, throwable)
                override fun i(tag: String, message: String, throwable: Throwable?) = forward(tag, message, throwable)
                override fun w(tag: String, message: String, throwable: Throwable?) = forward(tag, message, throwable)
                override fun e(tag: String, message: String, throwable: Throwable?) = forward(tag, message, throwable)

                private fun forward(tag: String, message: String, throwable: Throwable?) {
                    addMedia3(tag, message, throwable)
                }
            },
        )
    }
}
