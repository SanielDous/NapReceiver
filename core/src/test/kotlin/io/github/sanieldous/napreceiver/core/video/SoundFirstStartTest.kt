package io.github.sanieldous.napreceiver.core.video

import kotlin.test.Test
import kotlin.test.assertEquals

class SoundFirstStartTest {

    /** Asks every 10 ms from [fromMs] while [asks] says so; the first answer that is not WAIT, with its time. */
    private fun SoundFirstStart.firstStart(
        fromMs: Long,
        toMs: Long,
        buffered: (Long) -> Boolean = { false },
        rebuffering: Boolean = false,
        asks: (Long) -> Boolean = { true },
    ): Pair<Long, StartAnswer>? {
        var now = fromMs
        while (now <= toMs) {
            if (asks(now)) {
                val answer = next(now, buffered(now), rebuffering)
                if (answer != StartAnswer.WAIT) return now to answer
            }
            now += 10
        }
        return null
    }

    @Test
    fun `the player's own yes is taken at once`() {
        val rule = SoundFirstStart()
        assertEquals(0L to StartAnswer.BUFFERED, rule.firstStart(0, 1_000, buffered = { true }))
    }

    @Test
    fun `without the picture's buffer the session starts 250 ms after the first question`() {
        val rule = SoundFirstStart()
        assertEquals(1_250L to StartAnswer.WITHOUT_THE_PICTURE, rule.firstStart(1_000, 5_000))
    }

    @Test
    fun `the picture's buffer that comes first wins`() {
        val rule = SoundFirstStart()
        assertEquals(1_100L to StartAnswer.BUFFERED, rule.firstStart(1_000, 5_000, buffered = { it >= 1_100 }))
    }

    @Test
    fun `a renderer that was not ready in between begins the run anew`() {
        val rule = SoundFirstStart()
        // Asked from 0 to 200 ms, not from 210 to 400 ms (the audio ran dry), then again.
        val answer = rule.firstStart(0, 5_000, asks = { it <= 200 || it > 400 })
        assertEquals(660L to StartAnswer.WITHOUT_THE_PICTURE, answer)
    }

    @Test
    fun `a short pause of the questions keeps the run`() {
        val rule = SoundFirstStart()
        // Media3 asked a little late once (a slow work cycle of 60 ms): no new run.
        val answer = rule.firstStart(0, 5_000, asks = { it !in 110..160 })
        assertEquals(250L to StartAnswer.WITHOUT_THE_PICTURE, answer)
    }

    @Test
    fun `a wait after the session played keeps the player's own rule`() {
        val rule = SoundFirstStart()
        assertEquals(null, rule.firstStart(0, 5_000, rebuffering = true))
        assertEquals(30L to StartAnswer.BUFFERED, rule.firstStart(0, 5_000, buffered = { it >= 30 }, rebuffering = true))
    }

    @Test
    fun `a new session begins a new run`() {
        val rule = SoundFirstStart()
        assertEquals(null, rule.firstStart(0, 200))
        rule.reset()
        assertEquals(460L to StartAnswer.WITHOUT_THE_PICTURE, rule.firstStart(210, 1_000))
    }

    @Test
    fun `after a start the next question begins a new run`() {
        val rule = SoundFirstStart()
        assertEquals(250L to StartAnswer.WITHOUT_THE_PICTURE, rule.firstStart(0, 1_000))
        assertEquals(510L to StartAnswer.WITHOUT_THE_PICTURE, rule.firstStart(260, 1_000))
    }

    @Test
    fun `questions exactly 100 ms apart keep the run, 101 ms apart never start`() {
        val keeps = SoundFirstStart()
        assertEquals(StartAnswer.WAIT, keeps.next(0, buffered = false, rebuffering = false))
        assertEquals(StartAnswer.WAIT, keeps.next(100, buffered = false, rebuffering = false))
        assertEquals(StartAnswer.WAIT, keeps.next(200, buffered = false, rebuffering = false))
        assertEquals(StartAnswer.WITHOUT_THE_PICTURE, keeps.next(300, buffered = false, rebuffering = false))

        val breaks = SoundFirstStart()
        var now = 0L
        repeat(50) {
            assertEquals(StartAnswer.WAIT, breaks.next(now, buffered = false, rebuffering = false))
            now += 101
        }
    }

    @Test
    fun `a rebuffering question inside a run ends it`() {
        val rule = SoundFirstStart()
        assertEquals(null, rule.firstStart(0, 200))
        assertEquals(StartAnswer.WAIT, rule.next(210, buffered = false, rebuffering = true))
        // The run begins anew at 220 ms: no start at 250 ms, but 250 ms later.
        assertEquals(470L to StartAnswer.WITHOUT_THE_PICTURE, rule.firstStart(220, 1_000))
    }

    @Test
    fun `any wait that is no rebuffer starts by the rule, also long after the first start`() {
        val rule = SoundFirstStart()
        assertEquals(250L to StartAnswer.WITHOUT_THE_PICTURE, rule.firstStart(0, 1_000))
        val hour = 3_600_000L
        assertEquals(hour + 250 to StartAnswer.WITHOUT_THE_PICTURE, rule.firstStart(hour, hour + 1_000))
    }

    @Test
    fun `another longest wait is kept`() {
        val rule = SoundFirstStart(longestWaitMs = 500)
        assertEquals(500L to StartAnswer.WITHOUT_THE_PICTURE, rule.firstStart(0, 1_000))
    }
}
