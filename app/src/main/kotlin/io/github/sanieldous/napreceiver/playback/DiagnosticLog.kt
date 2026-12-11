package io.github.sanieldous.napreceiver.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import io.github.sanieldous.napreceiver.core.stream.LogRedaction
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * N4: diagnosis stays on the device. The log lives in memory only, holds the last lines of the
 * player and the RTSP exchange, and has credentials removed (F4). It leaves the phone only when
 * the user shares it from the settings.
 */
object DiagnosticLog {

    private const val MAX_LINES = 1000
    private const val TAG_RTSP = "RtspClient"
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private val lines = ArrayDeque<String>()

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

    fun add(tag: String, message: String, throwable: Throwable? = null) {
        if (!verbose && tag == TAG_RTSP) return
        val time = LocalTime.now().format(timeFormat)
        val text = buildString {
            append(message)
            var cause = throwable
            var depth = 0
            while (cause != null && depth < 8) {
                append("\n  caused by ").append(cause.javaClass.simpleName).append(": ").append(cause.message)
                cause = cause.cause
                depth++
            }
        }
        val redacted = LogRedaction.redact(text)
        synchronized(lines) {
            redacted.lineSequence().forEach { line ->
                lines.addLast("$time $tag: $line")
                if (lines.size > MAX_LINES) lines.removeFirst()
            }
            version++
        }
    }

    fun text(): String = synchronized(lines) { lines.joinToString("\n") }

    fun clear() = synchronized(lines) {
        lines.clear()
        version++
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
