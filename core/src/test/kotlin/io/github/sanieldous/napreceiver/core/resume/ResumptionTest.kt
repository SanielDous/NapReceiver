package io.github.sanieldous.napreceiver.core.resume

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResumptionTest {

    private val minute = 60_000L

    /** One heartbeat interval plus the slack of one tick: how late the death may have been. */
    private val late = 6_000L

    /** A run started an hour before its last sign of life, so it lived long. */
    private val run = RunRecord(running = true, bootCount = 7, heartbeatMs = 1_000_000, startedMs = 1_000_000 - 60 * minute)

    @Test
    fun `a run silent longer than an update takes had ended before the update`() {
        assertEquals(2 * minute, ResumePolicy.UPDATE_TAKES_AT_MOST.inWholeMilliseconds)
        assertFalse(ResumePolicy.endedBeforeUpdate(run, 1_000_000 + 30_000))
        assertFalse(ResumePolicy.endedBeforeUpdate(run, 1_000_000 + 2 * minute))
        assertTrue(ResumePolicy.endedBeforeUpdate(run, 1_000_000 + 2 * minute + 1))
        assertTrue(ResumePolicy.endedBeforeUpdate(run, 1_000_000 + 180 * minute))
    }

    @Test
    fun `nothing resumes when monitoring was not running`() {
        assertEquals(ResumeDecision.NotRunning, ResumePolicy.decide(run.copy(running = false), 7, 1_010_000))
    }

    @Test
    fun `a death in this start of the phone resumes, with the gap since the latest possible moment of death`() {
        assertEquals(ResumeDecision.Resume(1_000_000 + late, 40_000 - late, 1, 0), ResumePolicy.decide(run, 7, 1_040_000))
    }

    @Test
    fun `a gap shorter than the heartbeat interval counts as none`() {
        assertEquals(ResumeDecision.Resume(1_003_000, 0, 1, 0), ResumePolicy.decide(run, 7, 1_003_000))
    }

    @Test
    fun `a noted crash after the last sign of life tells the moment of death`() {
        assertEquals(ResumeDecision.Resume(1_002_000, 38_000, 1, 1), ResumePolicy.decide(run, 7, 1_040_000, crashAtMs = 1_002_000))
    }

    @Test
    fun `a noted crash from before the run or from the future is not believed`() {
        val expected = ResumeDecision.Resume(1_000_000 + late, 40_000 - late, 1, 0)
        assertEquals(expected, ResumePolicy.decide(run, 7, 1_040_000, crashAtMs = 999_000))
        assertEquals(expected, ResumePolicy.decide(run, 7, 1_040_000, crashAtMs = 1_050_000))
    }

    @Test
    fun `a record of an earlier start of the phone is left to the notice after a restart`() {
        // Another boot count.
        assertEquals(ResumeDecision.OtherBoot, ResumePolicy.decide(run, 8, 2_000_000))
        // Without a boot count, the clock since the start of the phone went backwards.
        assertEquals(ResumeDecision.OtherBoot, ResumePolicy.decide(run.copy(bootCount = null), null, 500_000))
        assertEquals(ResumeDecision.OtherBoot, ResumePolicy.decide(run, null, 500_000))
    }

    @Test
    fun `without a boot count the clock alone decides`() {
        assertTrue(ResumePolicy.sameBoot(run.copy(bootCount = null), 7, 1_100_000))
        assertTrue(ResumePolicy.sameBoot(run, null, 1_100_000))
    }

    @Test
    fun `a marker without run data counts as one from another start of the phone`() {
        val flagOnly = RunRecord(running = true)
        assertFalse(ResumePolicy.sameBoot(flagOnly, 7, 1_000))
        assertEquals(ResumeDecision.OtherBoot, ResumePolicy.decide(flagOnly, 7, 1_000))
        assertFalse(ResumePolicy.endedUnexpectedly(flagOnly, 7, 1_000))
    }

    @Test
    fun `the app finds monitoring ended unexpectedly only for a run of this start of the phone`() {
        assertTrue(ResumePolicy.endedUnexpectedly(run, 7, 1_100_000))
        assertFalse(ResumePolicy.endedUnexpectedly(run, 8, 1_100_000))
        assertFalse(ResumePolicy.endedUnexpectedly(run.copy(running = false), 7, 1_100_000))
    }

    /** Follows a run through deaths: each resumed run lives [lived] ms, Android waits [wait] ms. */
    private fun deaths(count: Int, lived: Long, wait: Long, crash: Boolean): List<ResumeDecision> {
        var record = run.copy(startedMs = 0, heartbeatMs = lived)
        val decisions = mutableListOf<ResumeDecision>()
        repeat(count) {
            val now = record.heartbeatMs + wait
            val decision = ResumePolicy.decide(record, 7, now, crashAtMs = if (crash) record.heartbeatMs + 1 else null)
            decisions += decision
            if (decision is ResumeDecision.Resume) {
                record = record.copy(
                    startedMs = now,
                    heartbeatMs = now + lived,
                    deathsInRow = decision.deathsInRow,
                    crashesInRow = decision.crashesInRow,
                )
            }
        }
        return decisions
    }

    @Test
    fun `the third crash in a row soon after each start gives up, however long Android waited in between`() {
        // After two crashes within two minutes Android waits half an hour and more.
        val decisions = deaths(3, lived = 20_000, wait = 30 * minute, crash = true)
        assertTrue(decisions[0] is ResumeDecision.Resume)
        assertTrue(decisions[1] is ResumeDecision.Resume)
        assertEquals(ResumeDecision.GiveUp(decisions[2].let { (it as ResumeDecision.GiveUp).outageSinceMs }, 30 * minute - 1, 3, 3), decisions[2])
    }

    @Test
    fun `quick deaths without a crash give up only after six`() {
        val decisions = deaths(6, lived = 20_000, wait = 4_000, crash = false)
        assertTrue(decisions.take(5).all { it is ResumeDecision.Resume })
        assertTrue(decisions[5] is ResumeDecision.GiveUp)
        assertEquals(6, (decisions[5] as ResumeDecision.GiveUp).deathsInRow)
        assertEquals(0, (decisions[5] as ResumeDecision.GiveUp).crashesInRow)
    }

    @Test
    fun `a resumed run that lived long starts the count again`() {
        val crashes = deaths(10, lived = 10 * minute, wait = 30 * minute, crash = true)
        assertTrue(crashes.all { it is ResumeDecision.Resume })
        assertTrue(crashes.all { (it as ResumeDecision.Resume).crashesInRow == 1 && it.deathsInRow == 1 })
    }

    @Test
    fun `a run that lived long between quick crashes breaks the row`() {
        val record = run.copy(startedMs = 1_000_000 - 20_000, deathsInRow = 2, crashesInRow = 2)
        val quick = ResumePolicy.decide(record, 7, 1_010_000, crashAtMs = 1_000_500)
        assertTrue(quick is ResumeDecision.GiveUp)
        val long = ResumePolicy.decide(record.copy(startedMs = 1_000_000 - 4 * minute), 7, 1_010_000, crashAtMs = 1_000_500)
        assertEquals(ResumeDecision.Resume(1_000_500, 9_500, 1, 1), long)
    }

    @Test
    fun `a crash while resuming, before the first sign of life, still counts towards the loop`() {
        // The run that died had lived long: the first death starts the row.
        var record = run
        var now = 1_010_000L
        val decisions = mutableListOf<ResumeDecision>()
        repeat(3) {
            // The crash comes between the decision and the start of monitoring: no sign of life
            // follows, only the counts written right after the decision.
            val decision = ResumePolicy.decide(record, 7, now, crashAtMs = now - 1_000)
            decisions += decision
            val counted = when (decision) {
                is ResumeDecision.Resume -> decision.deathsInRow to decision.crashesInRow
                is ResumeDecision.GiveUp -> decision.deathsInRow to decision.crashesInRow
                else -> error("unexpected $decision")
            }
            record = record.counted(counted.first, counted.second, now)
            now += 30 * minute
        }
        assertEquals(listOf(1, 2), decisions.take(2).map { (it as ResumeDecision.Resume).crashesInRow })
        assertTrue(decisions[2] is ResumeDecision.GiveUp)
        // The first crash tells the moment of death; the later ones came while nothing listened,
        // so the gap goes on from the last sign of life (plus the latest possible moment).
        assertEquals(1_000, (decisions[0] as ResumeDecision.Resume).gapMs)
        assertEquals(1_010_000 + 30 * minute - 1_006_000, (decisions[1] as ResumeDecision.Resume).gapMs)
        assertEquals(1_010_000 + 60 * minute - 1_006_000, (decisions[2] as ResumeDecision.GiveUp).gapMs)
        // The last sign of life stays that of the run that last listened.
        assertEquals(run.heartbeatMs, record.heartbeatMs)
    }

    @Test
    fun `a run that lived exactly three minutes is not a quick death`() {
        val record = run.copy(startedMs = 1_000_000 - 3 * minute, deathsInRow = 2, crashesInRow = 2)
        assertEquals(ResumeDecision.Resume(1_000_500, 9_500, 1, 1), ResumePolicy.decide(record, 7, 1_010_000, crashAtMs = 1_000_500))
        val justShort = record.copy(startedMs = 1_000_000 - 3 * minute + 1)
        assertTrue(ResumePolicy.decide(justShort, 7, 1_010_000, crashAtMs = 1_000_500) is ResumeDecision.GiveUp)
    }

    @Test
    fun `a crash noted exactly at the last sign of life counts`() {
        assertEquals(ResumeDecision.Resume(1_000_000, 10_000, 1, 1), ResumePolicy.decide(run, 7, 1_010_000, crashAtMs = 1_000_000))
    }

    @Test
    fun `an update resumes with the gap since the latest possible moment and is no death`() {
        assertEquals(ResumeDecision.Resume(1_000_000 + late, 40_000 - late, 0, 0), ResumePolicy.decide(run, 7, 1_040_000, afterUpdate = true))
    }

    @Test
    fun `an update does not take a noted crash for its cause`() {
        val decision = ResumePolicy.decide(run, 7, 1_040_000, crashAtMs = 1_002_000, afterUpdate = true)
        assertEquals(ResumeDecision.Resume(1_000_000 + late, 40_000 - late, 0, 0), decision)
    }

    @Test
    fun `an update after quick deaths keeps their count, without adding to it`() {
        // Two crashes in a row soon after each start; a third would give up.
        val record = run.copy(startedMs = 1_000_000 - 20_000, deathsInRow = 2, crashesInRow = 2)
        assertEquals(ResumeDecision.Resume(1_000_000 + late, 10_000 - late, 2, 2), ResumePolicy.decide(record, 7, 1_010_000, afterUpdate = true))
        // A run that lived long before the update starts the count again.
        assertEquals(
            ResumeDecision.Resume(1_000_000 + late, 10_000 - late, 0, 0),
            ResumePolicy.decide(record.copy(startedMs = 1_000_000 - 4 * minute), 7, 1_010_000, afterUpdate = true),
        )
    }

    @Test
    fun `an update of a run that was not running or belongs to another start of the phone resumes nothing`() {
        assertEquals(ResumeDecision.NotRunning, ResumePolicy.decide(run.copy(running = false), 7, 1_040_000, afterUpdate = true))
        assertEquals(ResumeDecision.OtherBoot, ResumePolicy.decide(run, 8, 1_040_000, afterUpdate = true))
    }

    @Test
    fun `the gap is said in seconds up to two minutes and in minutes after that`() {
        assertEquals(GapLength(1, inMinutes = false), GapLength.of(0))
        assertEquals(GapLength(40, inMinutes = false), GapLength.of(40_400))
        assertEquals(GapLength(119, inMinutes = false), GapLength.of(119_000))
        assertEquals(GapLength(2, inMinutes = true), GapLength.of(120_000))
        assertEquals(GapLength(3, inMinutes = true), GapLength.of(150_000))
        assertEquals(GapLength(60, inMinutes = true), GapLength.of(60 * minute))
    }

    @Test
    fun `a crash line holds the class and the first frame of the app, never the message`() {
        val error = IllegalStateException("rtsp://user:secret@192.0.2.10/stream")
        error.stackTrace = arrayOf(
            StackTraceElement("android.os.Handler", "dispatchMessage", "Handler.java", 100),
            StackTraceElement("io.github.sanieldous.napreceiver.playback.MonitorService", "connect", "MonitorService.kt", 1450),
        )
        val line = CrashLine.of(error, "io.github.sanieldous.napreceiver")
        assertEquals("IllegalStateException at playback.MonitorService.connect:1450", line)
        assertFalse("secret" in line)
    }

    @Test
    fun `a crash line finds the frame of the app in a cause`() {
        val cause = RuntimeException("password=secret")
        cause.stackTrace = arrayOf(StackTraceElement("io.github.sanieldous.napreceiver.data.CameraStore", "get", "CameraStore.kt", 40))
        val error = IllegalArgumentException("wrapped", cause)
        error.stackTrace = arrayOf(StackTraceElement("java.lang.Thread", "run", "Thread.java", 1))
        assertEquals("IllegalArgumentException at data.CameraStore.get:40", CrashLine.of(error, "io.github.sanieldous.napreceiver"))
    }

    @Test
    fun `a crash line of the release build can be told apart from a class of the same short name`() {
        // As R8 leaves it with -keeppackagenames (app/proguard-rules.pro).
        val error = IllegalStateException()
        error.stackTrace = arrayOf(StackTraceElement("io.github.sanieldous.napreceiver.playback.a", "b", "SourceFile", 455))
        assertEquals("IllegalStateException at playback.a.b:455", CrashLine.of(error, "io.github.sanieldous.napreceiver"))
    }

    @Test
    fun `the log names each decision by a fixed word`() {
        // The release build renames the classes, so the words are written out; here they must agree.
        listOf(
            ResumeDecision.NotRunning,
            ResumeDecision.OtherBoot,
            ResumeDecision.Resume(0, 0, 0, 0),
            ResumeDecision.GiveUp(0, 0, 0, 0),
        ).forEach { assertEquals(it.javaClass.simpleName, it.logName) }
    }

    @Test
    fun `a crash without a frame of the app is the class alone`() {
        val error = OutOfMemoryError("big")
        error.stackTrace = arrayOf(StackTraceElement("java.lang.Thread", "run", "Thread.java", 1))
        assertEquals("OutOfMemoryError", CrashLine.of(error, "io.github.sanieldous.napreceiver"))
    }
}
