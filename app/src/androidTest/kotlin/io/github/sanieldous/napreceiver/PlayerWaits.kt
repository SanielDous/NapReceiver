package io.github.sanieldous.napreceiver

/**
 * How often the player went back to buffering (state 2) in the diagnostic [log]: the lines the
 * service writes when the state changes ("Monitor: playback state 2"). The line of the data rate
 * that the detailed log adds every few seconds names the state too ("Monitor: receiving 473
 * kbit/s, playback state 2"), but is no wait of its own; it does not count.
 */
internal fun playerWaits(log: String): Int = WAIT_LINE.findAll(log).count()

private val WAIT_LINE = Regex("Monitor: playback state 2$", RegexOption.MULTILINE)
