package io.github.sanieldous.napreceiver

/**
 * Issue #179: the service logs, once per session, how long after its beginning the player began
 * to play ("renewal plays: first sound after 650 ms, plays after 1400 ms; ..."). "Connected" waits
 * for that, so a change of mode or a renewal must get there within the detection time. Before a
 * session's first play the player waits for the video's first frame (renderer ready): in runs
 * 50162939644 and 50167331851 a start began to play 0.8 to 2.9 s after its beginning, a renewal
 * after at most 2.7 s and a change of mode after at most 2.6 s.
 */
internal object SessionTimes {

    private val PLAYS = Regex("""(start|reconnect|renewal|mode change to the \w+ stream) plays: first sound after (\d+ ms|not yet), plays after (\d+) ms""")

    /** How long after its beginning each session of [kind] (a prefix, e.g. "renewal") began to play. */
    fun playsAfter(log: String, kind: String): List<Long> =
        PLAYS.findAll(log).filter { it.groupValues[1].startsWith(kind) }.map { it.groupValues[3].toLong() }.toList()

    /**
     * Above every time measured so far, and a second below the detection time of 5 s that the
     * tests of renewals and changes of mode use: a session that waits longer for its video is a
     * regression, before it becomes an outage.
     */
    const val PLAYS_WITHIN_MS = 4_000L

    /** The detection time of those tests, the default of the app. */
    const val DETECTION_S = 5
}
