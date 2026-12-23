package io.github.sanieldous.napreceiver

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
internal class WaitSpan private constructor(private val marker: String) {

    /** The waits after the marker, in ms; an open one lasts [Long.MAX_VALUE]. */
    fun waitsMs(log: String = DiagnosticLog.text()): List<Long> {
        assertTrue("the log still holds the start of the checked span ($marker); lines were let go: $log", marker in log)
        val span = log.substringAfter(marker)
        val waits = playerWaitsMs(span)
        assertEquals("each wait of the player was read with its time: $span", playerWaits(span), waits.size)
        return waits
    }

    /** Fails with [what], all the waits and the [log] if one lasted 1 s or more. */
    fun assertNoLongWait(what: String, log: String = DiagnosticLog.text()) {
        val waits = waitsMs(log)
        val limitMs = VideoStallWatch.SHORTEST_BUFFERING.inWholeMilliseconds
        assertTrue("$what: a wait of $limitMs ms or more (N8) among $waits ms: $log", waits.all { it < limitMs })
    }

    companion object {
        /** Starts a span; the detailed log must be on, as it holds the lines of the player's state. */
        fun begin(): WaitSpan {
            assertTrue("the detailed log is on, which holds the waits of the player", DiagnosticLog.verbose)
            val marker = "test: waits checked from here (${UUID.randomUUID()})"
            DiagnosticLog.add("Test", marker, detail = true)
            return WaitSpan(marker)
        }
    }
}
