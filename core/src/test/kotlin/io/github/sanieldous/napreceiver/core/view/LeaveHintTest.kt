package io.github.sanieldous.napreceiver.core.view

import io.github.sanieldous.napreceiver.core.audio.Hearing
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class LeaveHintTest {

    private fun leaving(
        changingConfiguration: Boolean = false,
        openedByApp: Boolean = false,
        screenOn: Boolean = true,
        locked: Boolean = false,
        state: WatchdogState = WatchdogState.CONNECTED,
        connectedOnce: Boolean = true,
        hearing: Hearing = Hearing.HEARD,
        alarm: Boolean = false,
        inCall: Boolean = false,
        stopping: Boolean = false,
        nowMs: Long = 1_000_000,
        lastShownMs: Long? = null,
    ) = LeaveHint.whenLeaving(
        changingConfiguration, openedByApp, screenOn, locked, state, connectedOnce, hearing, alarm, inCall, stopping, nowMs, lastShownMs,
    )

    @Test
    fun `F9a connected and heard says that the sound keeps playing`() {
        assertEquals(LeaveHint.SOUND_PLAYS, leaving())
    }

    @Test
    fun `a connection the user does not hear never says that the sound plays`() {
        assertEquals(LeaveHint.MUTED, leaving(hearing = Hearing.MUTED))
        assertEquals(LeaveHint.VOLUME_ZERO, leaving(hearing = Hearing.VOLUME_ZERO))
        for (hearing in Hearing.entries.filter { it != Hearing.HEARD }) {
            for (state in WatchdogState.entries) {
                for (inCall in listOf(false, true)) {
                    val hint = leaving(state = state, hearing = hearing, inCall = inCall)
                    assertNotEquals(LeaveHint.SOUND_PLAYS, hint, "$state, $hearing, call $inCall")
                }
            }
        }
    }

    @Test
    fun `connecting and interrupted say only that monitoring continues`() {
        for (hearing in listOf(Hearing.HEARD, Hearing.MUTED, Hearing.VOLUME_ZERO)) {
            assertEquals(LeaveHint.MONITORING_CONTINUES, leaving(state = WatchdogState.CONNECTING, hearing = hearing))
            assertEquals(LeaveHint.MONITORING_CONTINUES, leaving(state = WatchdogState.INTERRUPTED, hearing = hearing))
        }
    }

    @Test
    fun `nothing while monitoring is off, being stopped, in an alarm or during a call`() {
        assertNull(leaving(state = WatchdogState.OFF))
        assertNull(leaving(state = WatchdogState.ALARM))
        assertNull(leaving(stopping = true))
        assertNull(leaving(state = WatchdogState.INTERRUPTED, stopping = true))
        // An alarm of a connection that came back is still sounding, or a test alarm sounds.
        assertNull(leaving(alarm = true))
        for (hearing in Hearing.entries) assertNull(leaving(hearing = hearing, inCall = true), "call, $hearing")
        assertNull(leaving(hearing = Hearing.PAUSED_FOR_CALL))
        assertNull(leaving(hearing = Hearing.QUIETER_FOR_CALL))
        assertNull(leaving(hearing = Hearing.SOUND_ON_DURING_CALL))
    }

    @Test
    fun `F22a nothing during a start that never connected, whatever the state says`() {
        for (state in WatchdogState.entries) {
            for (hearing in Hearing.entries) {
                assertNull(leaving(state = state, connectedOnce = false, hearing = hearing), "$state, $hearing")
            }
        }
        // Once it worked, an outage says that monitoring continues; so does a resumed run (F41).
        assertEquals(LeaveHint.MONITORING_CONTINUES, leaving(state = WatchdogState.INTERRUPTED, connectedOnce = true))
        assertEquals(LeaveHint.MONITORING_CONTINUES, leaving(state = WatchdogState.CONNECTING, connectedOnce = true))
    }

    @Test
    fun `nothing where nobody left the app or nobody would see it`() {
        assertNull(leaving(changingConfiguration = true))
        assertNull(leaving(openedByApp = true))
        assertNull(leaving(screenOn = false))
        assertNull(leaving(locked = true))
    }

    @Test
    fun `not again within a minute of the last hint`() {
        val shown = 500_000L
        assertNull(leaving(nowMs = shown, lastShownMs = shown))
        assertNull(leaving(nowMs = shown + LeaveHint.MIN_GAP_MS - 1, lastShownMs = shown))
        assertEquals(LeaveHint.SOUND_PLAYS, leaving(nowMs = shown + LeaveHint.MIN_GAP_MS, lastShownMs = shown))
        // Also a hint with other words waits: the minute is between any two.
        assertNull(leaving(hearing = Hearing.MUTED, nowMs = shown + 1_000, lastShownMs = shown))
        assertEquals(60_000L, LeaveHint.MIN_GAP_MS)
    }
}
