package io.github.sanieldous.napreceiver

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
