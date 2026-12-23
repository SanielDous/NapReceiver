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
        playerWaiting: (Long) -> Boolean = { false },
    ): List<Pair<Long, VideoStallAction>> {
        val actions = mutableListOf<Pair<Long, VideoStallAction>>()
        var now = fromMs
        while (now <= toMs) {
            val action = next(now, watching, frames(now), inputs(now), sourceReady, playerWaiting = playerWaiting(now))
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

    /**
     * Like [run], but after each restart the renderer has no decoder for [setUpMs] while the new
     * one is set up, as with the slow software decoder of the Android 17 emulator (draft PR #275).
     */
    private fun VideoStallWatch.runWithSlowSetUp(
        fromMs: Long,
        toMs: Long,
        setUpMs: Long = 150,
        frames: (Long) -> Long,
    ): List<Pair<Long, VideoStallAction>> {
        val actions = mutableListOf<Pair<Long, VideoStallAction>>()
        var decoderBackAtMs = Long.MIN_VALUE
        var now = fromMs
        while (now <= toMs) {
            val action = next(now, true, frames(now), now / 66, true, decoderRunning = now >= decoderBackAtMs)
            if (action == VideoStallAction.RESTART_DECODER) decoderBackAtMs = now + setUpMs
            if (action != VideoStallAction.NONE) actions += now to action
            now += 10
        }
        return actions
    }

    @Test
    fun `the set-up of the decoder of a restart keeps the count, so its first frame is the recovery`() {
        val watch = VideoStallWatch()
        // Frames until 10 s, none until 18 s; the new decoder is set up from 15.97 s to 16.12 s.
        val actions = watch.runWithSlowSetUp(0, 60_000, frames = { t -> if (t < 18_000) minOf(t, 10_000) / 66 else t / 66 })
        assertEquals(listOf(15_970L to VideoStallAction.RESTART_DECODER, 18_000L to VideoStallAction.RECOVERED), actions)
        assertEquals(1, watch.restartsBeforeRecovery)
        assertEquals(2_030, watch.recoveryMs)
    }

    @Test
    fun `a decoder that stays stuck behind slow set-ups still backs off and gives up`() {
        val watch = VideoStallWatch()
        val actions = watch.runWithSlowSetUp(0, 200_000, frames = { minOf(it, 10_000) / 66 })
        // The same schedule as with a set-up at once: the waits run from each restart.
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
        assertEquals("4 restarts in a row brought no frame", watch.offBecause)
    }

    @Test
    fun `without a decoder other than after a restart the clock and the count start anew`() {
        val watch = VideoStallWatch()
        watch.runWithSlowSetUp(0, 17_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals(1, watch.restarts)
        // The new decoder ran, and then went for another reason (a new output, say).
        assertEquals(VideoStallAction.NONE, watch.next(17_010, true, 151, 300, true, decoderRunning = false))
        assertEquals(0, watch.restarts)
        assertEquals(0, watch.sinceLastFrameMs(17_010))
    }

    @Test
    fun `a player that stops while the decoder of a restart is set up starts the count anew`() {
        val watch = VideoStallWatch()
        assertEquals(listOf(15_970L to VideoStallAction.RESTART_DECODER), watch.run(0, 15_970, frames = { minOf(it, 10_000) / 66 }))
        assertEquals(VideoStallAction.NONE, watch.next(15_980, true, 151, 300, true, decoderRunning = false))
        assertEquals(1, watch.restarts)
        assertEquals(VideoStallAction.NONE, watch.next(15_990, false, 151, 300, true, decoderRunning = false))
        assertEquals(0, watch.restarts)
        // The player plays again, still without a decoder: nothing holds the count any more.
        assertEquals(VideoStallAction.NONE, watch.next(16_000, true, 151, 300, true, decoderRunning = false))
        assertEquals(0, watch.sinceLastFrameMs(16_000))
    }

    /** Restarted at 15.97 s after the last frame at 10 s; the watch holds while the new decoder is set up. */
    private fun restartedAndHolding(): VideoStallWatch {
        val watch = VideoStallWatch()
        assertEquals(listOf(15_970L to VideoStallAction.RESTART_DECODER), watch.run(0, 15_970, frames = { minOf(it, 10_000) / 66 }))
        assertEquals(VideoStallAction.NONE, watch.next(15_980, true, 151, 300, true, decoderRunning = false))
        assertEquals(1, watch.restarts)
        return watch
    }

    @Test
    fun `a decoder of a restart that never comes holds the watch for good, without a restart or the end`() {
        val watch = VideoStallWatch()
        val actions = watch.runWithSlowSetUp(0, 600_000, setUpMs = 10_000_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals(listOf(15_970L to VideoStallAction.RESTART_DECODER), actions)
        assertEquals(1, watch.restarts)
        assertEquals(null, watch.offBecause)
        // The clock of the last frame runs on.
        assertEquals(590_030, watch.sinceLastFrameMs(600_000))
    }

    @Test
    fun `a decoder whose set-up took longer than the wait gets 6 s from its arrival`() {
        val watch = VideoStallWatch()
        // Each set-up takes 12 s: longer than the 10 s to the second restart.
        val actions = watch.runWithSlowSetUp(0, 54_000, setUpMs = 12_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals(
            listOf(
                15_970L to VideoStallAction.RESTART_DECODER,
                // Arrived at 27.97 s: 6 s from then, not at once.
                33_970L to VideoStallAction.RESTART_DECODER,
                // Arrived at 45.97 s; the 20 s from the restart are longer than the 6 s from then.
                53_970L to VideoStallAction.RESTART_DECODER,
            ),
            actions,
        )
    }

    @Test
    fun `the recovery of a decoder that came late counts from its restart`() {
        val watch = VideoStallWatch()
        val actions = watch.runWithSlowSetUp(0, 40_000, setUpMs = 12_000, frames = { t -> if (t < 30_000) minOf(t, 10_000) / 66 else t / 66 })
        assertEquals(listOf(15_970L to VideoStallAction.RESTART_DECODER, 30_000L to VideoStallAction.RECOVERED), actions)
        assertEquals(14_030, watch.recoveryMs)
        // The next stall starts with the first wait, from the frame.
        assertEquals(
            listOf(40_000L + 6_000 to VideoStallAction.RESTART_DECODER),
            watch.runWithSlowSetUp(40_010, 47_000, frames = { 40_000 / 66 }),
        )
    }

    @Test
    fun `a decoder that fails while the decoder of a restart is set up rests, and its try is not held`() {
        val watch = restartedAndHolding()
        watch.failed(16_000, "error")
        assertEquals("error", watch.offBecause)
        assertEquals(0, watch.restarts)
        assertEquals(true, watch.retry(19_000))
        // The try is being set up: no hold, the tries stay.
        assertEquals(VideoStallAction.NONE, watch.next(19_010, true, 151, 300, true, decoderRunning = false))
        assertEquals(0, watch.sinceLastFrameMs(19_010))
        assertEquals(1, watch.tries)
        // It comes and gives no frame: it rests again 10 s after it came, with no restart in between.
        val actions = watch.run(19_160, 40_000, frames = { 151 })
        assertEquals(listOf(29_160L to VideoStallAction.GIVE_UP), actions)
    }

    @Test
    fun `a try after a rest that is slow to set up recovers with its first frame`() {
        val watch = VideoStallWatch()
        watch.run(0, 1_000, frames = { it / 66 })
        watch.failed(1_000, "error")
        assertEquals(true, watch.retry(4_000))
        assertEquals(VideoStallAction.NONE, watch.next(4_010, true, 15, 60, true, decoderRunning = false))
        assertEquals(VideoStallAction.NONE, watch.next(4_160, true, 15, 63, true))
        assertEquals(VideoStallAction.RECOVERED, watch.next(5_000, true, 16, 75, true))
        assertEquals(1, watch.restartsBeforeRecovery)
        assertEquals(1_000, watch.recoveryMs)
    }

    @Test
    fun `the end of a session or the resume of a rest while a restart is set up holds nothing`() {
        val ended = restartedAndHolding()
        ended.endSession()
        assertEquals(VideoStallAction.NONE, ended.next(16_000, true, 151, 300, true, decoderRunning = false))
        assertEquals(0, ended.restarts)
        assertEquals(0, ended.sessionRestarts)
        assertEquals(0, ended.sinceLastFrameMs(16_000))

        val resumed = restartedAndHolding()
        resumed.failed(16_000, "error")
        resumed.resume()
        assertEquals(null, resumed.offBecause)
        assertEquals(VideoStallAction.NONE, resumed.next(16_010, true, 151, 300, true, decoderRunning = false))
        assertEquals(0, resumed.restarts)
        assertEquals(0, resumed.sinceLastFrameMs(16_010))
    }

    @Test
    fun `a session that needs ten restarts behind slow set-ups gives up at the eleventh`() {
        val watch = VideoStallWatch()
        // Every 10 s the picture stands for 7 s; restarted after 6 s, the new decoder comes 150 ms later.
        val actions = watch.runWithSlowSetUp(0, 107_000, frames = { t -> if (t % 10_000 < 7_000) 1_000_000 + t / 10_000 else t / 66 })
        val expected = (0 until 10).flatMap { k ->
            listOf(k * 10_000L + 6_000 to VideoStallAction.RESTART_DECODER, k * 10_000L + 7_000 to VideoStallAction.RECOVERED)
        } + (106_000L to VideoStallAction.GIVE_UP)
        assertEquals(expected, actions)
        assertEquals("10 restarts in this session", watch.offBecause)
    }

    @Test
    fun `no video while the decoder of a restart is set up keeps the count, and no clock runs`() {
        val watch = restartedAndHolding()
        // The new decoder comes, and the camera sends nothing for a minute.
        assertEquals(VideoStallAction.NONE, watch.next(16_120, true, 151, 241, false))
        val actions = watch.run(16_130, 76_000, frames = { 151 }, inputs = { 241 }, sourceReady = false)
        assertEquals(emptyList(), actions)
        assertEquals(1, watch.restarts)
        // Video comes again: the second wait of 10 s, from the last render without it.
        assertEquals(listOf(86_000L to VideoStallAction.RESTART_DECODER), watch.run(76_010, 90_000, frames = { 151 }))
        assertEquals(2, watch.restarts)
    }

    @Test
    fun `another output while the decoder of a restart is set up starts the clock and the count anew`() {
        val watch = restartedAndHolding()
        // The app goes to the background: the frames go to the picture surface, with a decoder of its own.
        watch.outputChanged()
        assertEquals(0, watch.restarts)
        assertEquals(VideoStallAction.NONE, watch.next(16_000, true, 151, 300, true, decoderRunning = false))
        assertEquals(0, watch.sinceLastFrameMs(16_000))
        // Its decoder comes at 16.5 s and gives no frame: the first wait of 6 s, from then.
        assertEquals(listOf(22_500L to VideoStallAction.RESTART_DECODER), watch.run(16_500, 23_000, frames = { 151 }))
        assertEquals(1, watch.restarts)
    }

    /** Restarted at 15.97 s after the last frame at 10 s, with a decoder that stays stuck. */
    private fun restartedOnce(): VideoStallWatch {
        val watch = VideoStallWatch()
        assertEquals(listOf(15_970L to VideoStallAction.RESTART_DECODER), watch.run(0, 20_000, frames = { minOf(it, 10_000) / 66 }))
        return watch
    }

    @Test
    fun `a wait of the player of 10 ms keeps the count and its back-off`() {
        val watch = restartedOnce()
        assertEquals(VideoStallAction.NONE, watch.next(20_010, true, 151, 400, true, playerWaiting = true))
        assertEquals(false, watch.buffering(20_020))
        assertEquals(VideoStallAction.NONE, watch.next(20_020, true, 151, 400, true))
        assertEquals(1, watch.restarts)
        assertEquals(10_050, watch.sinceLastFrameMs(20_020))
        // The second restart after the 10 s from the first, as without the wait.
        assertEquals(listOf(25_970L to VideoStallAction.RESTART_DECODER), watch.run(20_030, 30_000, frames = { 151 }))
        assertEquals(2, watch.restarts)
    }

    @Test
    fun `a wait of the player of 999 ms keeps the count and its back-off`() {
        val watch = restartedOnce()
        assertEquals(VideoStallAction.NONE, watch.next(20_010, true, 151, 400, true, playerWaiting = true))
        assertEquals(VideoStallAction.NONE, watch.next(21_009, true, 151, 400, true, playerWaiting = true))
        assertEquals(false, watch.buffering(21_009))
        assertEquals(1, watch.restarts)
        assertEquals(listOf(25_970L to VideoStallAction.RESTART_DECODER), watch.run(21_010, 30_000, frames = { 151 }))
        assertEquals(2, watch.restarts)
    }

    @Test
    fun `a wait of the player of 1 s or more is buffering, and the clock and the count start anew`() {
        val watch = restartedOnce()
        assertEquals(VideoStallAction.NONE, watch.next(20_010, true, 151, 400, true, playerWaiting = true))
        assertEquals(false, watch.buffering(21_009))
        assertEquals(true, watch.buffering(21_010))
        assertEquals(VideoStallAction.NONE, watch.next(21_010, true, 151, 400, true, playerWaiting = true))
        assertEquals(0, watch.restarts)
        assertEquals(0, watch.sinceLastFrameMs(21_010))
        // No restart while the player waits on, however long.
        assertEquals(emptyList(), watch.run(21_020, 60_000, frames = { 151 }, playerWaiting = { true }))
        // It plays again, still without frames: the first wait of 6 s, from then.
        assertEquals(listOf(66_010L to VideoStallAction.RESTART_DECODER), watch.run(60_010, 70_000, frames = { 151 }))
        assertEquals(1, watch.restarts)
        assertEquals(false, watch.buffering(70_000))
    }

    @Test
    fun `short waits of the player do not keep a decoder that stays stuck from giving up`() {
        val watch = VideoStallWatch()
        // Every 2 s the player waits for 500 ms; the last frame at 10 s.
        val actions = watch.run(0, 200_000, frames = { minOf(it, 10_000) / 66 }, playerWaiting = { it % 2_000 in 1_000 until 1_500 })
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
    }

    @Test
    fun `a restart that falls due during a short wait comes with the first render after it`() {
        val watch = VideoStallWatch()
        val actions = watch.run(0, 20_000, frames = { minOf(it, 10_000) / 66 }, playerWaiting = { it in 15_900 until 16_400 })
        assertEquals(listOf(16_400L to VideoStallAction.RESTART_DECODER), actions)
        assertEquals(1, watch.restarts)
    }

    @Test
    fun `short waits of the player bring no restarts of their own`() {
        val watch = VideoStallWatch()
        // Frames come between the waits; the player waits for 900 ms every 3 s.
        val waits = { t: Long -> t % 3_000 >= 2_100 }
        assertEquals(emptyList(), watch.run(0, 600_000, frames = { t -> if (waits(t)) t / 3_000 * 45 + 31 else t / 66 }, playerWaiting = waits))
        assertEquals(0, watch.sessionRestarts)
    }

    @Test
    fun `fewer frames than before, as with a new session, count as a frame`() {
        val watch = VideoStallWatch()
        watch.run(0, 17_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals(VideoStallAction.RECOVERED, watch.next(17_010, true, 3, 300, true))
    }

    @Test
    fun `after four restarts in a row without a frame the decoder rests until a try`() {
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
        assertEquals("4 restarts in a row brought no frame", watch.offBecause)
        // Not even a pause of the watching brings it back: only a try does.
        assertEquals(emptyList(), watch.run(600_010, 610_000, watching = false, frames = { 151 }))
        assertEquals(emptyList(), watch.run(610_010, 900_000, frames = { 151 }))
        assertEquals(true, watch.retryDue(900_000))
        // A new session starts afresh.
        watch.endSession()
        assertEquals(null, watch.offBecause)
        assertEquals(0, watch.sessionRestarts)
        assertEquals(false, watch.retryDue(900_000))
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
        assertEquals("10 restarts in this session", watch.offBecause)
        assertEquals(10, watch.sessionRestarts)
        // From now on each rest is the longest.
        assertEquals(30.seconds, watch.restBefore(0))
    }

    @Test
    fun `a decoder that failed rests 3 s, then twice as long after each failed try, up to 30 s`() {
        val watch = VideoStallWatch()
        assertEquals(3.seconds, watch.restBefore(0))
        assertEquals(6.seconds, watch.restBefore(1))
        assertEquals(12.seconds, watch.restBefore(2))
        assertEquals(24.seconds, watch.restBefore(3))
        assertEquals(30.seconds, watch.restBefore(4))
        assertEquals(30.seconds, watch.restBefore(40))
    }

    /** Tries the decoder whenever one is due, from [fromMs] to [toMs]; it fails at once each time. The times of the tries. */
    private fun VideoStallWatch.failEveryTry(fromMs: Long, toMs: Long): List<Long> {
        val tries = mutableListOf<Long>()
        var now = fromMs
        while (now <= toMs) {
            if (retryDue(now)) {
                assertEquals(true, retry(now))
                tries += now
                // The new decoder fails on its first render.
                failed(now + 10, "error of the video decoder")
            }
            now += 10
        }
        return tries
    }

    @Test
    fun `a decoder that fails at every try is tried after 3, 9, 21, 45, 75 and 105 s, then less often`() {
        val watch = VideoStallWatch()
        watch.failed(0, "error of the video decoder")
        assertEquals("error of the video decoder", watch.offBecause)
        assertEquals(3_000, watch.nextTryInMs(0))
        val tries = watch.failEveryTry(10, 1_200_000)
        assertEquals(listOf(3_000L, 9_010L, 21_020L, 45_030L, 75_040L, 105_050L, 135_060L), tries.take(7))
        // Then every 30 s, up to 20 tries, then every 5 minutes.
        val gaps = tries.zipWithNext { a, b -> b - a }
        assertEquals(true, gaps.subList(4, 19).all { it == 30_010L }, "$gaps")
        assertEquals(true, gaps.drop(19).all { it == 300_010L }, "$gaps")
        assertEquals(22, tries.size)
        // Back in front: at once, and the count starts anew.
        watch.tryAtOnce()
        assertEquals(true, watch.retryDue(1_200_000))
        watch.retry(1_200_000)
        watch.failed(1_200_010, "error")
        assertEquals(30_000, watch.nextTryInMs(1_200_010))
        assertEquals(1, watch.triesInFront)
    }

    @Test
    fun `a decoder that fails all night is tried a few times an hour`() {
        val watch = VideoStallWatch()
        watch.failed(0, "error")
        val tries = watch.failEveryTry(10, 8 * 3_600_000L)
        assertEquals(true, tries.size < 120, "${tries.size} tries")
    }

    @Test
    fun `no try is due before its time, and the app in front makes it due at once`() {
        val watch = VideoStallWatch()
        assertEquals(false, watch.retryDue(0))
        assertEquals(false, watch.retry(0))
        watch.failed(1_000, "error")
        assertEquals(false, watch.retryDue(3_999))
        assertEquals(true, watch.retryDue(4_000))
        watch.failed(2_000, "another")
        assertEquals("error", watch.offBecause)
        assertEquals(2_000, watch.nextTryInMs(2_000))
        watch.tryAtOnce()
        assertEquals(true, watch.retryDue(2_000))
        assertEquals(0, watch.nextTryInMs(2_000))
    }

    @Test
    fun `a frame after a try is the recovery, and the next failure rests 3 s again`() {
        val watch = VideoStallWatch()
        watch.failed(0, "error")
        watch.failEveryTry(10, 10_000)
        assertEquals(2, watch.tries)
        assertEquals(true, watch.retry(21_000))
        assertEquals(true, watch.trying)
        assertEquals(VideoStallAction.NONE, watch.next(21_010, true, 10, 100, true))
        assertEquals(VideoStallAction.RECOVERED, watch.next(22_500, true, 11, 101, true))
        assertEquals(3, watch.restartsBeforeRecovery)
        assertEquals(1_500, watch.recoveryMs)
        assertEquals(0, watch.tries)
        assertEquals(false, watch.trying)
        watch.failed(30_000, "error")
        assertEquals(3_000, watch.nextTryInMs(30_000))
    }

    @Test
    fun `a frame does not reset the count of tries in front, only the return to the front and the session end do`() {
        val watch = VideoStallWatch()
        watch.failed(0, "error")
        watch.failEveryTry(10, 10_000)
        assertEquals(2, watch.triesInFront)
        assertEquals(true, watch.retry(21_000))
        assertEquals(VideoStallAction.NONE, watch.next(21_010, true, 10, 100, true))
        assertEquals(VideoStallAction.RECOVERED, watch.next(22_500, true, 11, 101, true))
        // The picture came back: the tries since the last frame start anew, those in front do not.
        assertEquals(0, watch.tries)
        assertEquals(3, watch.triesInFront)
        watch.tryAtOnce()
        assertEquals(0, watch.triesInFront)
        watch.failed(30_000, "error")
        watch.retry(33_000)
        assertEquals(1, watch.triesInFront)
        watch.endSession()
        assertEquals(0, watch.triesInFront)
    }

    /**
     * The decoder fails at [failAtMs], the next try comes when due and brings one frame; the time
     * of that frame. Each call is one "fails, tried, a frame" round.
     */
    private fun VideoStallWatch.failThenFrame(failAtMs: Long, frames: Long): Long {
        failed(failAtMs, "error")
        val tryAtMs = failAtMs + nextTryInMs(failAtMs)
        assertEquals(true, retry(tryAtMs))
        assertEquals(VideoStallAction.NONE, next(tryAtMs + 10, true, frames, frames, true))
        assertEquals(VideoStallAction.RECOVERED, next(tryAtMs + 500, true, frames + 1, frames + 1, true))
        return tryAtMs + 500
    }

    @Test
    fun `after 20 tries in front a frame in between still leaves the rest at 5 minutes`() {
        // F5a: "Nach 20 Versuchen seit dem letzten Wechsel nach vorne ... kommt nur noch alle 5
        // Minuten einer ...; ein Bild dazwischen setzt diese Zahl nicht zurück".
        val watch = VideoStallWatch()
        var now = 0L
        repeat(20) { round -> now = watch.failThenFrame(now + 1_000, round * 10L) }
        assertEquals(20, watch.triesInFront)
        assertEquals(0, watch.tries)
        watch.failed(now + 1_000, "error")
        assertEquals(5.minutes.inWholeMilliseconds, watch.nextTryInMs(now + 1_000))
        // Only the return to the front ends it; the session's 20 restarts and tries keep 30 s.
        watch.tryAtOnce()
        now = watch.failThenFrame(now + 2_000, 1_000)
        watch.failed(now + 1_000, "error")
        assertEquals(30_000, watch.nextTryInMs(now + 1_000))
    }

    @Test
    fun `after 10 restarts and tries in the session a frame in between still leaves every rest at 30 s`() {
        // F5a: "Hat die Sitzung schon 10 Neustarts und Versuche gebraucht, ist jede Pause 30
        // Sekunden lang"; the first frame resets the next rest to 3 s only below that.
        val watch = VideoStallWatch()
        var now = 0L
        repeat(9) { round -> now = watch.failThenFrame(now + 1_000, round * 10L) }
        assertEquals(9, watch.sessionRestarts)
        // Below the limit a frame brings the rest back to 3 s.
        watch.failed(now + 1_000, "error")
        assertEquals(3_000, watch.nextTryInMs(now + 1_000))
        val tryAtMs = now + 1_000 + 3_000
        assertEquals(true, watch.retry(tryAtMs))
        assertEquals(VideoStallAction.NONE, watch.next(tryAtMs + 10, true, 100, 100, true))
        assertEquals(VideoStallAction.RECOVERED, watch.next(tryAtMs + 500, true, 101, 101, true))
        assertEquals(10, watch.sessionRestarts)
        assertEquals(0, watch.tries)
        // Ten in the session, with a frame after the last: the next rest is 30 s, not 3 s.
        watch.failed(tryAtMs + 1_000, "error")
        assertEquals(30_000, watch.nextTryInMs(tryAtMs + 1_000))
        // And it stays 30 s after the next frame as well, while under 20 tries in front.
        now = watch.failThenFrame(tryAtMs + 40_000, 200)
        assertEquals(11, watch.triesInFront)
        watch.failed(now + 1_000, "error")
        assertEquals(30_000, watch.nextTryInMs(now + 1_000))
    }

    @Test
    fun `a tried decoder that gives no frame for 10 s while video comes in rests again`() {
        val watch = VideoStallWatch()
        watch.run(0, 200_000, frames = { minOf(it, 10_000) / 66 })
        assertEquals(4, watch.sessionRestarts)
        assertEquals(true, watch.retry(200_000))
        assertEquals(null, watch.offBecause)
        assertEquals(5, watch.sessionRestarts)
        assertEquals(1, watch.tries)
        // No restart for a try: it rests again after 10 s, and the next try follows 6 s later.
        assertEquals(listOf(210_010L to VideoStallAction.GIVE_UP), watch.run(200_010, 215_000, frames = { 151 }))
        assertEquals("the decoder tried again gave no frame in 10 s", watch.offBecause)
        assertEquals(6_000, watch.nextTryInMs(210_010))
        // The next tried decoder gets 20 s for its first frame, a camera with rare key frames room.
        watch.retry(216_010)
        assertEquals(listOf(236_020L to VideoStallAction.GIVE_UP), watch.run(216_020, 240_000, frames = { 151 }))
        assertEquals("the decoder tried again gave no frame in 20 s", watch.offBecause)
        // Without video for it, a tried decoder only waits.
        watch.retry(250_000)
        assertEquals(emptyList(), watch.run(250_010, 330_000, frames = { 151 }, inputs = { 300 }, sourceReady = false))
    }

    @Test
    fun `a failure while the watch looks after a picture that stands still ends the restarts`() {
        val watch = VideoStallWatch()
        assertEquals(listOf(15_970L to VideoStallAction.RESTART_DECODER), watch.run(0, 20_000, frames = { minOf(it, 10_000) / 66 }))
        watch.failed(20_000, "error of the video decoder")
        assertEquals(emptyList(), watch.run(20_010, 22_990, frames = { 151 }))
        assertEquals(true, watch.retryDue(23_000))
    }

    @Test
    fun `a decoder that resumes for the picture surface is watched as any, not as a try`() {
        val watch = VideoStallWatch()
        watch.failed(0, "error")
        watch.resume()
        assertEquals(null, watch.offBecause)
        assertEquals(false, watch.trying)
        assertEquals(0, watch.tries)
        assertEquals(
            listOf(16_000L to VideoStallAction.RESTART_DECODER),
            watch.run(10_000, 20_000, frames = { 151 }),
        )
    }
}
