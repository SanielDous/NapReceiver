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
     * format not sent continuously (F19a).
     */
    @Test
    fun shortHoldsInASessionWithoutAPictureAreNoOutage() {
        relay().video = false
        startConnected()
        settle()
        // The positive control: one hold that surely runs the sound dry, so that this session
        // reaches the wait the test is about. The player holds, of the sound that came, about what
        // it started with (F5: 250 ms, and what arrived meanwhile); a hold that runs it dry adds
        // its dry part for good (it does not catch up), so that the regular holds of 0.5 to 0.9 s
        // after the first dry ones ran nothing dry in run 51500460394, and only 2 of 6 waited,
        // 10 and 12 ms. So the controlling hold comes first, and is measured: what the player holds
        // just before it ([heldMs]; the controller's buffered duration reads 0 in this session)
        // and [CONTROL_DRY_MS] more, which stays under a second (N8, F19). The wait is about 10 ms
        // however long the dry part is (the audio renderer is ready again as soon as the next
        // packet is at hand); that it comes at all is the control.
        val heldMs = heldMs()
        Log.i(TAG, "held before the controlling hold: $heldMs ms")
        assertTrue(
            "the player holds $heldMs ms of sound after ${SETTLE_MS / 1_000} s of a session without a picture, " +
                "more than a hold under $CONTROL_MOST_MS ms can run dry by $CONTROL_DRY_MS ms",
            heldMs + CONTROL_DRY_MS <= CONTROL_MOST_MS,
        )
        val control = hold(0, maxOf(heldMs, 0L) + CONTROL_DRY_MS, "in a session without a picture, the controlling hold")
        assertNoOutage(listOf(control))
        assertTrue("the controlling hold made the player wait (a rebuffer): $control", control.waitsMs.isNotEmpty())
        assertNoOutage(holds("in a session without a picture", settled = true))
        assertFalse("no reconnect: ${DiagnosticLog.text()}", "reconnect attempt" in DiagnosticLog.text())
    }

    private companion object {
        /** The controlling hold runs the sound dry by this much at the least. */
        const val CONTROL_DRY_MS = 400L

        /** The longest controlling hold: under a second, as all holds of this class. */
        const val CONTROL_MOST_MS = 950L
    }
}
