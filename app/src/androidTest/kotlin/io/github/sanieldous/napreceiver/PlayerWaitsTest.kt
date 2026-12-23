package io.github.sanieldous.napreceiver

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The count of the player's waits that the picture and video tests compare. */
@RunWith(AndroidJUnit4::class)
class PlayerWaitsTest {

    /** The log of run 49714567030: one wait, and the line of the data rate right after it. */
    @Test
    fun theLineOfTheDataRateIsNoWait() {
        val log = """
            04:16:39.305 Monitor: playback state 2
            04:16:41.162 Monitor: playback state 3
            04:16:44.297 Monitor: video decoder switched off
            04:16:44.302 Monitor: playback state 2
            04:16:44.312 Monitor: receiving 473 kbit/s, playback state 2
        """.trimIndent()

        assertEquals(2, playerWaits(log))
    }

    @Test
    fun otherStatesAreNoWait() {
        val log = """
            04:16:39.290 Monitor: playback state 1
            04:16:41.162 Monitor: playback state 3
            04:16:45.000 Monitor: playback state 4
        """.trimIndent()

        assertEquals(0, playerWaits(log))
    }

    /** The wait of run 51256130928, one that never ended, and a wait across midnight. */
    @Test
    fun eachWaitLastsUntilTheNextState() {
        val log = """
            05:41:26.204 Monitor: audio renderer not ready
            05:41:26.206 Monitor: playback state 2
            05:41:26.206 Monitor: at the wait: 2321 ms buffered
            05:41:26.214 Monitor: playback state 3
            05:41:26.670 Monitor: receiving 507 kbit/s, playback state 3
            23:59:59.900 Monitor: playback state 2
            23:59:59.950 Monitor: receiving 507 kbit/s, playback state 2
            00:00:00.400 Monitor: playback state 3
            00:00:01.000 Monitor: playback state 2
        """.trimIndent()

        assertEquals(listOf(8L, 500L, Long.MAX_VALUE), playerWaitsMs(log))
        assertEquals(3, playerWaits(log))
    }

    /**
     * Run 51259227184: the audio renderer was not ready before the one wait (an audio device that
     * stalled), the video never. A second wait with both named, and one after both were ready.
     */
    @Test
    fun eachWaitNamesTheRenderersNotReadyBeforeIt() {
        val log = """
            06:14:28.353 Monitor: first video frame on the screen
            06:14:28.354 Monitor: audio renderer not ready
            06:14:28.354 Monitor: playback state 2
            06:14:28.357 Monitor: audio renderer ready
            06:14:28.357 Monitor: playback state 3
            06:14:30.000 Monitor: video renderer not ready
            06:14:30.001 Monitor: audio renderer not ready
            06:14:30.002 Monitor: playback state 2
            06:14:30.010 Monitor: receiving 473 kbit/s, playback state 2
            06:14:30.100 Monitor: video renderer ready
            06:14:30.100 Monitor: audio renderer ready
            06:14:30.101 Monitor: playback state 3
            06:14:31.000 Monitor: playback state 2
        """.trimIndent()

        assertEquals(listOf(setOf("audio"), setOf("video", "audio"), emptySet<String>()), waitRenderers(log))
        assertEquals(3, playerWaits(log))
        assertEquals(1, videoNotReadyReports(log))
    }

    /** The renderer's own line about a frame not at hand is no report of Media3's. */
    @Test
    fun onlyMediasReportOfTheVideoRendererCounts() {
        val log = """
            06:14:28.389 Monitor: video not ready (no frame at hand), the sound plays on
            06:14:28.400 Monitor: audio renderer not ready
        """.trimIndent()

        assertEquals(0, videoNotReadyReports(log))
    }
}
