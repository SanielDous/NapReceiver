package io.github.sanieldous.napreceiver.core.alarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackProgressTest {

    @Test
    fun `a head that grows at every sample is advancing`() {
        val progress = TrackProgress()
        var head = 0
        for (now in 0L..5_000L step TrackProgress.SAMPLE_MS) {
            progress.sample(now, head)
            head += 12_000
        }
        assertTrue(progress.advancing(5_000))
        assertEquals(20 * 12_000L, progress.framesPlayed)
    }

    @Test
    fun `a track that never grew is not advancing, also right after its start`() {
        val progress = TrackProgress()
        assertFalse(progress.advancing(0))
        progress.sample(0, 0)
        assertFalse(progress.advancing(0))
        progress.sample(250, 0)
        progress.sample(500, 0)
        assertFalse(progress.advancing(500))
        assertEquals(0, progress.framesPlayed)
    }

    @Test
    fun `a head that stands still for about a second is missing`() {
        val progress = TrackProgress()
        progress.sample(0, 0)
        progress.sample(250, 12_000)
        // Stuck from here on.
        progress.sample(500, 12_000)
        progress.sample(750, 12_000)
        progress.sample(1_000, 12_000)
        assertTrue(progress.advancing(1_000), "within the second after the last growth")
        assertTrue(progress.advancing(1_250))
        progress.sample(1_500, 12_000)
        assertFalse(progress.advancing(1_500), "more than a second without growth")
        // It grows again: playing again at once.
        progress.sample(1_750, 13_000)
        assertTrue(progress.advancing(1_750))
    }

    @Test
    fun `the head wraps at 32 bits and goes on growing`() {
        val progress = TrackProgress()
        // 0xFFFF_FF00 as Android returns it: a negative Int.
        progress.sample(0, 0xFFFF_FF00.toInt())
        progress.sample(250, 0x0000_0100)
        assertTrue(progress.advancing(250))
        assertEquals(0x200L, progress.framesPlayed)
        progress.sample(500, 0x0000_0300)
        assertEquals(0x400L, progress.framesPlayed)
    }

    @Test
    fun `the head passing the sign bit of an Int is growth`() {
        val progress = TrackProgress()
        progress.sample(0, Int.MAX_VALUE - 10)
        progress.sample(250, Int.MIN_VALUE + 10)
        assertTrue(progress.advancing(250))
        assertEquals(21L, progress.framesPlayed)
    }

    @Test
    fun `a head that goes back is no growth`() {
        val progress = TrackProgress()
        progress.sample(0, 100_000)
        progress.sample(250, 0)
        assertFalse(progress.advancing(250))
        assertEquals(0, progress.framesPlayed)
        // From the new place on it counts again.
        progress.sample(500, 12_000)
        assertTrue(progress.advancing(500))
        assertEquals(12_000L, progress.framesPlayed)
    }

    /** A track of the own output as the alarm player sees it: a head that grows unless stuck. */
    private class FakeTrack {
        val progress = TrackProgress()
        var head = 0
        var stuck = false
        var stopped = false

        fun tick(nowMs: Long) {
            if (!stuck && !stopped) head += 12_000
            progress.sample(nowMs, head)
        }
    }

    @Test
    fun `a stuck track is replaced only once the new one is seen growing`() {
        val handover = ToneHandover(
            object : ToneHandover.Tones<FakeTrack> {
                override fun isPlaying(tone: FakeTrack) = !tone.stopped && tone.progress.advancing(now)
                override fun stop(tone: FakeTrack) {
                    tone.stopped = true
                }
                override fun playAgain(tone: FakeTrack) = Unit
            },
        )
        val old = FakeTrack()
        handover.begin(old)
        val check = AlarmToneCheck()
        check.started(playing = true, nowMs = 0)
        fun runUntil(untilMs: Long) {
            while (now < untilMs) {
                now += TrackProgress.SAMPLE_MS
                old.tick(now)
                (handover.candidate)?.tick(now)
                handover.current?.takeIf { it !== old }?.tick(now)
            }
        }
        runUntil(AlarmToneCheck.CONFIRM_MS)
        assertTrue(handover.settle().playing, "plays at the first check")
        old.stuck = true
        runUntil(AlarmToneCheck.CONFIRM_MS + AlarmToneCheck.INTERVAL_MS)
        val found = handover.settle()
        assertFalse(found.playing, "the stuck track counts as missing at the next check")
        val verdict = check.checked(found.playing, now)
        assertTrue(verdict.restart)
        val fresh = FakeTrack()
        handover.offer(fresh)
        assertFalse(old.stopped, "the stuck track stays until the new one is seen growing")
        runUntil(now + verdict.nextCheckMs)
        val settled = handover.settle()
        assertTrue(settled.handedOver && settled.playing)
        assertTrue(old.stopped)
        assertTrue(handover.current === fresh)
    }

    private var now = 0L

    @Test
    fun `the stall time can be chosen`() {
        val progress = TrackProgress(stallMs = 3_000)
        progress.sample(0, 0)
        progress.sample(250, 1)
        assertTrue(progress.advancing(3_250))
        assertFalse(progress.advancing(3_251))
    }
}
