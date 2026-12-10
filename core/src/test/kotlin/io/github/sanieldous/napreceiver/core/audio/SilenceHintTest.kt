package io.github.sanieldous.napreceiver.core.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SilenceHintTest {

    private val quiet = -69.0
    private val loud = -30.0

    /** Feeds one update per second from [fromS] to [toS] inclusive. */
    private fun SilenceHint.run(fromS: Int, toS: Int, connected: Boolean = true, level: Double? = quiet) {
        for (s in fromS..toS) update(s * 1000L, connected, level)
    }

    @Test
    fun `F29a the hint is due after the configured silence and not before`() {
        val hint = SilenceHint(after = 30.minutes)
        hint.run(0, 30 * 60 - 1)
        assertFalse(hint.due)
        assertTrue(hint.update(30 * 60 * 1000L, connected = true, loudestDbfs = quiet))
        assertEquals(30.minutes, hint.silentFor)
    }

    @Test
    fun `a sound ends the hint and starts the time again`() {
        val hint = SilenceHint(after = 10.seconds)
        hint.run(0, 10)
        assertTrue(hint.due)
        assertFalse(hint.update(11_000, connected = true, loudestDbfs = loud))
        assertEquals(Duration.ZERO, hint.silentFor)
        hint.run(12, 20)
        assertFalse(hint.due)
        hint.run(21, 21)
        assertTrue(hint.due)
    }

    @Test
    fun `a level at the threshold is not a sound`() {
        val hint = SilenceHint(after = 5.seconds, thresholdDbfs = -55.0)
        hint.run(0, 5, level = -55.0)
        assertTrue(hint.due)
        assertFalse(hint.update(6_000, connected = true, loudestDbfs = -54.9))
    }

    @Test
    fun `the time of an outage does not count and the time before it is kept`() {
        val hint = SilenceHint(after = 10.seconds)
        hint.run(0, 6)
        hint.run(7, 600, connected = false, level = null)
        assertEquals(6.seconds, hint.silentFor)
        assertFalse(hint.due)
        // Not even quiet audio during the outage counts.
        hint.run(601, 601, connected = false, level = quiet)
        assertEquals(6.seconds, hint.silentFor)
        // The first update after the outage only restarts the clock.
        hint.run(602, 605)
        assertEquals(9.seconds, hint.silentFor)
        hint.run(606, 606)
        assertTrue(hint.due)
    }

    @Test
    fun `the hint is not due during an outage and returns after it`() {
        val hint = SilenceHint(after = 5.seconds)
        hint.run(0, 5)
        assertTrue(hint.due)
        assertFalse(hint.update(6_000, connected = false, loudestDbfs = null))
        assertTrue(hint.update(7_000, connected = true, loudestDbfs = quiet))
    }

    @Test
    fun `a sound while not connected ends the silence too`() {
        val hint = SilenceHint(after = 10.seconds)
        hint.run(0, 9)
        hint.update(10_000, connected = false, loudestDbfs = loud)
        assertEquals(Duration.ZERO, hint.silentFor)
        hint.run(11, 20)
        assertFalse(hint.due)
    }

    @Test
    fun `a long gap between updates adds only the longest step`() {
        val hint = SilenceHint(after = 30.minutes)
        hint.update(0, connected = true, loudestDbfs = quiet)
        hint.update(20 * 60 * 1000L, connected = true, loudestDbfs = quiet)
        assertEquals(5.seconds, hint.silentFor)
        // Irregular but short steps count in full.
        hint.update(20 * 60 * 1000L + 2_500, connected = true, loudestDbfs = quiet)
        assertEquals(7.5.seconds, hint.silentFor)
    }

    @Test
    fun `the default threshold lies between the resting level and quiet speech`() {
        assertEquals(-55.0, SilenceHint.DEFAULT_THRESHOLD_DBFS)
    }

    @Test
    fun `connected without audio counts as silence`() {
        val hint = SilenceHint(after = 3.seconds)
        hint.run(0, 3, level = null)
        assertTrue(hint.due)
    }

    @Test
    fun `switched off never becomes due but still measures`() {
        val hint = SilenceHint(after = null)
        hint.run(0, 3600)
        assertFalse(hint.due)
        assertEquals(60.minutes, hint.silentFor)
    }

    @Test
    fun `a clock that does not advance adds nothing`() {
        val hint = SilenceHint(after = 5.seconds)
        hint.update(10_000, connected = true, loudestDbfs = quiet)
        hint.update(10_000, connected = true, loudestDbfs = quiet)
        hint.update(9_000, connected = true, loudestDbfs = quiet)
        assertEquals(Duration.ZERO, hint.silentFor)
    }

    @Test
    fun `reset forgets the silence`() {
        val hint = SilenceHint(after = 5.seconds)
        hint.run(0, 10)
        hint.reset()
        assertFalse(hint.due)
        assertEquals(Duration.ZERO, hint.silentFor)
        hint.run(100, 104)
        assertFalse(hint.due)
    }

    @Test
    fun `the duration must be positive`() {
        assertFailsWith<IllegalArgumentException> { SilenceHint(after = Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { SilenceHint(after = (-1).seconds) }
    }
}
