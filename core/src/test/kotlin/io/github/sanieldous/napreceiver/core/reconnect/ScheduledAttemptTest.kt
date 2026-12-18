package io.github.sanieldous.napreceiver.core.reconnect

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScheduledAttemptTest {

    @Test
    fun `a session that ended runs its attempt after the first wait, though its sound was just now`() {
        // The tick notes sound once a second, so at the end of a playing session it is at most
        // a second old, and the first attempt follows a second later.
        for (sinceLastSoundMs in listOf(0L, 500L, 1_000L, 1_999L, 2_000L, 60_000L)) {
            assertTrue(ScheduledAttempt.runs(sessionAlive = false, connected = false, sinceLastSoundMs = sinceLastSoundMs))
        }
    }

    @Test
    fun `a session that ended runs its attempt also while the watchdog still says connected`() {
        assertTrue(ScheduledAttempt.runs(sessionAlive = false, connected = true, sinceLastSoundMs = 0L))
        assertTrue(ScheduledAttempt.runs(sessionAlive = false, connected = true, sinceLastSoundMs = 10_000L))
    }

    @Test
    fun `a stalled session whose sound came back during the wait is left alone`() {
        assertFalse(ScheduledAttempt.runs(sessionAlive = true, connected = false, sinceLastSoundMs = 0L))
        assertFalse(ScheduledAttempt.runs(sessionAlive = true, connected = false, sinceLastSoundMs = 1_999L))
    }

    @Test
    fun `a stalled session that is connected again is left alone`() {
        assertFalse(ScheduledAttempt.runs(sessionAlive = true, connected = true, sinceLastSoundMs = 0L))
        assertFalse(ScheduledAttempt.runs(sessionAlive = true, connected = true, sinceLastSoundMs = 60_000L))
    }

    @Test
    fun `issue 179 a session whose sound waits for the player to begin is not replaced`() {
        assertFalse(ScheduledAttempt.runs(sessionAlive = true, connected = false, sinceLastSoundMs = 10_000L, waitsToPlay = true))
        // Once its bound is over, or if it ended, the attempt runs.
        assertTrue(ScheduledAttempt.runs(sessionAlive = true, connected = false, sinceLastSoundMs = 10_000L, waitsToPlay = false))
        assertTrue(ScheduledAttempt.runs(sessionAlive = false, connected = false, sinceLastSoundMs = 10_000L, waitsToPlay = true))
    }

    @Test
    fun `a stalled session still without sound gets its attempt`() {
        assertTrue(ScheduledAttempt.runs(sessionAlive = true, connected = false, sinceLastSoundMs = ScheduledAttempt.RECOVERING_MS))
        assertTrue(ScheduledAttempt.runs(sessionAlive = true, connected = false, sinceLastSoundMs = AttemptTime.USUAL_MS + 1_000L))
    }
}
