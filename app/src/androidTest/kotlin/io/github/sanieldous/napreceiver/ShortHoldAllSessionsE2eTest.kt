package io.github.sanieldous.napreceiver

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [ShortHoldSessions] in the two sessions that only the big run asks, beside those of
 * [ShortHoldE2eTest]: on the screen, and in a session begun in the background after a short
 * outage. Both passed before the fix of issue #290 as well. e2e/shard-args.sh leaves this class out
 * of the pull request shards.
 */
@RunWith(AndroidJUnit4::class)
class ShortHoldAllSessionsE2eTest : ShortHoldSessions() {

    /** On the screen, with the picture: short holds are no outage. */
    @Test
    fun shortHoldsOnTheScreenAreNoOutage() {
        startConnected()
        assertNoOutage(holds("on the screen"))
    }

    /** A session that began in the background, after a short outage with the camera away. */
    @Test
    fun shortHoldsInASessionBegunInTheBackgroundAreNoOutage() {
        startConnected()
        toTheBackground()
        relay().cut()
        waitUntil("the outage is seen", DETECTION_MS + SLOW_MARGIN_MS) { MonitorMode.state == WatchdogState.INTERRUPTED }
        relay().pass()
        waitUntil("back in a session of the background", RECONNECT_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertNoOutage(holds("in a session begun in the background"))
    }
}
