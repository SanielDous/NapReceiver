package io.github.sanieldous.napreceiver

import org.junit.Assert.assertTrue

/**
 * Issue #179: the service logs, once per session, how long after its beginning the player began
 * to play and when its renderers were first ready ("renewal plays: first sound after 650 ms, plays
 * after 900 ms; ready: audio after 651 ms, video after 560 ms; ..."). "Connected" waits for that,
 * so a change of mode or a renewal must get there within the detection time.
 *
 * Issue #280 (F5, "Der Ton wartet nie auf das Bild"): no session waits for its picture; it plays
 * at the latest 250 ms after its sound is ready (measured 255 to 265 ms). Until then a session
 * waited for its first key frame: in runs 50162939644 and 50167331851 a start began to play 0.8 to
 * 2.9 s after its beginning, a renewal after at most 2.7 s and a change of mode after at most 2.6 s.
 */
internal object SessionTimes {

    private val PLAYS = Regex("""(start|reconnect|renewal|mode change to the \w+ stream) plays: first sound after (\d+ ms|not yet), plays after (\d+) ms""")

    private val READY = Regex(
        """(start|reconnect|renewal|mode change to the \w+ stream) plays: first sound after (?:\d+ ms|not yet), plays after (\d+) ms; ready: audio after (\d+) ms""",
    )

    /** How long after its beginning each session of [kind] (a prefix, e.g. "renewal") began to play. */
    fun playsAfter(log: String, kind: String): List<Long> =
        PLAYS.findAll(log).filter { it.groupValues[1].startsWith(kind) }.map { it.groupValues[3].toLong() }.toList()

    /**
     * Issue #280: for each session of [kind], how long after its audio renderer was first ready it
     * began to play. What the app decides, unlike [playsAfter], which counts the runner's connection
     * and the camera's first sound as well.
     */
    fun playsAfterSoundReady(log: String, kind: String): List<Long> =
        READY.findAll(log).filter { it.groupValues[1].startsWith(kind) }
            .map { it.groupValues[2].toLong() - it.groupValues[3].toLong() }.toList()

    /**
     * Issue #280: a session plays within this time of its sound being ready, whatever its picture
     * does: the start rule's 250 ms and room for a slow runner.
     */
    const val PLAYS_AFTER_SOUND_READY_MS = 1_000L

    /** Every session of [kind] in [log] (at least one) played within [PLAYS_AFTER_SOUND_READY_MS] of its sound. */
    fun assertPlayedSoonAfterSound(log: String, kind: String) {
        val times = playsAfterSoundReady(log, kind)
        assertTrue(
            "every \"$kind\" session plays within $PLAYS_AFTER_SOUND_READY_MS ms of its sound being ready (F5): $times ms; log: $log",
            times.isNotEmpty() && times.all { it <= PLAYS_AFTER_SOUND_READY_MS },
        )
    }

    /**
     * Well above every time measured so far, and a second below the detection time of 5 s that the
     * tests of renewals and changes of mode use: a session that takes longer is a regression,
     * before it becomes an outage. It counts the connection and the camera's first sound as well;
     * [PLAYS_AFTER_SOUND_READY_MS] checks the app's own part.
     */
    const val PLAYS_WITHIN_MS = 4_000L

    /** The detection time of those tests, the default of the app. */
    const val DETECTION_S = 5
}
