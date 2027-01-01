package io.github.sanieldous.napreceiver.core.watchdog

import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEffect.StartAlarm
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.AudioDecoded
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.AudioFormatDetected
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.DataReceived
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.PlaybackStarted
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.PlayerHeld
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.RenewalStarted
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.Start
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.Tick
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Issue #312 (decision of 23.12.2026): a player that holds sound and plays none is an outage for
 * every format, with grace period and alarm as for every outage; a camera that sends no sound in a
 * quiet room (F19a) while the player is healthy is none. Exact times at the shortest settings
 * (3 and 10 seconds) and the defaults (5 and 30 seconds).
 *
 * Before the fix the watchdog had no word of the player's state: an L16 camera whose data kept
 * arriving stayed CONNECTED for a minute without any sound (checked by a test on the old code).
 */
class StuckPlayerTest {

    /** A stream of one format, its clock in milliseconds, one tick per second as the service sends. */
    private class Stream(detectionS: Int, graceS: Int, private val continuous: Boolean) {
        val watchdog = Watchdog(WatchdogConfig(detectionTime = detectionS.seconds, gracePeriod = graceS.seconds))
        var nowMs = 1_000_000L
        val effects = mutableListOf<WatchdogEffect>()

        /** Since when the player holds sound it does not play, as the service tells it; null: it does not. */
        var heldSinceMs: Long? = null

        val state get() = watchdog.snapshot.state

        fun send(event: WatchdogEvent) {
            effects += watchdog.handle(event, nowMs)
        }

        /** One second: packets arrive, with or without decoded sound; then the tick, as in the service. */
        fun second(sound: Boolean, data: Boolean = true) {
            nowMs += 1000
            if (data) send(DataReceived)
            if (sound) send(AudioDecoded)
            send(PlayerHeld(heldSinceMs))
            send(Tick)
        }

        fun seconds(n: Int, sound: Boolean, data: Boolean = true) = repeat(n) { second(sound, data) }

        fun connect() {
            send(Start)
            send(PlaybackStarted)
            send(AudioFormatDetected(continuous))
            second(sound = true)
            check(state == WatchdogState.CONNECTED) { "expected CONNECTED but was $state" }
            seconds(10, sound = true)
            effects.clear()
        }

        /** The player begins to hold its sound now: the camera's sound packets keep arriving, but nothing reaches the speaker. */
        fun stuckNow(): Long {
            heldSinceMs = nowMs
            return nowMs
        }
    }

    @Test
    fun `a stuck player of L16 at 3 and 10 seconds is interrupted at the detection time and alarms after the grace period`() =
        stuckPlayer(detectionS = 3, graceS = 10, continuous = false)

    @Test
    fun `a stuck player of L16 at 5 and 30 seconds is interrupted at the detection time and alarms after the grace period`() =
        stuckPlayer(detectionS = 5, graceS = 30, continuous = false)

    private fun stuckPlayer(detectionS: Int, graceS: Int, continuous: Boolean) {
        val s = Stream(detectionS, graceS, continuous)
        s.connect()
        // The last sound reaches the speaker in the second the player begins to hold.
        s.second(sound = true)
        val stuckAt = s.stuckNow()
        s.seconds(detectionS - 1, sound = false)
        assertEquals(WatchdogState.CONNECTED, s.state, "one second before the detection time")
        s.second(sound = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state, "at the detection time")
        assertEquals(OutageCause.NO_AUDIO, s.watchdog.snapshot.cause)
        assertEquals(stuckAt, s.watchdog.snapshot.outageSinceMs, "the outage counts from the moment the player began to hold")
        assertEquals(stuckAt + detectionS * 1000L, s.watchdog.snapshot.interruptedSinceMs)
        assertTrue(s.effects.isEmpty())
        // Packets keep arriving all the time, the player holds on.
        s.seconds(graceS - 1, sound = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state, "one second before the end of the grace period")
        s.second(sound = false)
        assertEquals(WatchdogState.ALARM, s.state, "detection time and grace period after the player began to hold")
        assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_AUDIO, stuckAt)), s.effects)
    }

    @Test
    fun `a player that holds its sound shorter than the detection time is nothing`() {
        for ((detectionS, graceS) in listOf(3 to 10, 5 to 30)) {
            val s = Stream(detectionS, graceS, continuous = false)
            s.connect()
            repeat(20) {
                s.stuckNow()
                s.seconds(detectionS - 1, sound = false)
                // It plays again: sound reaches the speaker.
                s.heldSinceMs = null
                s.second(sound = true)
            }
            assertEquals(WatchdogState.CONNECTED, s.state, "$detectionS and $graceS")
            assertTrue(s.effects.isEmpty())
        }
    }

    @Test
    fun `a player that holds its sound but goes on playing it is nothing`() {
        // The sound packets arrive all the time a healthy stream plays: its sound counts.
        val s = Stream(3, 10, continuous = false)
        s.connect()
        s.stuckNow()
        s.seconds(600, sound = true)
        assertEquals(WatchdogState.CONNECTED, s.state)
        assertTrue(s.effects.isEmpty())
    }

    @Test
    fun `a quiet camera without sound packets and a healthy player stays connected for minutes`() {
        for ((detectionS, graceS) in listOf(3 to 10, 5 to 30)) {
            val s = Stream(detectionS, graceS, continuous = false)
            s.connect()
            // F19a: the camera sends its picture and no sound; the player has no sound in hand.
            s.seconds(30 * 60, sound = false)
            assertEquals(WatchdogState.CONNECTED, s.state, "$detectionS and $graceS")
            assertNull(s.watchdog.snapshot.cause)
            assertTrue(s.effects.isEmpty())
        }
    }

    @Test
    fun `the sound of a quiet camera that comes back after minutes is nothing either`() {
        val s = Stream(3, 10, continuous = false)
        s.connect()
        s.seconds(5 * 60, sound = false)
        // Sound packets again: the player plays them at once.
        s.stuckNow()
        s.second(sound = true)
        s.heldSinceMs = null
        s.seconds(60, sound = true)
        assertEquals(WatchdogState.CONNECTED, s.state)
        assertTrue(s.effects.isEmpty())
    }

    @Test
    fun `a player held since long before its last sound counts from that sound`() {
        // The packets arrived all along; the clock is the later of the two.
        val s = Stream(5, 30, continuous = false)
        s.connect()
        s.stuckNow()
        s.seconds(100, sound = true)
        val lastSound = s.nowMs
        s.seconds(4, sound = false)
        assertEquals(WatchdogState.CONNECTED, s.state)
        s.second(sound = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state)
        assertEquals(lastSound, s.watchdog.snapshot.outageSinceMs)
    }

    @Test
    fun `G711 and AAC come to the outage at the same moment as before, held or not`() {
        // The rule "no sound" of a format sent continuously comes first and alone: same time, same
        // cause, same beginning of the outage as without the player's word.
        for ((detectionS, graceS) in listOf(3 to 10, 5 to 30)) {
            for (held in listOf(false, true)) {
                val s = Stream(detectionS, graceS, continuous = true)
                s.connect()
                s.second(sound = true)
                val lastSound = s.nowMs
                if (held) s.stuckNow()
                s.seconds(detectionS - 1, sound = false)
                assertEquals(WatchdogState.CONNECTED, s.state)
                s.second(sound = false)
                assertEquals(WatchdogState.INTERRUPTED, s.state)
                assertEquals(OutageCause.NO_AUDIO, s.watchdog.snapshot.cause)
                assertEquals(lastSound, s.watchdog.snapshot.outageSinceMs)
                s.seconds(graceS, sound = false)
                assertEquals(WatchdogState.ALARM, s.state)
                assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_AUDIO, lastSound)), s.effects)
            }
        }
    }

    @Test
    fun `data alone does not bring a stuck player back, its sound does`() {
        val s = Stream(3, 10, continuous = false)
        s.connect()
        s.stuckNow()
        s.seconds(3, sound = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state)
        s.seconds(5, sound = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state, "packets of a player that holds them are no return")
        // A new session plays.
        s.heldSinceMs = null
        s.seconds(4, sound = true)
        assertEquals(WatchdogState.CONNECTED, s.state)
        assertTrue(s.effects.isEmpty())
    }

    @Test
    fun `no data still comes first, from the last packet`() {
        val s = Stream(5, 30, continuous = false)
        s.connect()
        s.second(sound = true)
        val lastPacket = s.nowMs
        s.stuckNow()
        s.seconds(5, sound = false, data = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state)
        assertEquals(OutageCause.NO_DATA, s.watchdog.snapshot.cause)
        assertEquals(lastPacket, s.watchdog.snapshot.outageSinceMs)
    }

    // Review of PR #364, S2: the boundaries of the rule.

    @Test
    fun `a hold during a renewal counts nothing, and the new connection gets a full detection window`() {
        val s = Stream(3, 10, continuous = false)
        s.connect()
        s.stuckNow()
        s.send(RenewalStarted)
        assertEquals(WatchdogState.CONNECTING, s.state)
        s.seconds(2, sound = false)
        assertEquals(WatchdogState.CONNECTING, s.state, "the hold is no outage of a connection under way")
        // The new session plays its first sound; the hold of the old one is still told.
        s.send(PlaybackStarted)
        s.second(sound = true)
        assertEquals(WatchdogState.CONNECTED, s.state)
        val connectedAt = s.nowMs
        s.seconds(2, sound = false)
        assertEquals(WatchdogState.CONNECTED, s.state, "one second before the detection time of the new connection")
        s.second(sound = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state)
        assertEquals(connectedAt, s.watchdog.snapshot.outageSinceMs, "from the later of the hold and the connection's sound")
    }

    @Test
    fun `a hold during an outage of no data changes neither its cause nor its beginning nor its alarm`() {
        val s = Stream(3, 10, continuous = false)
        s.connect()
        s.second(sound = true)
        val lastPacket = s.nowMs
        s.seconds(3, sound = false, data = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state)
        s.stuckNow()
        s.seconds(10, sound = false, data = false)
        assertEquals(WatchdogState.ALARM, s.state)
        assertEquals(OutageCause.NO_DATA, s.watchdog.snapshot.cause)
        assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_DATA, lastPacket)), s.effects)
        s.seconds(30, sound = false, data = false)
        assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_DATA, lastPacket)), s.effects, "the hold adds nothing in the alarm")
    }

    @Test
    fun `a hold that ends one tick before the detection time and begins again counts from its new beginning`() {
        val s = Stream(3, 10, continuous = false)
        s.connect()
        s.stuckNow()
        s.seconds(2, sound = false)
        // The packets stop for a tick (a quiet room), no sound in between.
        s.heldSinceMs = null
        s.second(sound = false)
        assertEquals(WatchdogState.CONNECTED, s.state)
        val again = s.stuckNow()
        s.seconds(2, sound = false)
        assertEquals(WatchdogState.CONNECTED, s.state, "one second before the detection time of the new hold")
        s.second(sound = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state)
        assertEquals(again, s.watchdog.snapshot.outageSinceMs)
    }

    @Test
    fun `the end of the hold after an outage by this rule is no return, sound is`() {
        val s = Stream(3, 10, continuous = false)
        s.connect()
        s.stuckNow()
        s.seconds(3, sound = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state)
        // The packets stop (the camera falls quiet) while the player still plays nothing.
        s.heldSinceMs = null
        s.seconds(5, sound = false)
        assertEquals(WatchdogState.INTERRUPTED, s.state, "no word of a hold is no sound")
        s.seconds(5, sound = false)
        assertEquals(WatchdogState.ALARM, s.state)
    }
}
