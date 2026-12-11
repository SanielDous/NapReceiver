package io.github.sanieldous.napreceiver.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import io.github.sanieldous.napreceiver.core.stream.KnownSecrets
import io.github.sanieldous.napreceiver.core.stream.LogExcerpt
import io.github.sanieldous.napreceiver.core.stream.LogLine
import io.github.sanieldous.napreceiver.core.stream.LogRedaction
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * N4: diagnosis stays on the device. The log lives in memory only, holds the last lines of the
 * player and the RTSP exchange, and has credentials removed where they are recognised (F4). It
 * leaves the phone only when the user shares it from the settings or copies it on the debug screen.
 */
object DiagnosticLog {

    private const val MAX_LINES = 1000
    private const val TAG_RTSP = "RtspClient"
    private const val SHARED_LINE_CHARS = 2 * LogRedaction.MAX_LINE_CHARS
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    /**
     * Events and details have a ring each, so that the details of the detailed log cannot push the
     * events out, which reach back many hours. [text] merges both in the order they were written.
     */
    private val events = ArrayDeque<Entry>()
    private val details = ArrayDeque<Entry>()
    private var written = 0L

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
     */
    fun add(tag: String, message: String, throwable: Throwable? = null, detail: Boolean = false) {
        val isDetail = detail || tag == TAG_RTSP
        if (!verbose && isDetail) return
        val time = LocalTime.now().format(timeFormat)
        val redacted = redact(LogRedaction.withCauses(message, throwable))
        synchronized(events) {
            val ring = if (isDetail) details else events
            redacted.lineSequence().forEach { line ->
                ring.addLast(Entry(written++, LogLine("$time $tag: $line", isDetail)))
                if (ring.size > MAX_LINES) ring.removeFirst()
            }
            version++
        }
    }

    fun text(): String = lines().joinToString("\n") { it.text }

    /**
     * N4: what leaves the phone when the user shares or copies the log: redacted once more with all
     * credentials known by now, then limited in length, and the notes in front are written last.
     */
    fun sharedText(): String = LogExcerpt.shared(
        // The lines were cut when they were written; cutting again could split a secret known by now.
        lines().map { it.copy(text = LogRedaction.redact(it.text, secrets, maxLineChars = SHARED_LINE_CHARS)) },
    )

    fun clear() = synchronized(events) {
        events.clear()
        details.clear()
        version++
    }

    private fun lines(): List<LogLine> = synchronized(events) {
        (events + details).sortedBy { it.number }.map { it.line }
    }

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
                    add(tag, message, throwable)
                }
            },
        )
    }
}
