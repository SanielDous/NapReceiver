package io.github.sanieldous.napreceiver.core.alarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ToneHandoverTest {

    /** A tone as the phone has it: whether it sounds, and what its player says about that. */
    private class Tone(val name: String, var sounds: Boolean, var reads: Boolean = sounds) {
        var stopped = false
        var playedAgain = 0
    }

    private val tones = object : ToneHandover.Tones<Tone> {
        override fun isPlaying(tone: Tone) = tone.reads
        override fun stop(tone: Tone) {
            tone.stopped = true
            tone.sounds = false
            tone.reads = false
        }
        override fun playAgain(tone: Tone) {
            tone.playedAgain++
        }
    }

    /** Is any tone of the alarm sounding now? */
    private fun heard(vararg all: Tone) = all.any { it.sounds && !it.stopped }

    @Test
    fun aFalseReadingAndANewToneThatDoesNotStartLeaveNoSilence() {
        val handover = ToneHandover(tones)
        // The tone sounds, but its player says it does not (a maker's player, a remote player).
        val old = Tone("old", sounds = true, reads = false)
        handover.begin(old)
        assertFalse(handover.settle().playing)

        // The check starts a new tone; the object exists, but it stays silent.
        val fresh = Tone("fresh", sounds = false)
        handover.offer(fresh)
        assertFalse(old.stopped, "the old tone is left alone while the new one starts")
        assertTrue(heard(old, fresh))

        // A moment later: the new one does not play, so it goes, and the old one stays.
        val settled = handover.settle()
        assertTrue(fresh.stopped)
        assertFalse(old.stopped)
        assertSame(old, handover.current)
        assertFalse(settled.handedOver)
        assertEquals(1, old.playedAgain)
        assertTrue(heard(old, fresh), "at no moment is the alarm silent")
    }

    @Test
    fun aNewToneThatPlaysTakesOverAndOnlyThenTheOldOneStops() {
        val handover = ToneHandover(tones)
        val old = Tone("old", sounds = false)
        handover.begin(old)
        assertFalse(handover.settle().playing)

        val fresh = Tone("fresh", sounds = true)
        handover.offer(fresh)
        assertFalse(old.stopped)
        assertSame(old, handover.current)

        val settled = handover.settle()
        assertTrue(settled.playing)
        assertTrue(settled.handedOver)
        assertSame(fresh, handover.current)
        assertTrue(old.stopped)
        assertFalse(fresh.stopped)
    }

    @Test
    fun withoutANewToneTheOldOneIsAskedToPlayAgain() {
        val handover = ToneHandover(tones)
        val old = Tone("old", sounds = false)
        handover.begin(old)
        handover.offer(null)
        assertEquals(1, old.playedAgain)
        assertSame(old, handover.current)
        assertNull(handover.candidate)
    }

    @Test
    fun anAlarmThatStartedWithoutAToneTakesTheFirstOneThatComes() {
        val handover = ToneHandover(tones)
        handover.begin(null)
        assertFalse(handover.settle().playing)
        val fresh = Tone("fresh", sounds = true)
        handover.offer(fresh)
        assertSame(fresh, handover.current)
        assertTrue(handover.settle().playing)
    }

    @Test
    fun aPlayingToneIsLeftAlone() {
        val handover = ToneHandover(tones)
        val tone = Tone("tone", sounds = true)
        handover.begin(tone)
        repeat(5) { assertTrue(handover.settle().playing) }
        assertFalse(tone.stopped)
        assertEquals(0, tone.playedAgain)
    }

    @Test
    fun theEndOfTheAlarmStopsTheToneAndACandidate() {
        val handover = ToneHandover(tones)
        val old = Tone("old", sounds = true, reads = false)
        val fresh = Tone("fresh", sounds = true)
        handover.begin(old)
        handover.offer(fresh)
        handover.stopAll()
        assertTrue(old.stopped)
        assertTrue(fresh.stopped)
        assertNull(handover.current)
        assertNull(handover.candidate)
        assertFalse(heard(old, fresh))
        assertFalse(handover.settle().playing)
    }
}
