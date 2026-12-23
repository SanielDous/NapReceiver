package io.github.sanieldous.napreceiver

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** The count of the player's waits that the picture and video tests compare. */
@RunWith(AndroidJUnit4::class)
class PlayerWaitsTest {

    /** The log of run 49714567030: one wait, and the line of the data rate right after it. */
    @Test
    fun theLineOfTheDataRateIsNoWait() {
        val log = """
            04:16:39.305 Monitor: playback state 2
            04:16:41.162 Monitor: playback state 3
            04:16:44.297 Monitor: video decoder switched off
            04:16:44.302 Monitor: playback state 2
            04:16:44.312 Monitor: receiving 473 kbit/s, playback state 2
        """.trimIndent()

        assertEquals(2, playerWaits(log))
    }

    @Test
    fun otherStatesAreNoWait() {
        val log = """
            04:16:39.290 Monitor: playback state 1
            04:16:41.162 Monitor: playback state 3
            04:16:45.000 Monitor: playback state 4
        """.trimIndent()

        assertEquals(0, playerWaits(log))
    }

    /** The wait of run 51256130928, one that never ended, and a wait across midnight. */
    @Test
    fun eachWaitLastsUntilTheNextState() {
        val log = """
            05:41:26.204 Monitor: audio renderer not ready
            05:41:26.206 Monitor: playback state 2
            05:41:26.206 Monitor: at the wait: 2321 ms buffered
            05:41:26.214 Monitor: playback state 3
            05:41:26.670 Monitor: receiving 507 kbit/s, playback state 3
            23:59:59.900 Monitor: playback state 2
            23:59:59.950 Monitor: receiving 507 kbit/s, playback state 2
            00:00:00.400 Monitor: playback state 3
            00:00:01.000 Monitor: playback state 2
        """.trimIndent()

        assertEquals(listOf(8L, 500L, Long.MAX_VALUE), playerWaitsMs(log))
        assertEquals(3, playerWaits(log))
    }

    /**
     * Run 51259227184: the audio renderer was not ready before the one wait (an audio device that
     * stalled), the video never. A second wait with both named, and one after both were ready.
     */
    @Test
    fun eachWaitNamesTheRenderersNotReadyBeforeIt() {
        val log = """
            06:14:28.353 Monitor: first video frame on the screen
            06:14:28.354 Monitor: audio renderer not ready
            06:14:28.354 Monitor: playback state 2
            06:14:28.357 Monitor: audio renderer ready
            06:14:28.357 Monitor: playback state 3
            06:14:30.000 Monitor: video renderer not ready
            06:14:30.001 Monitor: audio renderer not ready
            06:14:30.002 Monitor: playback state 2
            06:14:30.010 Monitor: receiving 473 kbit/s, playback state 2
            06:14:30.100 Monitor: video renderer ready
            06:14:30.100 Monitor: audio renderer ready
            06:14:30.101 Monitor: playback state 3
            06:14:31.000 Monitor: playback state 2
        """.trimIndent()

        assertEquals(listOf(setOf("audio"), setOf("video", "audio"), emptySet<String>()), waitRenderers(log))
        assertEquals(3, playerWaits(log))
        assertEquals(1, videoNotReadyReports(log))
    }

    /** The renderer's own line about a frame not at hand is no report of Media3's. */
    @Test
    fun onlyMediasReportOfTheVideoRendererCounts() {
        val log = """
            06:14:28.389 Monitor: video not ready (no frame at hand), the sound plays on
            06:14:28.400 Monitor: audio renderer not ready
        """.trimIndent()

        assertEquals(0, videoNotReadyReports(log))
    }

    @After
    fun tearDown() {
        DiagnosticLog.clear()
        DiagnosticLog.verbose = false
    }

    /**
     * The one wait [WaitSpan.assertVideoNeverHeldTheSound] lets pass: a short one with the audio
     * renderer named. Its report may come just before the span's marker and still counts.
     */
    @Test
    fun aShortWaitOfTheAudioRendererPasses() {
        startLog()
        detail("audio renderer not ready")
        val span = WaitSpan.begin()
        detail("playback state 2")
        detail("audio renderer ready")
        detail("playback state 3")

        span.assertVideoNeverHeldTheSound("an audio stall")
        assertEquals(listOf(setOf("audio")), span.renderersBeforeWaits())
    }

    /** A wait without any renderer named, such as a seek or a new preparation, fails however short. */
    @Test
    fun aShortWaitWithNoRendererNamedFails() {
        startLog()
        val span = WaitSpan.begin()
        detail("playback state 2")
        detail("playback state 3")

        assertThrows(AssertionError::class.java) { span.assertVideoNeverHeldTheSound("a wait of nobody's") }
    }

    /** A wait with the video named fails, also with the audio named beside it. */
    @Test
    fun aShortWaitWithTheVideoNamedFails() {
        startLog()
        val span = WaitSpan.begin()
        detail("audio renderer not ready")
        detail("video renderer not ready")
        detail("playback state 2")
        detail("playback state 3")

        assertThrows(AssertionError::class.java) { span.assertVideoNeverHeldTheSound("a wait for the video") }
    }

    /** Waits before the span's marker are not the span's, and their renderers are not either. */
    @Test
    fun theWaitsBeforeTheMarkerAreLeftOut() {
        startLog()
        detail("video renderer not ready")
        detail("playback state 2")
        detail("video renderer ready")
        detail("playback state 3")
        val span = WaitSpan.begin()

        span.assertVideoNeverHeldTheSound("no wait in the span")
        assertEquals(emptyList<Set<String>>(), span.renderersBeforeWaits())
    }

    private fun startLog() {
        DiagnosticLog.verbose = true
        DiagnosticLog.clear()
    }

    private fun detail(line: String) = DiagnosticLog.add("Monitor", line, detail = true)
}
