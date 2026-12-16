package io.github.sanieldous.napreceiver.core.reconnect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AttemptTimeTest {

    @Test
    fun `the long bound only until the first sound of the session`() {
        assertEquals(AttemptTime.longestMs(30), AttemptTime.boundMs(described = true, soundArrived = false, gracePeriodSeconds = 30))
        // A session that played and went silent: the usual time from its last sound.
        assertEquals(AttemptTime.USUAL_MS, AttemptTime.boundMs(described = true, soundArrived = true, gracePeriodSeconds = 30))
        // Not described yet: no answer of the camera, the usual time.
        assertEquals(AttemptTime.USUAL_MS, AttemptTime.boundMs(described = false, soundArrived = false, gracePeriodSeconds = 30))
    }

    @Test
    fun `an attempt waits half the grace period, from 5 to 15 seconds`() {
        assertEquals(5_000L, AttemptTime.longestMs(10))
        assertEquals(10_000L, AttemptTime.longestMs(20))
        assertEquals(15_000L, AttemptTime.longestMs(30))
        assertEquals(15_000L, AttemptTime.longestMs(45))
        assertEquals(15_000L, AttemptTime.longestMs(120))
    }

    @Test
    fun `the bound is clamped at both ends`() {
        assertEquals(AttemptTime.USUAL_MS, AttemptTime.longestMs(0))
        assertEquals(AttemptTime.USUAL_MS, AttemptTime.longestMs(9))
        assertEquals(AttemptTime.USUAL_MS, AttemptTime.longestMs(-5))
        assertEquals(12_500L, AttemptTime.longestMs(25))
        assertEquals(AttemptTime.LONGEST_MS, AttemptTime.longestMs(31))
        assertEquals(AttemptTime.LONGEST_MS, AttemptTime.longestMs(Int.MAX_VALUE))
    }

    @Test
    fun `two attempts always fit into the grace period from 10 seconds on`() {
        for (grace in 10..600) {
            assertTrue(2 * AttemptTime.longestMs(grace) <= grace * 1_000L, "grace $grace s")
        }
    }
}
