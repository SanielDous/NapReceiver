package io.github.sanieldous.napreceiver

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.core.video.VideoStallWatch
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.UUID

/**
 * How often the player went back to buffering (state 2) in the diagnostic [log]: the lines the
 * service writes when the state changes ("Monitor: playback state 2"). The line of the data rate
 * that the detailed log adds every few seconds names the state too ("Monitor: receiving 473
 * kbit/s, playback state 2"), but is no wait of its own; it does not count.
 */
internal fun playerWaits(log: String): Int = WAIT_LINE.findAll(log).count()

private val WAIT_LINE = Regex("Monitor: playback state 2$", RegexOption.MULTILINE)

/**
 * How long each wait of the player in the diagnostic [log] lasted, in the order of the waits: from
 * its "playback state 2" line to the next line of another state. A wait that has not ended in the
 * log lasts [Long.MAX_VALUE]. N8: a wait under 1 second is acceptable, so tests compare the longest.
 */
internal fun playerWaitsMs(log: String): List<Long> {
    val states = STATE_LINE.findAll(log).map { timeMs(it.groupValues[1]) to it.groupValues[2] }.toList()
    return states.mapIndexedNotNull { index, (at, state) ->
        if (state != "2") return@mapIndexedNotNull null
        val end = states.drop(index + 1).firstOrNull { it.second != "2" } ?: return@mapIndexedNotNull Long.MAX_VALUE
        (end.first - at).let { if (it < 0) it + DAY_MS else it }
    }
}

private val STATE_LINE = Regex("^(\\d\\d:\\d\\d:\\d\\d\\.\\d{3}) Monitor: playback state (\\d)$", RegexOption.MULTILINE)

private const val DAY_MS = 24 * 60 * 60 * 1000L

/**
 * For each wait of the player in the diagnostic [log], in the order of the waits: the renderers
 * that Media3 last reported as not ready before it ("Monitor: audio renderer not ready", from
 * onRendererReadyChanged), or an empty set if none was. A failure names them, so that a wait of
 * the sound's own (an audio device that stalled) is told apart from one of the video at a glance.
 */
internal fun waitRenderers(log: String): List<Set<String>> {
    val notReady = mutableSetOf<String>()
    val waits = mutableListOf<Set<String>>()
    EVENT_LINE.findAll(log).forEach { match ->
        val (renderer, readiness, state) = match.destructured
        when {
            state == "2" -> waits += notReady.toSet()
            readiness == "not ready" -> notReady += renderer
            readiness == "ready" -> notReady -= renderer
        }
    }
    return waits
}

/** The lines in [log] in which Media3 reported the video renderer as not ready. */
internal fun videoNotReadyReports(log: String): Int = VIDEO_NOT_READY_REPORT.findAll(log).count()

private val EVENT_LINE = Regex(
    "^\\d\\d:\\d\\d:\\d\\d\\.\\d{3} Monitor: (?:(audio|video) renderer (not ready|ready)|playback state (\\d))$",
    RegexOption.MULTILINE,
)

private val VIDEO_NOT_READY_REPORT = Regex("^\\d\\d:\\d\\d:\\d\\d\\.\\d{3} Monitor: video renderer not ready$", RegexOption.MULTILINE)

/**
 * Lines of the platform's audio path that can make Media3's sound output look drained for a
 * moment, and with it the audio renderer not ready: AudioTrack correcting its timestamp after a
 * stall of the audio device, and the emulator's audio HAL failing a write (runs 51206797252 and
 * 51259227184). Named in a failure, not judged.
 */
internal val AUDIO_DEVICE_STALL_LINES = listOf("device stall time corrected", "pcm_writei failed")

private fun timeMs(time: String): Long {
    val (h, m, rest) = time.split(":")
    val (s, ms) = rest.split(".")
    return ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + ms.toLong()
}

/**
 * N8: the waits of the player within a span of a test, from a marker line written at [begin] to
 * the log read at the end. A wait under 1 s ([VideoStallWatch.SHORTEST_BUFFERING]) is acceptable;
 * one of 1 s or more is not. The marker goes into the same ring of the log as the lines of the
 * player's state (the detailed one), so a log that let lines go since fails loudly instead of
 * hiding a wait; so does a wait line whose time could not be read.
 */
internal class WaitSpan private constructor(private val marker: String, private val beganAtMs: Long) {

    /** The waits after the marker, in ms; an open one lasts [Long.MAX_VALUE]. */
    fun waitsMs(log: String = DiagnosticLog.text()): List<Long> = waitsMsIn(span(log))

    /** Fails with [what], all the waits and the [log] if one lasted 1 s or more. */
    fun assertNoLongWait(what: String, log: String = DiagnosticLog.text()) {
        val span = span(log)
        val waits = waitsMsIn(span)
        val limitMs = VideoStallWatch.SHORTEST_BUFFERING.inWholeMilliseconds
        if (waits.all { it < limitMs }) return
        throw AssertionError("$what: a wait of $limitMs ms or more (N8) among $waits ms; ${diagnostics(span)}: $log")
    }

    /**
     * The video never held the sound in the span:
     * - no wait of the player of 1 s or more (as [assertNoLongWait]);
     * - Media3 never reported the video renderer as not ready;
     * - each shorter wait has a renderer named as its cause, and it is not the video. A wait with
     *   none named (a seek or a new preparation, or lines that went missing) fails as well.
     *
     * What is tolerated, then, is only a wait under 1 s whose named cause is the audio renderer.
     * Where that rests on N8 and where only on a decision is for the caller to say. A failure
     * names, for each wait, the renderers not ready before it and the stalls of the platform's
     * audio device in the span.
     */
    fun assertVideoNeverHeldTheSound(what: String, log: String = DiagnosticLog.text()) {
        assertTrue("the detailed log is still on, which holds the reports of the renderers", DiagnosticLog.verbose)
        val span = span(log)
        val waits = waitsMsIn(span)
        val limitMs = VideoStallWatch.SHORTEST_BUFFERING.inWholeMilliseconds
        val videoReports = videoNotReadyReports(span)
        val causes = renderersOf(log)
        if (waits.all { it < limitMs } && videoReports == 0 && causes.all { it.isNotEmpty() && "video" !in it }) return
        throw AssertionError(
            "$what: waits of $waits ms (each under $limitMs ms, each with the audio renderer alone named), " +
                "the video renderer reported not ready $videoReports times; ${diagnostics(span, causes)}: $log",
        )
    }

    /** For each wait in the span, the renderers reported not ready before it (see [waitRenderers]). */
    fun renderersBeforeWaits(log: String = DiagnosticLog.text()): List<Set<String>> = renderersOf(log)

    /**
     * [waitRenderers] for the waits after the marker, read from the whole [log], so that a renderer
     * reported not ready just before the marker still counts for a wait after it.
     */
    private fun renderersOf(log: String): List<Set<String>> {
        val waitsBefore = playerWaits(log.substringBefore(marker))
        return waitRenderers(log).drop(waitsBefore).also { causes ->
            assertEquals("each wait in the span was given its renderers: $log", playerWaits(span(log)), causes.size)
        }
    }

    private fun span(log: String): String {
        assertTrue("the log still holds the start of the checked span ($marker); lines were let go: $log", marker in log)
        return log.substringAfter(marker)
    }

    private fun waitsMsIn(span: String): List<Long> {
        val waits = playerWaitsMs(span)
        assertEquals("each wait of the player was read with its time: $span", playerWaits(span), waits.size)
        return waits
    }

    /** What a failure names besides the waits; never itself the cause of a failure. */
    private fun diagnostics(span: String, causes: List<Set<String>> = waitRenderers(span)): String {
        val renderers = causes.map { it.ifEmpty { setOf("none named") } }
        val platform = runCatching { audioDeviceStalls(beganAtMs) }.getOrElse { "logcat not read: $it" }
        return "renderers not ready before each wait $renderers, audio device in the span: $platform"
    }

    companion object {
        /** Starts a span; the detailed log must be on, as it holds the lines of the player's state. */
        fun begin(): WaitSpan {
            assertTrue("the detailed log is on, which holds the waits of the player", DiagnosticLog.verbose)
            val marker = "test: waits checked from here (${UUID.randomUUID()})"
            val beganAtMs = System.currentTimeMillis()
            DiagnosticLog.add("Test", marker, detail = true)
            return WaitSpan(marker, beganAtMs)
        }
    }
}

/**
 * The lines of [AUDIO_DEVICE_STALL_LINES] in the device's log since [sinceMs] (wall clock): how many
 * of each, and the first few. Read with `logcat -v epoch`, whose first field is the wall time.
 */
private fun audioDeviceStalls(sinceMs: Long): String {
    val lines = shell("logcat -d -v epoch").lineSequence()
        .filter { line -> AUDIO_DEVICE_STALL_LINES.any { it in line } }
        .filter { line -> line.trim().substringBefore(' ').toDoubleOrNull()?.let { it * 1000 >= sinceMs } == true }
        .toList()
    val counts = AUDIO_DEVICE_STALL_LINES.associateWith { what -> lines.count { what in it } }
    return "$counts${if (lines.isEmpty()) "" else ", first: ${lines.take(STALL_LINES_SHOWN)}"}"
}

private fun shell(command: String): String =
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).let { descriptor ->
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
    }

private const val STALL_LINES_SHOWN = 5
