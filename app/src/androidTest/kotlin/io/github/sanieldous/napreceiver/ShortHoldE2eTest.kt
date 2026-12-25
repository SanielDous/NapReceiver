package io.github.sanieldous.napreceiver

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [ShortHoldSessions] in the three sessions every pull request runs: in the background with the
 * screen off, as in the soak; in a session whose first sound packet carries a late timestamp, the
 * one that tells main from the fix of issue #290; and in a session without a picture, which
 * guards issue #280 together with #290.
 */
@RunWith(AndroidJUnit4::class)
class ShortHoldE2eTest : ShortHoldSessions() {

    /** In the background with the screen off, as in the soak: the session went there from the front. */
    @Test
    fun shortHoldsInTheBackgroundAreNoOutage() {
        startConnected()
        toTheBackground()
        assertNoOutage(holds("in the background"))
    }

    /**
     * The session of the soak: the camera answered but its RTP was dropped for a while (the soak's
     * "no sound" round), so the first sound packet of the session that brought the sound back
     * carried a timestamp some seconds after the `rtptime` its PLAY answer announced (`RTP-Info`),
     * in the background with the screen off. Media3's video reader counts from its own first
     * packet, so the picture's times lag the sound's by those seconds (issue #290).
     */
    @Test
    fun shortHoldsInASessionWhoseMediaBeganLateAreNoOutage() {
        startConnected()
        toTheBackground()
        relay().media = false
        waitUntil("the outage is seen", DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        val opened = relay().openedConnections.get()
        waitUntil("a new session opens while the camera sends nothing", RECONNECT_MS) { relay().openedConnections.get() > opened }
        SystemClock.sleep(LATE_MEDIA_MS)
        relay().media = true
        waitUntil("back with the sound", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertNoOutage(holds("in a session whose first sound came with a late timestamp"))
    }

    /**
     * Issue #280 with issue #290 (review of PR #304, finding 1): a camera that offers a picture and
     * sends none plays its sound without it, and its picture track buffers nothing for ever. A hold
     * after it played is a wait Media3 counts as a rebuffer, which keeps Media3's own rule; with a
     * reserve of 0 after a rebuffer the sound comes back. With the 500 ms of before #290 that wait
     * never ended (Media3 counts the buffer as the minimum over the tracks, and the picture's is
     * empty): connected without sound for G.711 until the watchdog's "no sound", for good for a
     * format not sent continuously (F19a). The rebuffer comes where a sound output that runs dry
     * makes the player wait, as on the images of API 35 and 36; on that of API 33 the player often
     * stays ready (see the control below), and the test shows there only that the holds are no outage.
     */
    @Test
    fun shortHoldsInASessionWithoutAPictureAreNoOutage() {
        relay().video = false
        startConnected()
        settle()
        // The positive control: one hold that surely runs the sound output dry, so that this
        // session reaches what the test is about. The player holds, of the sound that came, about
        // what it started with (F5: 250 ms, and what arrived meanwhile); a hold that runs it dry
        // adds its dry part for good (it does not catch up), so that the regular holds of 0.5 to
        // 0.9 s after the first dry ones ran nothing dry in run 51500460394. So the controlling hold
        // comes first, and is measured: what the player holds just before it ([heldMs]; the
        // controller's buffered duration reads 0 in this session) and [CONTROL_DRY_MS] more. What
        // one hears of it is its dry part, 400 ms, under the second of N8; what the watchdog sees
        // is its whole length, which [CONTROL_MOST_MS] keeps a second below the detection time
        // (F19). The hold is not bounded by what the player held at the start (review of PR #304,
        // round 3): a cap of 0.95 s would turn red on an image that reports the position late,
        // where the measure reads more than the player holds. Should the player hold so much that
        // even a hold under [CONTROL_MOST_MS] cannot run it dry, that is the lag of N3, and the
        // message says so.
        // Asserted is the app's own line that the sound output ran dry during that hold (Media3's
        // underrun, in the detailed log the settings switch on). A wait of the player is not proof:
        // on the API 33 image the output ran dry in that hold and the player stayed ready, no wait
        // (big run 51523643807, 2 of 3 repeats), while API 35 and 36 waited about 10 ms each time.
        // The waits stay in the hold's line.
        val heldMs = heldMs()
        Log.i(TAG, "held before the controlling hold: $heldMs ms")
        // N3 (review of PR #304, round 4): after the settling, a session that started 250 ms ahead
        // holds about that; more than [HELD_MOST_MS], the bound of the lag right after a start,
        // is a lag finding. The measure reads the player's position; on an image that reports the
        // position late (the argument positionReportedLate, set for the images listed in
        // e2e/README.md, "The emulator's audio path", issue #348) it reads the sound waiting before
        // the level tap and adds the size of the audio track's buffer after it ([LiveLag], #309),
        // so the checks apply on every image. The track holds at most its size, so there the figure
        // counts no less than the lag read from the position counts on the other images, and the
        // hold runs the output dry by [CONTROL_DRY_MS] as it does there; by at most that and the
        // track's size, if the track were empty. That is the test's own limit on its stimulus, the
        // camera's stall (N8 covers interruptions when a stream starts or changes, not a stall the
        // test makes), not something the app must meet: the test keeps its dry part under a second.
        if (LiveLag.reportedLate()) {
            val trackMs = LiveLag(relay()).use { it.trackBufferMs() }
            Log.i(TAG, "the audio track's buffer: $trackMs ms")
            assertTrue(
                "the test's own limit on its stimulus: the audio track's buffer is $trackMs ms, so a hold sized to run the " +
                    "output dry by $CONTROL_DRY_MS ms could run it dry by up to ${trackMs + CONTROL_DRY_MS} ms on this image, " +
                    "more than the test allows itself ($TEST_DRY_MOST_MS ms); not an app requirement, and \"ran dry\" stays " +
                    "the assertion",
                trackMs + CONTROL_DRY_MS < TEST_DRY_MOST_MS,
            )
        }
        assertTrue(
            "the player holds $heldMs ms of sound after ${SETTLE_MS / 1_000} s of a session without a picture, more than " +
                "$HELD_MOST_MS ms: a finding on the lag of N3, not on the holds",
            heldMs <= HELD_MOST_MS,
        )
        assertTrue(
            "the player holds $heldMs ms of sound after ${SETTLE_MS / 1_000} s of a session without a picture, " +
                "more than a hold under $CONTROL_MOST_MS ms can run dry by $CONTROL_DRY_MS ms: a finding on the lag of N3, " +
                "not on the holds",
            heldMs + CONTROL_DRY_MS <= CONTROL_MOST_MS,
        )
        val dryBefore = lastDryLine()
        val control = hold(0, minOf(maxOf(heldMs, 0L) + CONTROL_DRY_MS, CONTROL_MOST_MS), "in a session without a picture, the controlling hold")
        val dry = lastDryLine()
        Log.i(TAG, "the controlling hold: ${dry.takeIf { it != dryBefore } ?: "the sound output did not run dry"}")
        assertNoOutage(listOf(control))
        assertTrue(
            "the sound output ran dry during the controlling hold: $control\n${DiagnosticLog.text()}",
            dry != null && dry != dryBefore,
        )
        assertNoOutage(holds("in a session without a picture", settled = true))
        assertFalse("no reconnect: ${DiagnosticLog.text()}", "reconnect attempt" in DiagnosticLog.text())
    }

    /** The newest "ran dry" line: the log keeps its details in a ring, so the line, not a count. */
    private fun lastDryLine(): String? = DiagnosticLog.text().lines().lastOrNull { "sound output ran dry" in it }

    private companion object {
        /** The most the player may hold after the settling: the bound of the lag right after a start (N3). */
        const val HELD_MOST_MS = 1_000L

        /** The controlling hold runs the sound dry by this much at the least. */
        const val CONTROL_DRY_MS = 400L

        /**
         * The longest controlling hold: a second below the detection time of 3 s ([DETECTION_MS]),
         * so that no outage is due. [heldMs] is asserted on every image: on one that reports the
         * position late (the argument positionReportedLate) it is the sound before the level tap
         * and the size of the audio track's buffer after it (#309, issue #348), which counts no less
         * than the lag read from the position on the other images, so the hold runs the output dry
         * there too.
         */
        const val CONTROL_MOST_MS = 2_000L

        /**
         * The test's own limit on its stimulus: the dry part of the controlling hold stays under a
         * second, as the other holds of this test do (the camera's stall; not an app requirement).
         */
        const val TEST_DRY_MOST_MS = 1_000L
    }
}
