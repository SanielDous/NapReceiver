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
}
