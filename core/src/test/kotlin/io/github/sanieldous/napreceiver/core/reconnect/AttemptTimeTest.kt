package io.github.sanieldous.napreceiver.core.reconnect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AttemptTimeTest {

    /** Issue #301, review of PR #302: while data arrives, or none was counted yet, the last sound counts, as before. */
    @Test
    fun `the last sign of life is the last sound while data arrives`() {
        val now = 100_000L
        assertEquals(now - 4_000, AttemptTime.lastSignOfLifeMs(now - 4_000, now - 1_000, now, 5_000))
        assertEquals(now - 4_000, AttemptTime.lastSignOfLifeMs(now - 4_000, now - 4_999, now, 5_000))
        // No data of the session counted yet (a new attempt).
        assertEquals(now - 4_000, AttemptTime.lastSignOfLifeMs(now - 4_000, 0, now, 5_000))
        // Sound older than the last packet: the sound, as before.
        assertEquals(now - 9_000, AttemptTime.lastSignOfLifeMs(now - 9_000, now - 6_000, now, 5_000))
    }

    /** Issue #301, review of PR #302: once data stopped for the detection time, held sound counts no more. */
    @Test
    fun `the last sign of life is the last packet once data stopped for the detection time`() {
        val now = 100_000L
        assertEquals(now - 5_000, AttemptTime.lastSignOfLifeMs(now, now - 5_000, now, 5_000))
        assertEquals(now - 3_000, AttemptTime.lastSignOfLifeMs(now - 500, now - 3_000, now, 3_000))
    }

    /**
     * Review of PR #302, finding 2: the link stops at T0 and the player holds h seconds. As the
     * service checks once a tick (reconnectIfStuck: no attempt within [AttemptTime.USUAL_MS] of the
     * last sign of life, then the first wait of [ReconnectPolicy], 1 s, then [ScheduledAttempt.runs]),
     * the first attempt comes at T0 + 6 s whatever h is, as it did for h = 0 before. Before, it came
     * at T0 + h + 6 s, and with 3 s / 10 s and h ≥ 7 s only after the alarm at T0 + 13 s.
     */
    @Test
    fun `the first attempt after a stopped link comes as long after the last packet whatever the player holds`() {
        for (detectionS in listOf(3, 5)) {
            for (held in listOf(0, 3, 7, 11)) {
                val t0 = 1_000_000L
                var scheduledAt: Long? = null
                for (s in 1..30) {
                    val now = t0 + s * 1_000L
                    val lastSound = t0 + minOf(s, held) * 1_000L
                    // The watchdog says broken from the detection time after the last packet on.
                    val broken = s >= detectionS
                    if (broken && now - AttemptTime.lastSignOfLifeMs(lastSound, t0, now, detectionS * 1_000L) >= AttemptTime.USUAL_MS) {
                        scheduledAt = now
                        break
                    }
                }
                val at = checkNotNull(scheduledAt) { "detection $detectionS s, held $held s" }
                assertEquals(t0 + maxOf(5, detectionS) * 1_000L, at, "detection $detectionS s, held $held s")
                val attemptAt = at + ReconnectPolicy().delayBefore(1).inWholeMilliseconds
                assertEquals(t0 + 6_000L, attemptAt, "detection $detectionS s, held $held s")
                val lastSound = t0 + minOf((attemptAt - t0) / 1_000, held.toLong()) * 1_000L
                val life = AttemptTime.lastSignOfLifeMs(lastSound, t0, attemptAt, detectionS * 1_000L)
                assertTrue(ScheduledAttempt.runs(sessionAlive = true, connected = false, sinceLastSoundMs = attemptAt - life))
            }
        }
    }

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
