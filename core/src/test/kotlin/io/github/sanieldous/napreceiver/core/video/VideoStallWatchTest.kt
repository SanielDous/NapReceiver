package io.github.sanieldous.napreceiver.core.video

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class VideoStallWatchTest {

    /** A renderer that renders every 10 ms from [fromMs] to [toMs] with these counts; the actions it got. */
    private fun VideoStallWatch.run(
        fromMs: Long,
        toMs: Long,
        watching: Boolean = true,
        frames: (Long) -> Long,
        inputs: (Long) -> Long = { it / 66 },
        sourceReady: Boolean = true,
    ): List<Pair<Long, VideoStallAction>> {
        val actions = mutableListOf<Pair<Long, VideoStallAction>>()
        var now = fromMs
        while (now <= toMs) {
            val action = next(now, watching, frames(now), inputs(now), sourceReady)
            if (action != VideoStallAction.NONE) actions += now to action
            now += 10
        }
        return actions
    }

    @Test
    fun `frames that keep coming need nothing`() {
        val watch = VideoStallWatch()
        assertEquals(emptyList(), watch.run(0, 600_000, frames = { it / 66 }))
    }

    @Test
    fun `a picture that stands still while video comes in gets a new decoder after 6 s, then after 10, 20, 40 s`() {
        val watch = VideoStallWatch()
        // The last frame at 9.966 s (frame 151), then none.
        val actions = watch.run(0, 90_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals(
            listOf(
                15_970L to VideoStallAction.RESTART_DECODER,
                25_970L to VideoStallAction.RESTART_DECODER,
                45_970L to VideoStallAction.RESTART_DECODER,
                85_970L to VideoStallAction.RESTART_DECODER,
            ),
            actions,
        )
        assertEquals(4, watch.restarts)
        // The clock of the last frame is not reset by the restarts.
        assertEquals(80_030, watch.sinceLastFrameMs(90_000))
    }

    @Test
    fun `the waits double up to five minutes`() {
        val watch = VideoStallWatch()
        assertEquals(6.seconds, watch.waitBefore(0))
        assertEquals(10.seconds, watch.waitBefore(1))
        assertEquals(20.seconds, watch.waitBefore(2))
        assertEquals(160.seconds, watch.waitBefore(5))
        assertEquals(5.minutes, watch.waitBefore(6))
        assertEquals(5.minutes, watch.waitBefore(50))
    }

    @Test
    fun `a frame after a restart is the recovery, and the count starts anew`() {
        val watch = VideoStallWatch()
        // Frames until 10 s, none until 18 s, then again.
        val actions = watch.run(0, 60_000, frames = { t -> if (t < 18_000) minOf(t, 10_000) / 66 else t / 66 })
        assertEquals(listOf(15_970L to VideoStallAction.RESTART_DECODER, 18_000L to VideoStallAction.RECOVERED), actions)
        assertEquals(1, watch.restartsBeforeRecovery)
        assertEquals(2_030, watch.recoveryMs)
        assertEquals(0, watch.restarts)
    }

    @Test
    fun `a gap of the frames shorter than 6 s is no stall`() {
        val watch = VideoStallWatch()
        val actions = watch.run(0, 60_000, frames = { t -> if (t in 10_000 until 15_900) 151 else t / 66 })
        assertEquals(emptyList(), actions)
    }

    @Test
    fun `without video coming in nothing stands still`() {
        val watch = VideoStallWatch()
        // The camera sends no video from 10 s on: no frames, no input, nothing held for the decoder.
        val actions = watch.run(
            0,
            120_000,
            frames = { minOf(it, 10_000) / 66 },
            inputs = { minOf(it, 10_000) / 66 },
            sourceReady = false,
        )
        assertEquals(emptyList(), actions)
    }

    @Test
    fun `a decoder that takes video in and gives nothing out is a stall`() {
        val watch = VideoStallWatch()
        // Nothing waits in the player between two samples, but the decoder took them all in. The
        // clock runs from the last render before the first sample after the last frame.
        val actions = watch.run(0, 20_000, frames = { minOf(it, 10_000) / 66 }, sourceReady = false)
        assertEquals(listOf(16_030L to VideoStallAction.RESTART_DECODER), actions)
    }

    @Test
    fun `a decoder that takes nothing in while video waits for it is a stall`() {
        val watch = VideoStallWatch()
        val actions = watch.run(0, 20_000, frames = { minOf(it, 10_000) / 66 }, inputs = { minOf(it, 10_000) / 66 })
        assertEquals(listOf(15_970L to VideoStallAction.RESTART_DECODER), actions)
    }

    @Test
    fun `while not watching the clock and the count start anew`() {
        val watch = VideoStallWatch()
        watch.run(0, 17_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals(1, watch.restarts)
        // The player waits, or the app has no screen: nothing is watched.
        assertEquals(emptyList(), watch.run(17_010, 40_000, watching = false, frames = { 151 }))
        assertEquals(0, watch.restarts)
        assertEquals(0, watch.sinceLastFrameMs(40_000))
        // Back, still without frames: the first wait again, from the return.
        assertEquals(
            listOf(46_010L to VideoStallAction.RESTART_DECODER),
            watch.run(40_010, 50_000, frames = { 151 }),
        )
    }

    @Test
    fun `fewer frames than before, as with a new session, count as a frame`() {
        val watch = VideoStallWatch()
        watch.run(0, 17_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals(VideoStallAction.RECOVERED, watch.next(17_010, true, 3, 300, true))
    }

    @Test
    fun `after four restarts in a row without a frame the watch gives up for the session`() {
        val watch = VideoStallWatch()
        val actions = watch.run(0, 600_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals(
            listOf(
                15_970L to VideoStallAction.RESTART_DECODER,
                25_970L to VideoStallAction.RESTART_DECODER,
                45_970L to VideoStallAction.RESTART_DECODER,
                85_970L to VideoStallAction.RESTART_DECODER,
                165_970L to VideoStallAction.GIVE_UP,
            ),
            actions,
        )
        assertEquals("4 restarts in a row brought no frame", watch.gaveUpBecause)
        // Not even a pause of the watching brings it back within the session.
        assertEquals(emptyList(), watch.run(600_010, 610_000, watching = false, frames = { 151 }))
        assertEquals(emptyList(), watch.run(610_010, 900_000, frames = { 151 }))
        // A new session starts afresh.
        watch.endSession()
        assertEquals(null, watch.gaveUpBecause)
        assertEquals(0, watch.sessionRestarts)
        assertEquals(listOf(906_010L to VideoStallAction.RESTART_DECODER), watch.run(900_010, 910_000, frames = { 151 }))
    }

    @Test
    fun `a picture that keeps freezing and coming back gives up after ten restarts in the session`() {
        val watch = VideoStallWatch()
        // Each minute: frames for 30 s, then none for 30 s; each freeze needs one restart, which helps.
        val frozen = { t: Long -> (t % 60_000) >= 30_000 }
        var frames = 0L
        val actions = watch.run(0, 900_000, frames = { t -> if (frozen(t)) frames else ++frames })
        val restarts = actions.filter { it.second == VideoStallAction.RESTART_DECODER }
        assertEquals(10, restarts.size)
        assertEquals(VideoStallAction.GIVE_UP, actions.last().second)
        assertEquals("10 restarts in this session", watch.gaveUpBecause)
        assertEquals(10, watch.sessionRestarts)
    }

    @Test
    fun `after giving up one more try is allowed, and it counts toward the session`() {
        val watch = VideoStallWatch()
        watch.run(0, 200_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals(4, watch.sessionRestarts)
        assertEquals(true, watch.retry(200_000))
        assertEquals(null, watch.gaveUpBecause)
        assertEquals(5, watch.sessionRestarts)
        assertEquals(1, watch.restarts)
        // Watching again as after a first restart: the next one after 10 s without a frame.
        assertEquals(listOf(210_010L to VideoStallAction.RESTART_DECODER), watch.run(200_010, 215_000, frames = { 151 }))
        // Not twice without giving up in between.
        assertEquals(false, watch.retry(215_000))
    }

    @Test
    fun `a frame after the retry is the recovery`() {
        val watch = VideoStallWatch()
        watch.giveUp("error of the new decoder")
        assertEquals(true, watch.retry(1_000))
        assertEquals(VideoStallAction.NONE, watch.next(1_010, true, 10, 100, true))
        assertEquals(VideoStallAction.RECOVERED, watch.next(1_500, true, 11, 101, true))
        assertEquals(1, watch.restartsBeforeRecovery)
        assertEquals(500, watch.recoveryMs)
    }

    @Test
    fun `a renderer that gives up for its own reason stops the watch until a retry or a new session`() {
        val watch = VideoStallWatch()
        watch.giveUp("error of the new decoder")
        assertEquals("error of the new decoder", watch.gaveUpBecause)
        assertEquals(emptyList(), watch.run(0, 60_000, frames = { 151 }))
        watch.giveUp("another")
        assertEquals("error of the new decoder", watch.gaveUpBecause)
        watch.endSession()
        assertEquals(null, watch.gaveUpBecause)
    }

    @Test
    fun `no retry once the session has used all its restarts`() {
        val watch = VideoStallWatch(maxRestartsPerSession = 2)
        watch.run(0, 100_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals("2 restarts in this session", watch.gaveUpBecause)
        assertEquals(false, watch.retry(100_000))
    }
}
