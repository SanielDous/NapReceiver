package io.github.sanieldous.napreceiver.core.resume

import io.github.sanieldous.napreceiver.core.watchdog.WatchdogSnapshot
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Issue #316: a stop of the player that the playback thread does not carry out, and nothing else. */
class PlaybackWedgeTest {

    private var nowMs = 5_000_000L
    private val wedge = PlaybackWedge { nowMs }

    /** [ms] pass with the main thread ticking once a second, and once at the end of a rest. */
    private fun pass(ms: Long) {
        var left = ms
        while (left >= 1_000) {
            nowMs += 1_000
            left -= 1_000
            wedge.tick()
        }
        if (left > 0) {
            nowMs += left
            wedge.tick()
        }
    }

    @Test
    fun `nothing waits before the first stop`() {
        assertNull(wedge.waitingMs())
        pass(60_000)
        assertFalse(wedge.wedged())
    }

    @Test
    fun `a stop that is not carried out for 10 seconds is a wedge, not a moment before`() {
        wedge.stopOrdered()
        pass(9_999)
        assertEquals(9_999, wedge.waitingMs())
        assertFalse(wedge.wedged())
        pass(1)
        assertTrue(wedge.wedged())
        pass(60_000)
        assertTrue(wedge.wedged(), "it stays one")
    }

    @Test
    fun `a stop carried out is no wedge, however late it is looked at`() {
        val stop = wedge.stopOrdered()
        pass(5)
        wedge.stopDone(stop)
        pass(600_000)
        assertNull(wedge.waitingMs())
        assertFalse(wedge.wedged())
    }

    @Test
    fun `stops that follow each other count from the last moment the thread got past one`() {
        val first = wedge.stopOrdered()
        pass(4_000)
        wedge.stopOrdered()
        pass(4_000)
        assertEquals(8_000, wedge.waitingMs(), "counted from the first stop that still waits")
        // The message behind the first stop comes; the second waits on.
        wedge.stopDone(first)
        pass(9_999)
        assertFalse(wedge.wedged())
        pass(1)
        assertTrue(wedge.wedged())
    }

    @Test
    fun `an absent camera never looks like a wedge`() {
        // F16: attempt after attempt, each connect runs into its time limit (5 s) on the playback
        // thread; the stop of the next attempt is carried out at once each time.
        repeat(200) {
            val stop = wedge.stopOrdered()
            pass(2)
            wedge.stopDone(stop)
            wedge.connecting(true)
            pass(5_000)
            assertFalse(wedge.wedged())
            wedge.connecting(false)
            pass(8_000)
            assertFalse(wedge.wedged())
        }
    }

    @Test
    fun `a stop behind a long connect counts from the end of the connect`() {
        // A name looked up through a network whose DNS server does not answer: the connect of the
        // attempt before holds the playback thread for a minute, and the stop of the next one waits.
        wedge.connecting(true)
        pass(15_000)
        val stop = wedge.stopOrdered()
        pass(45_000)
        assertNull(wedge.waitingMs(), "nothing counts while the thread connects")
        assertFalse(wedge.wedged())
        wedge.connecting(false)
        pass(9_000)
        assertFalse(wedge.wedged())
        // Carried out right behind the connect, as on a healthy thread.
        wedge.stopDone(stop)
        pass(60_000)
        assertFalse(wedge.wedged())
    }

    @Test
    fun `a stop that still waits 10 seconds after a connect ended is a wedge`() {
        wedge.connecting(true)
        val stop = wedge.stopOrdered()
        pass(3_000)
        wedge.connecting(false)
        pass(9_999)
        assertFalse(wedge.wedged())
        pass(1)
        assertTrue(wedge.wedged())
        wedge.stopDone(stop)
        assertFalse(wedge.wedged())
    }

    @Test
    fun `sound after the stop proves the thread works`() {
        wedge.stopOrdered()
        pass(8_000)
        wedge.soundArrived()
        pass(9_000)
        assertFalse(wedge.wedged())
        pass(1_000)
        assertTrue(wedge.wedged(), "10 seconds after the last sound")
    }

    @Test
    fun `the process may end only after the alarm sounded and was acknowledged`() {
        fun may(state: WatchdogState, sounding: Boolean = false) =
            PlaybackWedge.mayEndProcess(WatchdogSnapshot(state = state, alarmSounding = sounding))
        assertTrue(may(WatchdogState.ALARM, sounding = false))
        assertFalse(may(WatchdogState.INTERRUPTED), "the grace period: the alarm must not wait for a restart")
        assertFalse(may(WatchdogState.ALARM, sounding = true), "the alarm that sounds is never cut off")
        assertFalse(may(WatchdogState.CONNECTING))
        assertFalse(may(WatchdogState.CONNECTED))
        assertFalse(may(WatchdogState.OFF))
    }

    /** Review of PR #367, S4: time in which the whole process stood still does not count. */
    @Test
    fun `a process that stood still is no wedge at its first tick afterwards`() {
        val stop = wedge.stopOrdered()
        pass(500)
        // Nothing of the process runs for a minute (a debugger, a stop of the process).
        nowMs += 60_000
        wedge.tick()
        assertTrue(wedge.waitingMs()!! >= PlaybackWedge.WEDGED_AFTER_MS)
        assertFalse(wedge.wedged(), "two ticks lived, not ten")
        // The playback thread runs again and carries the stop out before the main thread saw ten ticks.
        pass(3_000)
        wedge.stopDone(stop)
        pass(60_000)
        assertFalse(wedge.wedged())
    }

    @Test
    fun `after a standstill the wait needs ten lived ticks`() {
        wedge.stopOrdered()
        nowMs += 60_000
        repeat(PlaybackWedge.WEDGED_AFTER_TICKS - 1) {
            wedge.tick()
            assertFalse(wedge.wedged(), "tick ${it + 1}")
            nowMs += 1_000
        }
        wedge.tick()
        assertTrue(wedge.wedged())
    }

    @Test
    fun `a new beginning of the wait counts the ticks anew`() {
        wedge.stopOrdered()
        pass(9_000)
        // Sound arrives: the wait begins anew, with its ticks.
        wedge.soundArrived()
        nowMs += 20_000
        wedge.tick()
        assertFalse(wedge.wedged(), "one tick since the sound")
        pass(9_000)
        assertTrue(wedge.wedged())
    }

    /**
     * Review of PR #367, S3: the end of a connect is written before the connect is cleared. The
     * moment between the two writes cannot be reached from one thread; what can: at no point after
     * the end does the old end of a connect count.
     */
    @Test
    fun `the end of a connect is never read with the end of an earlier one`() {
        wedge.connecting(true)
        pass(2_000)
        wedge.connecting(false)
        wedge.stopOrdered()
        wedge.connecting(true)
        pass(30_000)
        assertNull(wedge.waitingMs(), "a connect runs")
        wedge.connecting(false)
        assertEquals(0, wedge.waitingMs(), "counted from this end, not from the earlier one 30 s ago")
        pass(9_999)
        assertFalse(wedge.wedged())
    }

    @Test
    fun `a stop behind a connect waits, but is no wedge`() {
        assertFalse(wedge.waits())
        assertNull(wedge.behindConnectMs())
        wedge.connecting(true)
        pass(3_000)
        val stop = wedge.stopOrdered()
        pass(25_000)
        assertTrue(wedge.waits())
        assertEquals(25_000, wedge.behindConnectMs())
        assertNull(wedge.waitingMs())
        assertFalse(wedge.wedged())
        wedge.connecting(false)
        assertNull(wedge.behindConnectMs())
        wedge.stopDone(stop)
        assertFalse(wedge.waits())
    }

    /** Review of PR #367, S1: while nothing is monitored the process ends only out of the user's sight. */
    @Test
    fun `while monitoring is off the process may end only once the app is left, with nothing typed and nothing sounding`() {
        assertTrue(PlaybackWedge.mayEndWhileOff(WatchdogState.OFF, sounding = false, startedActivities = 0, inputPageOpen = false))
        assertFalse(PlaybackWedge.mayEndWhileOff(WatchdogState.OFF, sounding = false, startedActivities = 1, inputPageOpen = false))
        assertFalse(PlaybackWedge.mayEndWhileOff(WatchdogState.OFF, sounding = false, startedActivities = 0, inputPageOpen = true))
        assertFalse(PlaybackWedge.mayEndWhileOff(WatchdogState.OFF, sounding = true, startedActivities = 0, inputPageOpen = false))
        for (state in WatchdogState.entries - WatchdogState.OFF) {
            assertFalse(PlaybackWedge.mayEndWhileOff(state, sounding = false, startedActivities = 0, inputPageOpen = false), "$state")
        }
    }
}
