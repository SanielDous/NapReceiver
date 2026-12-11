package io.github.sanieldous.napreceiver.core.resume

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResumptionTest {

    private val minute = 60_000L
    private val run = RunRecord(running = true, bootCount = 7, heartbeatMs = 1_000_000)

    @Test
    fun `nothing resumes when monitoring was not running`() {
        assertEquals(ResumeDecision.NotRunning, ResumePolicy.decide(run.copy(running = false), 7, 1_010_000))
    }

    @Test
    fun `a death in this start of the phone resumes, with the gap since the last sign of life`() {
        assertEquals(ResumeDecision.Resume(1_000_000, 40_000), ResumePolicy.decide(run, 7, 1_040_000))
    }

    @Test
    fun `a noted crash after the last sign of life tells the moment of death`() {
        assertEquals(ResumeDecision.Resume(1_009_000, 31_000), ResumePolicy.decide(run, 7, 1_040_000, crashAtMs = 1_009_000))
    }

    @Test
    fun `a noted crash from before the run or from the future is not believed`() {
        assertEquals(ResumeDecision.Resume(1_000_000, 40_000), ResumePolicy.decide(run, 7, 1_040_000, crashAtMs = 999_000))
        assertEquals(ResumeDecision.Resume(1_000_000, 40_000), ResumePolicy.decide(run, 7, 1_040_000, crashAtMs = 1_050_000))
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

    @Test
    fun `the third death within the window gives up`() {
        val now = 1_000_000L + 5 * minute
        val once = run.copy(resumesMs = listOf(now - 4 * minute))
        assertEquals(ResumeDecision.Resume(1_000_000, 5 * minute), ResumePolicy.decide(once, 7, now))
        val twice = once.copy(resumesMs = listOf(now - 4 * minute, now - 1 * minute))
        assertEquals(ResumeDecision.GiveUp(1_000_000, 5 * minute, 3), ResumePolicy.decide(twice, 7, now))
    }

    @Test
    fun `deaths that lie further back than the window do not count`() {
        val now = 100 * minute
        val old = run.copy(heartbeatMs = now - minute, resumesMs = listOf(now - 30 * minute, now - 11 * minute))
        assertEquals(ResumeDecision.Resume(now - minute, minute), ResumePolicy.decide(old, 7, now))
        assertEquals(emptyList(), ResumePolicy.recentResumes(old, now))
        val edge = old.copy(resumesMs = listOf(now - ResumePolicy.DEATH_WINDOW.inWholeMilliseconds, now - minute))
        assertEquals(listOf(now - minute), ResumePolicy.recentResumes(edge, now))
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
        assertEquals("IllegalStateException at MonitorService.connect:1450", line)
        assertFalse("secret" in line)
    }

    @Test
    fun `a crash line finds the frame of the app in a cause`() {
        val cause = RuntimeException("password=secret")
        cause.stackTrace = arrayOf(StackTraceElement("io.github.sanieldous.napreceiver.data.CameraStore", "get", "CameraStore.kt", 40))
        val error = IllegalArgumentException("wrapped", cause)
        error.stackTrace = arrayOf(StackTraceElement("java.lang.Thread", "run", "Thread.java", 1))
        assertEquals("IllegalArgumentException at CameraStore.get:40", CrashLine.of(error, "io.github.sanieldous.napreceiver"))
    }

    @Test
    fun `a crash without a frame of the app is the class alone`() {
        val error = OutOfMemoryError("big")
        error.stackTrace = arrayOf(StackTraceElement("java.lang.Thread", "run", "Thread.java", 1))
        assertEquals("OutOfMemoryError", CrashLine.of(error, "io.github.sanieldous.napreceiver"))
    }
}
