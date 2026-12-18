package io.github.sanieldous.napreceiver.core.reconnect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AttemptTimeTest {

    @Test
    fun `the long bound only until the first sound of the session`() {
        for (dataFlowing in listOf(true, false)) {
            assertEquals(AttemptTime.longestMs(30), bound(described = true, soundArrived = false, played = false, dataFlowing))
            // A session that played and went silent: the usual time from its last sound.
            assertEquals(AttemptTime.USUAL_MS, bound(described = true, soundArrived = true, played = true, dataFlowing))
            // Not described yet: no answer of the camera, the usual time.
            assertEquals(AttemptTime.USUAL_MS, bound(described = false, soundArrived = false, played = false, dataFlowing))
        }
    }

    @Test
    fun `issue 179 a session whose sound waits for the player keeps the long bound from the start of the attempt`() {
        // Sound arrived, but the player waits for the first key frame, and its data still arrives.
        for (grace in listOf(10, 20, 30, 120)) {
            assertEquals(AttemptTime.longestMs(grace), bound(described = true, soundArrived = true, played = false, dataFlowing = true, grace))
        }
        // Waiting to play until that bound, counted from the start of the attempt.
        assertTrue(waits(sinceAttemptMs = 0))
        assertTrue(waits(sinceAttemptMs = 14_999))
        assertFalse(waits(sinceAttemptMs = 15_000))
        assertFalse(waits(sinceAttemptMs = 5_000, grace = 10))
        // Played, without sound, or without an answer: not waiting to play.
        assertFalse(waits(played = true))
        assertFalse(waits(soundArrived = false))
        assertFalse(waits(described = false))
    }

    @Test
    fun `issue 179 a session whose data stopped before it played is dead and gets the usual time`() {
        // Review of PR 181, N1: weak Wi-Fi, no word of a lost network, nothing arrives any more.
        assertEquals(AttemptTime.USUAL_MS, bound(described = true, soundArrived = true, played = false, dataFlowing = false))
        assertFalse(waits(dataFlowing = false))
        assertFalse(waits(dataFlowing = false, sinceAttemptMs = 0))
    }

    private fun bound(described: Boolean, soundArrived: Boolean, played: Boolean, dataFlowing: Boolean, grace: Int = 30): Long =
        AttemptTime.boundMs(described, soundArrived, played, dataFlowing, grace)

    private fun waits(
        described: Boolean = true,
        soundArrived: Boolean = true,
        played: Boolean = false,
        dataFlowing: Boolean = true,
        sinceAttemptMs: Long = 1_000,
        grace: Int = 30,
    ): Boolean = AttemptTime.waitsToPlay(described, soundArrived, played, dataFlowing, sinceAttemptMs, grace)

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
