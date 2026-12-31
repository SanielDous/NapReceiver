package io.github.sanieldous.napreceiver

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The arithmetic of [SoakFiles] on made-up samples; runs with the soak and needs no camera. */
@RunWith(AndroidJUnit4::class)
class SoakFilesTest {

    /** Two hours as measured: five samples after each round, 170 files, 230 right after an alarm. */
    private fun samples(leaked: (round: Int, sample: Int) -> Int = { _, _ -> 0 }): List<SoakFiles.Count> =
        (1..ROUNDS).flatMap { round ->
            (0 until SAMPLES).map { sample ->
                val awake = if (sample == 0 && (round - 1) % SIZE in ALARMS) AWAKE else 0
                val more = leaked(round, sample)
                SoakFiles.Count(round, open = QUIET + awake + more, withoutGraphics = OTHERS + more)
            }
        }

    private fun problems(counts: List<SoakFiles.Count>, bounds: SoakFiles.Bounds = SoakFiles.SCREEN_OFF) =
        SoakFiles.problems(SoakFiles.cycles(counts, ROUNDS, SIZE), bounds)

    private fun alarmsUntil(round: Int) = (1..round).count { (it - 1) % SIZE in ALARMS }

    @Test
    fun aSoakThatLeavesNothingPasses() {
        assertEquals(emptyList<String>(), problems(samples()))
        assertEquals(emptyList<String>(), problems(samples(), SoakFiles.SMALL_WINDOW))
    }

    @Test
    fun oneFileLeftByEachAlarmBreaksTheLowest() {
        val found = problems(samples { round, _ -> alarmsUntil(round) })
        assertTrue("$found", found.size == 1 && "lowest per cycle" in found.single())
    }

    @Test
    fun fortyFilesOpenedLateBreakTheHighestAlone() {
        // From round 16 on, in the second half of the last cycle; what closes at the end of
        // monitoring is not seen by the check after it either.
        val found = problems(samples { round, _ -> if (round >= LATE) BURST else 0 })
        assertTrue("$found", found.size == 1 && "(highest per cycle" in found.single())
    }

    @Test
    fun filesThatAreNoGraphicsBreakTheirOwnBoundInTheSmallWindow() {
        val found = problems(samples { round, _ -> alarmsUntil(round) }, SoakFiles.SMALL_WINDOW)
        assertTrue("$found", found.size == 1 && "without graphics" in found.single())
    }

    @Test
    fun fewerThanTwoCyclesAreNotJudged() {
        val cycles = SoakFiles.cycles(samples { round, _ -> round * BURST }, rounds = SIZE + 1, size = SIZE)
        assertEquals(1, cycles.size)
        assertEquals(emptyList<String>(), SoakFiles.problems(cycles, SoakFiles.SCREEN_OFF))
    }

    private companion object {
        const val ROUNDS = 21
        const val SIZE = 6
        const val SAMPLES = 5
        const val QUIET = 170
        const val OTHERS = 125
        const val AWAKE = 60
        const val BURST = 40
        const val LATE = 16

        /** The rounds of a cycle that raise the alarm, counted from 0, as in the script of the soak. */
        val ALARMS = setOf(2, 4, 5)
    }
}
