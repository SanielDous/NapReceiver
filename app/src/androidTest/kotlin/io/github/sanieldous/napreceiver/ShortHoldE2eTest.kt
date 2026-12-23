package io.github.sanieldous.napreceiver

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [ShortHoldSessions] in the two sessions every pull request runs: in the background with the
 * screen off, as in the soak, and in a session whose first sound packet carries a late timestamp,
 * the one that tells main from the fix of issue #290.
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
}
