package io.github.sanieldous.napreceiver.core.watchdog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Issue #312: a hold is judged by the camera's sound packets and the playback thread, never by the renderer. */
class HeldSoundTest {

    private val held = HeldSound(gapMs = 2_000)

    @Test
    fun `packets in every tick are a hold from the first tick`() {
        assertEquals(10_000, held.tick(10_000, 9_990, null))
        assertEquals(10_000, held.tick(11_000, 10_980, null))
        assertEquals(10_000, held.tick(12_000, 11_600, null))
    }

    @Test
    fun `a quiet camera that sends no sound packets holds nothing`() {
        assertNull(held.tick(10_000, null, null))
        // The last packet before the quiet room is two seconds old: no flow.
        assertNull(held.tick(12_000, 10_000, null))
        assertNull(held.tick(60_000, 10_000, null))
    }

    @Test
    fun `sparse packets of a camera in silence are a flow, the stray one is not`() {
        // A frame every 400 ms (Opus DTX), one every 1.9 s: a flow.
        assertEquals(1_000, held.tick(1_000, 800, null))
        assertEquals(1_000, held.tick(2_900, 1_000, null))
        // A packet every 2 s or less often: each tick sees a gap of the limit, no flow.
        assertNull(held.tick(5_000, 3_000, null))
        assertEquals(6_000, held.tick(6_000, 5_500, null), "a new flow begins anew")
    }

    @Test
    fun `a gap of one tick ends the flow and the next begins anew`() {
        held.tick(1_000, 900, null)
        held.tick(2_000, 1_900, null)
        assertNull(held.tick(4_000, 1_900, null))
        assertEquals(5_000, held.tick(5_000, 4_900, null))
    }

    @Test
    fun `a new session starts without packets`() {
        held.tick(1_000, 900, null)
        assertNull(held.tick(2_000, null, null))
        assertEquals(3_000, held.tick(3_000, 2_950, null))
    }

    @Test
    fun `a playback thread that stands still is a hold also for a quiet camera, and the earlier sign counts`() {
        assertEquals(7_500, held.tick(9_000, null, 7_500))
        assertEquals(7_500, held.tick(10_000, 9_900, 7_500))
        assertEquals(10_000, held.tick(11_000, 10_900, null))
    }
}
