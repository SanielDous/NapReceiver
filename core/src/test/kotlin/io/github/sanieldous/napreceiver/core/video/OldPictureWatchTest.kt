package io.github.sanieldous.napreceiver.core.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OldPictureWatchTest {

    /**
     * Renders every 10 ms from [fromMs] to [toMs]; the player waits where [waiting] says, and a wait
     * counts as buffering from 1 s on, timed as the stall watch does. The changes it got.
     */
    private fun OldPictureWatch.run(
        fromMs: Long,
        toMs: Long,
        frames: (Long) -> Long,
        shown: Boolean = true,
        waiting: (Long) -> Boolean = { false },
    ): List<Pair<Long, OldPictureChange>> {
        val changes = mutableListOf<Pair<Long, OldPictureChange>>()
        var waitSince: Long? = null
        var now = fromMs
        while (now <= toMs) {
            val waits = waiting(now)
            waitSince = if (waits) waitSince ?: now else null
            val buffering = waitSince?.let { now - it >= VideoStallWatch.SHORTEST_BUFFERING.inWholeMilliseconds } ?: false
            val change = next(now, shown, !waits, buffering, frames(now))
            if (change != OldPictureChange.NONE && change != OldPictureChange.MOVED) changes += now to change
            now += 10
        }
        return changes
    }

    @Test
    fun `a picture that stands for 15 s is told as old, and the next frame ends it`() {
        val watch = OldPictureWatch(15_000)
        val changes = watch.run(0, 30_000, frames = { t -> if (t < 25_000) minOf(t, 5_000) / 66 else t / 66 })
        assertEquals(listOf(19_950L to OldPictureChange.OLD, 25_000L to OldPictureChange.MOVES_AGAIN), changes)
        assertEquals(20_050, watch.stoodForMs)
        assertFalse(watch.old)
    }

    @Test
    fun `a short wait of the player keeps the notice`() {
        val watch = OldPictureWatch(15_000)
        val changes = watch.run(0, 30_000, frames = { minOf(it, 5_000) / 66 }, waiting = { it in 22_000 until 22_999 })
        assertEquals(listOf(19_950L to OldPictureChange.OLD), changes)
        assertTrue(watch.old)
    }

    @Test
    fun `a wait of 1 s or more ends the notice, and it comes again 15 s after the wait`() {
        val watch = OldPictureWatch(15_000)
        val changes = watch.run(0, 40_000, frames = { minOf(it, 5_000) / 66 }, waiting = { it in 22_000 until 23_500 })
        assertEquals(
            listOf(19_950L to OldPictureChange.OLD, 23_000L to OldPictureChange.ENDED, 38_500L to OldPictureChange.OLD),
            changes,
        )
    }

    @Test
    fun `a new notice is never told during a wait, only once the player plays again`() {
        val watch = OldPictureWatch(15_000)
        // The 15 s are over at 19.95 s, within a wait of 800 ms that began at 19.5 s.
        val changes = watch.run(0, 25_000, frames = { minOf(it, 5_000) / 66 }, waiting = { it in 19_500 until 20_300 })
        assertEquals(listOf(20_300L to OldPictureChange.OLD), changes)
    }

    @Test
    fun `a new notice is not told in the first second of a wait that becomes buffering`() {
        val watch = OldPictureWatch(15_000)
        val changes = watch.run(0, 25_000, frames = { minOf(it, 5_000) / 66 }, waiting = { it >= 19_500 })
        assertEquals(emptyList(), changes)
        assertFalse(watch.old)
    }

    @Test
    fun `a picture not shown is not watched, and its notice goes`() {
        val watch = OldPictureWatch(15_000)
        watch.run(0, 20_000, frames = { minOf(it, 5_000) / 66 })
        assertTrue(watch.old)
        assertEquals(OldPictureChange.ENDED, watch.next(20_010, false, true, false, 75))
        assertEquals(OldPictureChange.NONE, watch.next(20_020, false, true, false, 75))
        // Shown again: the clock starts from then.
        assertEquals(emptyList(), watch.run(20_030, 35_020, frames = { 75 }))
        assertEquals(listOf(35_030L to OldPictureChange.OLD), watch.run(35_030, 35_030, frames = { 75 }))
    }

    @Test
    fun `the end of the watch ends a notice once`() {
        val watch = OldPictureWatch(15_000)
        watch.run(0, 20_000, frames = { minOf(it, 5_000) / 66 })
        assertTrue(watch.end())
        assertFalse(watch.end())
    }
}
