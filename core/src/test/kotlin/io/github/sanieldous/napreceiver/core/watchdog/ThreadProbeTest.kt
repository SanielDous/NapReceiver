package io.github.sanieldous.napreceiver.core.watchdog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Issue #312: the probe of the playback thread, late by the clock and by the ticks that found it unanswered. */
class ThreadProbeTest {

    private val probe = ThreadProbe(lateMs = 1_500)
    private val sent = mutableListOf<Long>()
    private var answered = 0L

    private fun tick(nowMs: Long): Long? = probe.tick(nowMs, answered) { sent += it }

    @Test
    fun `a thread that answers is never late and gets a new probe at every tick`() {
        for (second in 1L..60L) {
            assertNull(tick(second * 1_000))
            answered = sent.last()
        }
        assertEquals(60, sent.size)
    }

    @Test
    fun `a thread that stands still is late from the second tick after the probe, since the probe`() {
        assertNull(tick(10_000))
        assertNull(tick(11_000))
        assertEquals(10_000, tick(12_000))
        assertEquals(10_000, tick(13_000))
        assertEquals(listOf(10_000L), sent, "one probe at a time")
        answered = 10_000
        assertNull(tick(14_000), "it answers again")
        assertEquals(listOf(10_000L, 14_000L), sent)
    }

    @Test
    fun `after a standstill of the whole process the first tick finds no late probe`() {
        assertNull(tick(10_000))
        // Nothing ran for 20 s, neither the ticks nor the playback thread.
        assertNull(tick(30_000), "by the clock alone it would be late")
        answered = 10_000
        assertNull(tick(31_000))
    }

    @Test
    fun `a thread that stays still after the standstill is late at the next tick`() {
        assertNull(tick(10_000))
        assertNull(tick(30_000))
        assertEquals(10_000, tick(31_000))
    }

    @Test
    fun `ticks close together do not make a probe late before its time`() {
        assertNull(tick(10_000))
        assertNull(tick(10_500))
        assertNull(tick(11_499))
        assertEquals(10_000, tick(11_500))
    }
}
