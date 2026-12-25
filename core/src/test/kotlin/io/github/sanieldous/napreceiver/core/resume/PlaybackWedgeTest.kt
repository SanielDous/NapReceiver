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

    private fun pass(ms: Long) {
        nowMs += ms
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
}
