package io.github.sanieldous.napreceiver.core.watchdog

import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEffect.ReportStartFailure
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEffect.ShowOutageNotice
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEffect.StartAlarm
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEffect.StopAlarmSound
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.AlarmAcknowledged
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.AttemptStarted
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.AttemptUnanswered
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.AudioDecoded
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.AudioFormatDetected
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.DataReceived
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.KeepaliveTimeout
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.ModeSwitchStarted
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.NetworkLost
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.PlayerError
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.PlaybackStarted
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.RenewalStarted
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.Resume
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.Start
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.Stop
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.StreamRejected
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.Tick
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.VpnBlocksHomeNetwork
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class WatchdogTest {

    /**
     * Drives a watchdog with a fake clock. Times are seconds for readability. With [playsAtOnce]
     * the player plays every new attempt from its beginning (issue #179), so that sound counts as
     * soon as it arrives; the tests of issue #179 tell the beginning themselves.
     */
    private class Harness(config: WatchdogConfig = WatchdogConfig(), val playsAtOnce: Boolean = true) {
        val watchdog = Watchdog(config)
        var nowMs = 1_000_000L
        val effects = mutableListOf<WatchdogEffect>()

        val state get() = watchdog.snapshot.state

        fun send(event: WatchdogEvent): List<WatchdogEffect> {
            val result = watchdog.handle(event, nowMs).toMutableList()
            if (playsAtOnce && event.beginsAttempt) result += watchdog.handle(PlaybackStarted, nowMs)
            effects += result
            return result
        }

        /** Lets time pass with one tick per second and no data. */
        fun silence(seconds: Int) = repeat(seconds) {
            nowMs += 1000
            send(Tick)
        }

        /** Lets time pass with a healthy G.711 stream. */
        fun healthy(seconds: Int) = repeat(seconds) {
            nowMs += 1000
            send(DataReceived)
            send(AudioDecoded)
            send(Tick)
        }

        /** Lets time pass with data on the wire but no decoded audio. */
        fun dataOnly(seconds: Int) = repeat(seconds) {
            nowMs += 1000
            send(DataReceived)
            send(Tick)
        }

        fun connectG711() {
            send(Start)
            send(AudioFormatDetected(continuous = true))
            healthy(1)
            check(state == WatchdogState.CONNECTED)
            effects.clear()
        }

        fun driveIntoAlarm() {
            connectG711()
            silence(5 + 30)
            check(state == WatchdogState.ALARM) { "expected ALARM but was $state" }
        }
    }

    @Test
    fun `starts off and ignores everything until started`() {
        val h = Harness()
        h.send(DataReceived)
        h.send(PlayerError)
        h.silence(600)
        assertEquals(WatchdogState.OFF, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `start leads to connecting and audio to connected`() {
        val h = Harness()
        h.send(Start)
        assertEquals(WatchdogState.CONNECTING, h.state)
        h.send(AudioFormatDetected(continuous = true))
        h.send(AudioDecoded)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `healthy stream stays connected for hours without effects`() {
        val h = Harness()
        h.connectG711()
        h.healthy(4 * 60 * 60)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `F19 no data for the detection time interrupts`() {
        val h = Harness()
        h.connectG711()
        h.silence(4)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.silence(1)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause)
    }

    @Test
    fun `F19 continuous format with data but without audio interrupts`() {
        val h = Harness()
        h.connectG711()
        h.dataOnly(5)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
    }

    /**
     * Decision of 23.12.2026, issue #301: the link stops, and the player goes on playing the sound it
     * holds. The outage counts from the last packet that arrived, not from that sound, and it began
     * with that packet. Before, decoded sound set the data clock too and put the outage off by the
     * length of the player's buffer (5.0 s after the link with a detection time of 3 s, PR #298).
     */
    @Test
    fun `F19 the outage counts from the last packet, not from the sound the player still holds`() {
        val h = Harness()
        h.connectG711()
        h.healthy(10)
        val lastPacketAtMs = h.nowMs
        // The player plays what it holds, more than the detection time of it.
        repeat(4) {
            h.nowMs += 1000
            h.send(AudioDecoded)
            h.send(Tick)
        }
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.nowMs += 1000
        h.send(AudioDecoded)
        h.send(Tick)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause)
        assertEquals(lastPacketAtMs, h.watchdog.snapshot.outageSinceMs)
        assertEquals(lastPacketAtMs + 5_000, h.watchdog.snapshot.interruptedSinceMs)
        // Grace period and alarm count from the detection, as for every outage.
        repeat(29) {
            h.nowMs += 1000
            h.send(Tick)
        }
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.silence(1)
        assertEquals(WatchdogState.ALARM, h.state)
        assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_DATA, lastPacketAtMs)), h.effects)
    }

    /** Issue #301, the same for a format that is not sent continuously (F19a): its sound never kept it either. */
    @Test
    fun `F19a the outage counts from the last packet also for a format not sent continuously`() {
        val h = Harness()
        h.send(Start)
        h.send(AudioFormatDetected(continuous = false))
        h.healthy(10)
        assertEquals(WatchdogState.CONNECTED, h.state)
        repeat(4) {
            h.nowMs += 1000
            h.send(AudioDecoded)
            h.send(Tick)
        }
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.nowMs += 1000
        h.send(AudioDecoded)
        h.send(Tick)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause)
    }

    /**
     * Issue #301, the rule beside it: data arrives, but no sound. It keeps its own clock, from the
     * last sound, and says so; the outage began with that sound.
     */
    @Test
    fun `F19 data without sound keeps its own clock from the last sound`() {
        val h = Harness()
        h.connectG711()
        h.healthy(10)
        val lastSoundAtMs = h.nowMs
        h.dataOnly(4)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.dataOnly(1)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        assertEquals(lastSoundAtMs, h.watchdog.snapshot.outageSinceMs)
    }

    /**
     * Review of PR #302: the sound the player still holds once the outage was seen brings nothing
     * back. Before, it began a return, the stream counted as connected for a moment, "no data"
     * came again and the grace period started anew: the alarm at 21 s instead of 13 s with 11 s
     * held (3 s / 10 s). Now "Unterbrochen" comes the detection time after the last packet and
     * the alarm the grace period after that, exactly, whatever the player holds.
     */
    @Test
    fun `F22b sound held after the last packet is no return, the alarm comes at detection and grace`() {
        for ((detection, grace) in listOf(3 to 10, 5 to 30)) {
            for (held in listOf(0, 3, 7, 11)) {
                val h = Harness(WatchdogConfig(detectionTime = detection.seconds, gracePeriod = grace.seconds))
                h.connectG711()
                h.healthy(10)
                val lastPacketAtMs = h.nowMs
                val states = mutableListOf<Pair<Long, WatchdogState>>()
                repeat(detection + grace + 20) { i ->
                    h.nowMs += 1000
                    if (i < held) h.send(AudioDecoded)
                    val before = h.state
                    h.send(Tick)
                    if (h.state != before) states += (h.nowMs - lastPacketAtMs) to h.state
                }
                val case = "detection $detection s, grace $grace s, $held s held: $states"
                assertEquals(
                    listOf(detection * 1000L to WatchdogState.INTERRUPTED, (detection + grace) * 1000L to WatchdogState.ALARM),
                    states,
                    case,
                )
                assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_DATA, lastPacketAtMs)), h.effects, case)
                assertEquals(lastPacketAtMs + detection * 1000L, h.watchdog.snapshot.interruptedSinceMs, case)
            }
        }
    }

    /**
     * Review of PR #302, round 2: one stray packet a second after the break does not let the held
     * sound bring the stream back; after data in one tick only, a return needs data younger than
     * the longest healthy gap (2 s) at each of its signs. The outage keeps its start (the last packet before the break) and its grace period,
     * counted from when it was seen: a packet during an outage resets neither (F22b, "Einzelne
     * Pakete setzen die Schonfrist nicht zurück"). So the alarm comes at detection + grace after
     * the last packet before the break.
     */
    @Test
    fun `F22b a stray packet after the break lets held sound bring nothing back`() {
        for ((detection, grace) in listOf(3 to 10, 5 to 30)) {
            val h = Harness(WatchdogConfig(detectionTime = detection.seconds, gracePeriod = grace.seconds))
            h.connectG711()
            h.healthy(10)
            val lastPacketAtMs = h.nowMs
            val states = mutableListOf<Pair<Long, WatchdogState>>()
            repeat(detection + grace + 20) { i ->
                h.nowMs += 1000
                if (i < 11) h.send(AudioDecoded)
                // The stray packet, a second after the outage was seen.
                if (i + 1 == detection + 1) h.send(DataReceived)
                val before = h.state
                h.send(Tick)
                if (h.state != before) states += (h.nowMs - lastPacketAtMs) to h.state
            }
            val case = "detection $detection s, grace $grace s: $states, ${h.effects}"
            assertEquals(
                listOf(detection * 1000L to WatchdogState.INTERRUPTED, (detection + grace) * 1000L to WatchdogState.ALARM),
                states,
                case,
            )
            // The cause may have become "the camera sends no sound" (D4: the stray packet is an
            // answer, and no sound came for the detection time after the held sound ended).
            val alarm = h.effects.single() as StartAlarm
            assertEquals(lastPacketAtMs, alarm.outageSinceMs, case)
        }
    }

    /** What [runPattern] saw: the changes of state, in ms after the last packet before the stop, and the effects. */
    private data class PatternRun(val states: List<Pair<Long, WatchdogState>>, val effects: List<WatchdogEffect>, val interruptedSinceMs: Long?, val lastPacketAtMs: Long)

    /**
     * A connected G.711 stream, then [ticks] ticks [tickMs] apart in the order of the service
     * (data, sound, tick): data where [dataAt] says, sound where [soundAt] says (tick 1 is the
     * first after the last packet). The device's ticks are a second plus their own run time apart,
     * the unit tests' exactly a second: round 3 of the review of PR #302 runs both.
     */
    private fun runPattern(
        detection: Int,
        grace: Int,
        tickMs: Long,
        ticks: Int,
        dataAt: (Int) -> Boolean,
        soundAt: (Int) -> Boolean,
    ): PatternRun {
        val h = Harness(WatchdogConfig(detectionTime = detection.seconds, gracePeriod = grace.seconds))
        h.connectG711()
        h.healthy(10)
        val lastPacketAtMs = h.nowMs
        val states = mutableListOf<Pair<Long, WatchdogState>>()
        for (i in 1..ticks) {
            h.nowMs = lastPacketAtMs + i * tickMs
            val before = h.state
            if (dataAt(i)) h.send(DataReceived)
            if (soundAt(i)) h.send(AudioDecoded)
            h.send(Tick)
            if (h.state != before) states += (h.nowMs - lastPacketAtMs) to h.state
        }
        return PatternRun(states, h.effects.toList(), h.watchdog.snapshot.interruptedSinceMs?.minus(lastPacketAtMs), lastPacketAtMs)
    }

    /**
     * Round 3 of the review of PR #302: the link stops, the player holds 60 s of sound, and a stray
     * packet comes every 4 or every 5 ticks (gaps longer than the detection time of 3 s: the link
     * is down by the rule for a connected stream). Before the comparisons were strict, the exact
     * grid of the unit tests let the stream come back every 8 s with the grace period anew (every
     * 4 ticks) or held the alarm until the held sound ended (every 5 ticks), while ticks of 1002 ms
     * alarmed in time. Now both grids alike: never connected, the grace period never starts anew,
     * one alarm, the grace period after the outage, held by a return under way by at most the
     * stabilisation time and the longest healthy gap (3 + 2 s) and a tick.
     */
    @Test
    fun `F22b stray packets every 4 or 5 ticks with held sound alarm on time on both grids`() {
        for (tickMs in listOf(1000L, 1002L)) {
            for (every in listOf(4, 5)) {
                val run = runPattern(3, 10, tickMs, 70, dataAt = { it % every == 0 }, soundAt = { it <= 60 })
                val case = "tick $tickMs ms, a packet every $every ticks: $run"
                assertEquals(2, run.states.size, case)
                val (interruptedAt, interrupted) = run.states[0]
                val (alarmAt, alarm) = run.states[1]
                assertEquals(WatchdogState.INTERRUPTED, interrupted, case)
                assertEquals(WatchdogState.ALARM, alarm, case)
                assertTrue(interruptedAt in 3_000L..3_000L + tickMs, case)
                assertEquals(interruptedAt, run.interruptedSinceMs, case)
                val dueAt = interruptedAt + 10_000
                assertTrue(alarmAt in dueAt..dueAt + 5_000 + tickMs, case)
                // The same tick on both grids. Every 4: the return begun at the packet of tick 12
                // holds the alarm until the packet of tick 16, whose return begins after the grace
                // period and holds nothing. Every 5: the return begun at tick 10 has its last sign
                // at tick 12 (data 2 s old) and lapses at tick 14.
                assertEquals(if (every == 4) 16L else 14L, alarmAt / tickMs, case)
                assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_DATA, run.lastPacketAtMs)), run.effects, case)
            }
        }
    }

    /**
     * Round 3 of the review of PR #302, a limping link: 6 s without data, then data in clumps every
     * 3 ticks while the sound plays without a gap. Gaps of 3 ticks are within the detection time,
     * so a connected stream would stay connected with them; after data in two ticks since the
     * break, a return needs no more than that. Before, every clump began a return that lapsed, the
     * stream stayed "Unterbrochen" for good, and the return under way held the alarm without end.
     */
    @Test
    fun `F22b a limping link whose sound plays without a gap comes back and stays`() {
        for (tickMs in listOf(1000L, 1002L)) {
            for ((detection, grace) in listOf(3 to 10, 5 to 30)) {
                val run = runPattern(detection, grace, tickMs, 120, dataAt = { it > 6 && (it - 6) % 3 == 0 }, soundAt = { true })
                val case = "tick $tickMs ms, detection $detection s: $run"
                assertEquals(listOf(WatchdogState.INTERRUPTED, WatchdogState.CONNECTED), run.states.map { it.second }, case)
                // Back the stabilisation time after the return began, at the second clump (tick 12).
                assertTrue(run.states[1].first <= 15 * tickMs, case)
                assertTrue(run.effects.isEmpty(), case)
            }
        }
    }

    /**
     * The other side of the limping link: clumps every 4 ticks are longer gaps than the detection
     * time of 3 s, so the link is down although its held sound plays: alarm the grace period after
     * the outage, held by at most 3 + 2 s and a tick. At 5 s the same gaps are a working link.
     */
    @Test
    fun `F22b clumps longer apart than the detection time are an outage, shorter ones a return`() {
        for (tickMs in listOf(1000L, 1002L)) {
            val down = runPattern(3, 10, tickMs, 120, dataAt = { it > 6 && (it - 6) % 4 == 0 }, soundAt = { true })
            val case = "tick $tickMs ms, 3 s: $down"
            assertEquals(listOf(WatchdogState.INTERRUPTED, WatchdogState.ALARM), down.states.map { it.second }, case)
            val dueAt = down.states[0].first + 10_000
            assertTrue(down.states[1].first in dueAt..dueAt + 5_000 + tickMs, case)
            val up = runPattern(5, 30, tickMs, 120, dataAt = { it > 6 && (it - 6) % 4 == 0 }, soundAt = { true })
            assertEquals(listOf(WatchdogState.INTERRUPTED, WatchdogState.CONNECTED), up.states.map { it.second }, "tick $tickMs ms, 5 s: $up")
        }
    }

    /**
     * Round 4 of the review of PR #302: from 4 s detection, a packet every 6 ticks with 60 s of held
     * sound made the stream "Verbunden" for 2 s every 12 s and started the grace period anew each
     * time, so no alarm came while the held sound lasted. A return that breaks again by "no data"
     * within the detection time was none: the outage goes on with its clock, and the alarm comes
     * the grace period after it was seen, held at most by a return under way (F22b).
     */
    @Test
    fun `F22b held sound with a packet every 6 ticks does not put the alarm off`() {
        for (tickMs in listOf(1000L, 1002L)) {
            val run = runPattern(5, 30, tickMs, 90, dataAt = { it % 6 == 0 }, soundAt = { it <= 60 })
            val case = "tick $tickMs ms: $run"
            val (interruptedAt, interrupted) = run.states.first()
            assertEquals(WatchdogState.INTERRUPTED, interrupted, case)
            assertTrue(interruptedAt in 5_000L..5_000L + tickMs, case)
            assertEquals(WatchdogState.ALARM, run.states.last().second, case)
            val dueAt = interruptedAt + 30_000
            val firstAlarm = run.states.first { it.second == WatchdogState.ALARM }
            assertTrue(firstAlarm.first in dueAt..dueAt + 5_000 + 2 * tickMs, case)
            // While the held sound lasts, a packet can still end the alarm for a moment (F25), but
            // the alarm comes back at the next tick after the return breaks, not a grace period later.
            val afterAlarm = run.states.dropWhile { it != firstAlarm }
            afterAlarm.zipWithNext().filter { it.first.second == WatchdogState.INTERRUPTED }.forEach { (interrupted, next) ->
                assertEquals(WatchdogState.ALARM, next.second, case)
                assertTrue(next.first - interrupted.first <= tickMs, case)
            }
            assertEquals(interruptedAt, run.interruptedSinceMs, case)
            assertTrue(run.effects.filterIsInstance<StartAlarm>().all { it == StartAlarm(OutageCause.NO_DATA, run.lastPacketAtMs) }, case)
        }
    }

    /**
     * Round 4: two stray packets right after the break bring a short "Verbunden"; the outage goes
     * on with its clock, so the alarm comes the grace period after the outage was first seen (the
     * detection time after the last packet before the break), not after the last stray packet.
     */
    @Test
    fun `F22b two stray packets and a short return keep the clock of the outage`() {
        for (tickMs in listOf(1000L, 1002L)) {
            for ((detection, grace) in listOf(3 to 10, 5 to 30)) {
                val first = detection + 1
                val run = runPattern(detection, grace, tickMs, detection + grace + 30, dataAt = { it == first || it == first + 1 }, soundAt = { it <= 30 })
                val case = "tick $tickMs ms, $detection s / $grace s: $run"
                assertEquals(
                    listOf(WatchdogState.INTERRUPTED, WatchdogState.CONNECTED, WatchdogState.INTERRUPTED, WatchdogState.ALARM),
                    run.states.map { it.second },
                    case,
                )
                val interruptedAt = run.states.first().first
                assertEquals(interruptedAt, run.interruptedSinceMs, case)
                assertTrue(run.states.last().first in interruptedAt + grace * 1000L..interruptedAt + grace * 1000L + tickMs, case)
                assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_DATA, run.lastPacketAtMs)), run.effects, case)
            }
        }
    }

    /**
     * Known residual (round 5 of the review of PR #302, spec F22b): packets in three ticks of a
     * cycle (t, t+1, t+3) every 10 ticks with 60 s of held sound. The third packet comes with the
     * completion of the return, so by its data it is a real one, and the break comes the full
     * detection time later as a new outage: "Verbunden" every cycle, the grace period anew each
     * time, the alarm only once the held sound has ended. Pinned as today's behaviour, not as what
     * is wanted; never later than before issue #301, when the held sound kept the stream connected
     * until it ended and the alarm came the detection time and the grace period after that.
     */
    @Test
    fun `known residual - bursts of three packets with held sound restart the grace period`() {
        for (tickMs in listOf(1000L, 1002L)) {
            val run = runPattern(5, 30, tickMs, 130, dataAt = { it >= 10 && it % 10 in setOf(0, 1, 3) }, soundAt = { it <= 60 })
            val case = "tick $tickMs ms: $run"
            assertTrue(run.states.count { it.second == WatchdogState.CONNECTED } >= 3, case)
            val alarms = run.states.filter { it.second == WatchdogState.ALARM }
            assertEquals(1, alarms.size, case)
            // After the held sound (60 ticks), before the alarm of the time before issue #301
            // (held sound end + detection + grace).
            assertTrue(alarms.single().first in 60 * tickMs..(60 + 5 + 30) * tickMs + tickMs, case)
            // Today: "Verbunden" at 13, 23 … 53, the last break at 58, the alarm its grace period later.
            assertEquals(88L, alarms.single().first / tickMs, case)
        }
    }

    /** Round 4: a return that lasts is one; an outage minutes later starts a clock of its own. */
    @Test
    fun `F22b an outage minutes after a real return starts a new clock`() {
        for (tickMs in listOf(1000L, 1002L)) {
            val run = runPattern(3, 10, tickMs, 200, dataAt = { it in 6..150 }, soundAt = { it in 6..150 })
            val case = "tick $tickMs ms: $run"
            assertEquals(
                listOf(WatchdogState.INTERRUPTED, WatchdogState.CONNECTED, WatchdogState.INTERRUPTED, WatchdogState.ALARM),
                run.states.map { it.second },
                case,
            )
            val secondAt = run.states[2].first
            assertTrue(secondAt in 153 * tickMs..154 * tickMs, case)
            assertEquals(secondAt, run.interruptedSinceMs, case)
            assertTrue(run.states[3].first in secondAt + 10_000..secondAt + 10_000 + tickMs, case)
            assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_DATA, run.lastPacketAtMs + 150 * tickMs)), run.effects, case)
        }
    }

    /** Review of PR #302: a connection whose data arrives again still comes back, after the stabilisation time. */
    @Test
    fun `F22b the same connection comes back once its data arrives again`() {
        val h = Harness()
        h.connectG711()
        h.healthy(10)
        // The player holds 12 s; data stops.
        repeat(6) {
            h.nowMs += 1000
            h.send(AudioDecoded)
            h.send(Tick)
        }
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        repeat(3) {
            h.nowMs += 1000
            h.send(AudioDecoded)
            h.send(Tick)
        }
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        // The link carries again.
        h.healthy(2)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.healthy(2)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.none { it is StartAlarm })
    }

    /** Review of PR #302: a new attempt comes back with its sound, also before its data was counted. */
    @Test
    fun `F22b a new attempt comes back with its sound, counted data or not`() {
        val h = Harness()
        h.connectG711()
        h.healthy(10)
        repeat(7) {
            h.nowMs += 1000
            h.send(AudioDecoded)
            h.send(Tick)
        }
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.send(AttemptStarted)
        // Its sound arrives a tick before its data is counted.
        h.nowMs += 1000
        h.send(AudioDecoded)
        h.send(Tick)
        h.healthy(3)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.healthy(60)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.none { it is StartAlarm })
    }

    /** Review of PR #302: the AAC rule of #269 (data, no sound) still comes back once sound does. */
    @Test
    fun `F22b data without sound comes back once its sound does`() {
        val h = Harness()
        h.connectG711()
        h.healthy(10)
        h.dataOnly(5)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        h.healthy(4)
        assertEquals(WatchdogState.CONNECTED, h.state)
    }

    /**
     * A start of a G.711 stream on a grid of [tickMs] (service order: data, sound, playback start,
     * tick). The player plays at once, or only at tick [playAt]. Returns the changes of state with
     * their time after the start and the effects.
     */
    private fun runStart(
        detection: Int,
        grace: Int,
        tickMs: Long,
        ticks: Int,
        dataAt: (Int) -> Boolean,
        soundAt: (Int) -> Boolean,
        playAt: Int? = null,
    ): Pair<List<Pair<Long, WatchdogState>>, List<WatchdogEffect>> {
        val h = Harness(WatchdogConfig(detectionTime = detection.seconds, gracePeriod = grace.seconds), playsAtOnce = playAt == null)
        val startMs = h.nowMs
        val states = mutableListOf<Pair<Long, WatchdogState>>()
        h.send(Start)
        h.send(AudioFormatDetected(continuous = true))
        for (i in 1..ticks) {
            h.nowMs = startMs + i * tickMs
            val before = h.state
            if (dataAt(i)) h.send(DataReceived)
            if (soundAt(i)) h.send(AudioDecoded)
            if (i == playAt) h.send(PlaybackStarted)
            h.send(Tick)
            if (h.state != before) states += (h.nowMs - startMs) to h.state
            if (h.state == WatchdogState.OFF) break
        }
        return states to h.effects.map { if (it is StartAlarm) it.copy(outageSinceMs = it.outageSinceMs - startMs) else it }
    }

    /**
     * Round 5 of the review: a late first sound whose data had already stopped (the player still
     * held it). The start connects with it (F22a), and the outage that follows is one of its own:
     * "Unterbrochen" the detection time after the last data, the alarm the grace period after
     * that, beginning at the last data. Before, the first connection counted as a return that did
     * not hold, and the outage kept the start's clock: the alarm 1 to 4 s after "Unterbrochen",
     * "since the start of monitoring".
     */
    @Test
    fun `F22a an outage right after a slow first sound gets its own clock`() {
        for (tickMs in listOf(1000L, 1002L)) {
            for ((detection, grace) in listOf(3 to 10, 5 to 30)) {
                val (states, effects) = runStart(
                    detection, grace, tickMs, detection * 2 + grace + 5,
                    dataAt = { it <= detection },
                    soundAt = { it == detection + 1 || it == detection + 2 },
                )
                val case = "tick $tickMs ms, $detection s / $grace s: $states $effects"
                val connected = states.first { it.second == WatchdogState.CONNECTED }.first
                assertEquals((detection + 1) * tickMs, connected, case)
                val after = states.dropWhile { it.second != WatchdogState.CONNECTED }.drop(1)
                assertEquals(listOf(WatchdogState.INTERRUPTED, WatchdogState.ALARM), after.map { it.second }, case)
                assertEquals(2L * detection * tickMs, after[0].first, case)
                assertTrue(after[1].first - after[0].first in grace * 1000L until grace * 1000L + tickMs, case)
                assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_DATA, detection * tickMs)), effects.filterIsInstance<StartAlarm>(), case)
            }
        }
    }

    /**
     * Round 5 of the review: sound that the player does not play yet holds the end of the start,
     * as before. Decoded from one tick before the grace period ends, played two ticks later: the
     * start connects, no failed start "The camera sends no sound". A start with no sound at all
     * still ends silently at the grace period.
     */
    @Test
    fun `F22a sound under way holds the end of the start, no sound ends it on time`() {
        for (tickMs in listOf(1000L, 1002L)) {
            for ((detection, grace) in listOf(3 to 10, 5 to 30)) {
                val (states, effects) = runStart(detection, grace, tickMs, grace + 10, dataAt = { true }, soundAt = { it >= grace - 1 }, playAt = grace + 1)
                val case = "tick $tickMs ms, $detection s / $grace s: $states $effects"
                assertEquals(listOf(WatchdogState.INTERRUPTED, WatchdogState.CONNECTED), states.map { it.second }, case)
                assertEquals((grace + 1) * tickMs, states[1].first, case)
                assertTrue(effects.none { it is ReportStartFailure || it is StartAlarm }, case)

                val (silent, silentEffects) = runStart(detection, grace, tickMs, grace + 10, dataAt = { true }, soundAt = { false }, playAt = grace + 1)
                val silentCase = "no sound, tick $tickMs ms, $detection s / $grace s: $silent $silentEffects"
                assertEquals(listOf(WatchdogState.INTERRUPTED, WatchdogState.OFF), silent.map { it.second }, silentCase)
                assertEquals(grace * tickMs, silent[1].first, silentCase)
                assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.NO_AUDIO)), silentEffects, silentCase)
            }
        }
    }

    /**
     * A start whose camera answers at once (data every second from 0.5 s) and whose first sound
     * comes at [firstSoundMs] (null: never), then sound and data every second. Returns the changes of
     * state with their time after the start, and the harness.
     */
    private fun slowStart(detection: Int, grace: Int, firstSoundMs: Long?): Pair<List<String>, Harness> {
        val h = Harness(WatchdogConfig(detectionTime = detection.seconds, gracePeriod = grace.seconds))
        val startMs = h.nowMs
        val changes = mutableListOf<String>()
        fun send(event: WatchdogEvent) {
            val before = h.state
            h.send(event)
            if (h.state != before) changes += "${h.state} ${h.nowMs - startMs} ${h.watchdog.snapshot.cause}"
        }
        h.send(Start)
        h.send(AudioFormatDetected(continuous = true))
        var soundFrom = firstSoundMs
        for (halfSecond in 1..(grace + 10) * 2) {
            h.nowMs = startMs + halfSecond * 500L
            val at = h.nowMs - startMs
            if (halfSecond % 2 == 1) send(DataReceived)
            val sound = soundFrom
            if (sound != null && at >= sound) {
                // The first sound comes between the ticks, at its own time.
                if (sound > at - 500) {
                    h.nowMs = startMs + sound
                    send(AudioDecoded)
                    h.nowMs = startMs + at
                    soundFrom = sound
                } else if (halfSecond % 2 == 0) {
                    send(AudioDecoded)
                }
            }
            if (halfSecond % 2 == 0) send(Tick)
            if (h.state == WatchdogState.OFF) break
        }
        return changes to h
    }

    /**
     * F22a (decided by the owner on 23.12.2026): a start whose first sound comes
     * after the detection time connects with that sound at once, without the stabilisation time of a
     * return, and says no cause while it only waits. A start that never gets sound ends as before, at
     * the grace period after the start.
     */
    @Test
    fun `F22a a slow first start connects with its first sound and names no cause while it waits`() {
        val expected = mapOf(
            Triple(3, 10, 2_900L) to listOf("CONNECTED 2900 null"),
            Triple(3, 10, 3_800L) to listOf("INTERRUPTED 3000 null", "CONNECTED 3800 null"),
            Triple(3, 10, 8_000L) to listOf("INTERRUPTED 3000 null", "CONNECTED 8000 null"),
            Triple(5, 30, 2_900L) to listOf("CONNECTED 2900 null"),
            Triple(5, 30, 3_800L) to listOf("CONNECTED 3800 null"),
            Triple(5, 30, 8_000L) to listOf("INTERRUPTED 5000 null", "CONNECTED 8000 null"),
        )
        for ((case, changes) in expected) {
            val (detection, grace, firstSound) = case
            val (seen, h) = slowStart(detection, grace, firstSound)
            assertEquals(changes, seen, "$case")
            assertTrue(h.effects.isEmpty(), "$case: ${h.effects}")
            assertEquals(WatchdogState.CONNECTED, h.state, "$case")
        }
    }

    /** F22a: a start that never gets sound still ends at the grace period after the start, saying why. */
    @Test
    fun `F22a a start that never gets sound ends at the grace period as before`() {
        for ((detection, grace) in listOf(3 to 10, 5 to 30)) {
            val (seen, h) = slowStart(detection, grace, firstSoundMs = null)
            assertEquals(listOf("INTERRUPTED ${detection * 1000} null", "OFF ${grace * 1000} null"), seen, "$detection/$grace")
            assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.NO_AUDIO)), h.effects, "$detection/$grace")
        }
    }

    /** F22a: once the attempt is over (the next begins), the start says that the camera sends no sound. */
    @Test
    fun `F22a a start says no sound once its attempt is over`() {
        val h = Harness(WatchdogConfig(detectionTime = 3.seconds, gracePeriod = 10.seconds))
        h.send(Start)
        h.send(AudioFormatDetected(continuous = true))
        h.dataOnly(4)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertNull(h.watchdog.snapshot.cause)
        h.dataOnly(1)
        h.send(AttemptStarted)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        // Its sound still connects it at once.
        h.nowMs += 1000
        h.send(DataReceived)
        h.send(AudioDecoded)
        assertEquals(WatchdogState.CONNECTED, h.state)
    }

    /**
     * F22a: a first sound that is followed by silence is no connection that hides an outage: the
     * sound stops, and the detection time after it the outage begins ("no sound", the connection
     * worked once), with the alarm after the grace period, as for any connection.
     */
    @Test
    fun `F22a a first sound followed by silence is an outage with an alarm`() {
        val h = Harness(WatchdogConfig(detectionTime = 3.seconds, gracePeriod = 10.seconds))
        val startMs = h.nowMs
        h.send(Start)
        h.send(AudioFormatDetected(continuous = true))
        h.dataOnly(3)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.nowMs = startMs + 3_800
        h.send(AudioDecoded)
        assertEquals(WatchdogState.CONNECTED, h.state)
        val states = mutableListOf<String>()
        for (s in 4..20) {
            h.nowMs = startMs + s * 1000L
            h.send(DataReceived)
            val before = h.state
            h.send(Tick)
            if (h.state != before) states += "${h.state} $s ${h.watchdog.snapshot.cause}"
        }
        assertEquals(listOf("INTERRUPTED 7 NO_AUDIO", "ALARM 17 NO_AUDIO"), states)
        assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_AUDIO, startMs + 3_800)), h.effects)
    }

    /**
     * Issue #301: a change of mode that completes with its first sound before the service counted
     * any data of the new session (it counts once a tick, and only once the player knows the
     * tracks) is not ended at once by the data clock of the old session.
     */
    @Test
    fun `a connection whose data was not counted yet is not ended by the old session's data clock`() {
        val h = Harness()
        h.connectG711()
        h.healthy(2)
        h.send(ModeSwitchStarted)
        h.nowMs += 4_500
        h.send(AudioDecoded)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.nowMs += 1_000
        h.send(AudioDecoded)
        h.send(Tick)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.healthy(60)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    /**
     * Issue #301, the other side: data of the new session that was counted keeps its time. The
     * connection does not put off an outage whose data stopped before it.
     */
    @Test
    fun `a connection does not put off the outage of data that stopped before it`() {
        val h = Harness()
        h.connectG711()
        h.healthy(2)
        h.send(ModeSwitchStarted)
        h.nowMs += 500
        h.send(DataReceived)
        val lastPacketAtMs = h.nowMs
        h.nowMs += 4_000
        h.send(AudioDecoded)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.nowMs += 1_000
        h.send(AudioDecoded)
        h.send(Tick)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause)
        assertEquals(lastPacketAtMs, h.watchdog.snapshot.outageSinceMs)
    }

    @Test
    fun `F19a discontinuous format tolerates silence while data flows`() {
        val h = Harness()
        h.send(Start)
        h.send(AudioFormatDetected(continuous = false))
        // Issue #102: the first connection needs sound, also for this format.
        h.send(AudioDecoded)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.dataOnly(600)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.send(KeepaliveTimeout)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.KEEPALIVE_TIMEOUT, h.watchdog.snapshot.cause)
    }

    @Test
    fun `F20 and F21 player error and lost network interrupt at once`() {
        for ((event, cause) in listOf(PlayerError to OutageCause.PLAYER_ERROR, NetworkLost to OutageCause.NETWORK_LOST)) {
            val h = Harness()
            h.connectG711()
            h.send(event)
            assertEquals(WatchdogState.INTERRUPTED, h.state)
            assertEquals(cause, h.watchdog.snapshot.cause)
        }
    }

    @Test
    fun `N4a a VPN that blocks the way interrupts at once and is a telling cause`() {
        val h = Harness()
        h.connectG711()
        h.silence(5)
        assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause)
        h.send(VpnBlocksHomeNetwork)
        assertEquals(OutageCause.VPN_BLOCKS_HOME_NETWORK, h.watchdog.snapshot.cause)
        // A start that never worked still ends without an alarm after the grace period.
        val start = Harness()
        start.send(Start)
        start.send(VpnBlocksHomeNetwork)
        assertEquals(WatchdogState.INTERRUPTED, start.state)
        start.silence(29)
        assertTrue(start.effects.isEmpty())
        start.silence(1)
        assertEquals(ReportStartFailure(OutageCause.VPN_BLOCKS_HOME_NETWORK), start.effects.single())
    }

    @Test
    fun `N4a a VPN without DNS server for the camera's name interrupts at once and is a telling cause`() {
        val h = Harness()
        h.connectG711()
        h.silence(5)
        assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause)
        h.send(WatchdogEvent.VpnWithoutNameServer)
        assertEquals(OutageCause.VPN_WITHOUT_NAME_SERVER, h.watchdog.snapshot.cause)
        val start = Harness()
        start.send(Start)
        start.send(WatchdogEvent.VpnWithoutNameServer)
        assertEquals(WatchdogState.INTERRUPTED, start.state)
        start.silence(29)
        assertTrue(start.effects.isEmpty())
        start.silence(1)
        assertEquals(ReportStartFailure(OutageCause.VPN_WITHOUT_NAME_SERVER), start.effects.single())
    }

    @Test
    fun `N4a a lost network never dates the outage or the alarm later than the missing data does`() {
        // The stream stops at the same moment in both runs; one hears of the lost network at once.
        val byData = Harness()
        byData.connectG711()
        val lossAt = byData.nowMs
        byData.silence(5)
        val byDataInterrupted = byData.watchdog.snapshot
        byData.silence(30)
        val byDataAlarm = byData.effects.single() as StartAlarm

        val bySignal = Harness()
        bySignal.connectG711()
        bySignal.send(NetworkLost)
        val bySignalInterrupted = bySignal.watchdog.snapshot
        // A loss that is only seen in the data still interrupts after the detection time.
        bySignal.silence(30)
        val bySignalAlarm = bySignal.effects.single() as StartAlarm

        assertEquals(byDataInterrupted.outageSinceMs, bySignalInterrupted.outageSinceMs)
        assertTrue(bySignalInterrupted.interruptedSinceMs!! <= byDataInterrupted.interruptedSinceMs!!)
        assertEquals(lossAt + 30_000, bySignal.nowMs)
        assertEquals(lossAt + 35_000, byData.nowMs)
        assertEquals(byDataAlarm.outageSinceMs, bySignalAlarm.outageSinceMs)
        assertEquals(OutageCause.NETWORK_LOST, bySignalAlarm.cause)
    }

    @Test
    fun `F22 alarm starts exactly when the grace period is over`() {
        val h = Harness()
        h.connectG711()
        h.send(PlayerError)
        h.silence(29)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertTrue(h.effects.isEmpty())
        h.silence(1)
        assertEquals(WatchdogState.ALARM, h.state)
        assertTrue(h.watchdog.snapshot.alarmSounding)
        val alarm = h.effects.single() as StartAlarm
        assertEquals(OutageCause.PLAYER_ERROR, alarm.cause)
    }

    @Test
    fun `alarm reports the last healthy moment as start of the outage`() {
        val h = Harness()
        h.connectG711()
        val lastHealthy = h.nowMs
        h.silence(5 + 30)
        assertEquals(lastHealthy, (h.effects.single() as StartAlarm).outageSinceMs)
    }

    @Test
    fun `scenario 10 short outage below the grace period raises no alarm`() {
        val h = Harness()
        h.connectG711()
        h.silence(5 + 20)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.healthy(60)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertNull(h.watchdog.snapshot.cause)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `F25 connection returning during the alarm silences it and leaves a notice`() {
        val h = Harness()
        h.driveIntoAlarm()
        h.effects.clear()
        h.healthy(3)
        assertEquals(WatchdogState.ALARM, h.state)
        assertTrue(h.effects.isEmpty())
        h.healthy(1)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertFalse(h.watchdog.snapshot.alarmSounding)
        assertEquals(listOf(StopAlarmSound, ShowOutageNotice(36_000)), h.effects)
    }

    @Test
    fun `E1 switched off - alarm keeps sounding after reconnect until acknowledged`() {
        val h = Harness(WatchdogConfig(silenceAlarmOnReconnect = false))
        h.driveIntoAlarm()
        h.effects.clear()
        h.healthy(10)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.watchdog.snapshot.alarmSounding)
        assertEquals(listOf<WatchdogEffect>(ShowOutageNotice(36_000)), h.effects)
        h.send(AlarmAcknowledged)
        assertFalse(h.watchdog.snapshot.alarmSounding)
        assertEquals(StopAlarmSound, h.effects.last())
    }

    @Test
    fun `F26 acknowledged alarm repeats after five minutes while the outage lasts`() {
        val h = Harness()
        h.driveIntoAlarm()
        h.effects.clear()
        h.send(AlarmAcknowledged)
        assertEquals(listOf<WatchdogEffect>(StopAlarmSound), h.effects)
        assertEquals(WatchdogState.ALARM, h.state)
        h.effects.clear()
        h.silence(5 * 60 - 1)
        assertTrue(h.effects.isEmpty())
        h.silence(1)
        assertTrue(h.effects.single() is StartAlarm)
        assertTrue(h.watchdog.snapshot.alarmSounding)
    }

    @Test
    fun `unacknowledged alarm is not started twice`() {
        val h = Harness()
        h.driveIntoAlarm()
        h.silence(60 * 60)
        assertEquals(1, h.effects.count { it is StartAlarm })
    }

    @Test
    fun `second outage after a recovered alarm alarms again`() {
        val h = Harness()
        h.driveIntoAlarm()
        h.healthy(10)
        h.effects.clear()
        h.silence(5 + 30)
        assertEquals(WatchdogState.ALARM, h.state)
        assertEquals(1, h.effects.count { it is StartAlarm })
    }

    @Test
    fun `stream that never worked ends monitoring after the grace period without alarm`() {
        val h = Harness()
        h.send(Start)
        h.silence(5)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.CONNECT_TIMEOUT, h.watchdog.snapshot.cause)
        h.send(PlayerError)
        h.silence(24)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertTrue(h.effects.isEmpty())
        h.silence(1)
        assertEquals(WatchdogState.OFF, h.state)
        assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.CONNECT_TIMEOUT)), h.effects)
    }

    @Test
    fun `first connection that succeeds late is a normal start`() {
        val h = Harness()
        h.send(Start)
        h.send(AudioFormatDetected(continuous = true))
        h.silence(20)
        h.healthy(10)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
        h.silence(5 + 30)
        assertEquals(WatchdogState.ALARM, h.state)
    }

    @Test
    fun `single packets during an outage do not postpone the alarm`() {
        val h = Harness()
        h.connectG711()
        h.silence(5)
        repeat(3) {
            h.silence(9)
            h.healthy(1)
            assertTrue(h.state != WatchdogState.CONNECTED)
        }
        h.silence(3)
        assertEquals(WatchdogState.ALARM, h.state)
        assertEquals(1, h.effects.count { it is StartAlarm })
    }

    @Test
    fun `recovery under way when the grace period ends is given time to finish`() {
        val h = Harness()
        h.connectG711()
        h.silence(5 + 28)
        h.healthy(2)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.healthy(2)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `recovery that breaks off after the grace period alarms`() {
        val h = Harness()
        h.connectG711()
        h.silence(5 + 28)
        h.healthy(2)
        h.silence(3)
        assertEquals(WatchdogState.ALARM, h.state)
    }

    @Test
    fun `scenario 2 wrong credentials at start end monitoring without alarm`() {
        val h = Harness()
        h.send(Start)
        h.send(StreamRejected(RejectReason.AUTHENTICATION_FAILED))
        assertEquals(WatchdogState.OFF, h.state)
        assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.AUTHENTICATION_FAILED)), h.effects)
        h.silence(600)
        assertEquals(1, h.effects.size)
    }

    @Test
    fun `rejection after the stream worked is an outage and alarms`() {
        val h = Harness()
        h.connectG711()
        h.send(StreamRejected(RejectReason.AUTHENTICATION_FAILED))
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.silence(30)
        assertEquals(WatchdogState.ALARM, h.state)
        assertEquals(OutageCause.AUTHENTICATION_FAILED, (h.effects.single() as StartAlarm).cause)
    }

    @Test
    fun `F4b a changed certificate after the stream worked ends in the alarm with that cause, and at start it stops`() {
        for (reason in listOf(RejectReason.CERTIFICATE_CHANGED, RejectReason.CERTIFICATE_NOT_CONFIRMED, RejectReason.TLS_FAILED)) {
            val h = Harness()
            h.connectG711()
            h.send(StreamRejected(reason))
            assertEquals(WatchdogState.INTERRUPTED, h.state)
            // F4b (owner question 2 of PR #276, Auslegung): the reason is shown at once, the
            // alarm only after the usual grace period, as for any outage that does not end.
            assertEquals(reason.cause, h.watchdog.snapshot.cause)
            assertTrue(h.effects.none { it is StartAlarm })
            h.silence(5)
            assertEquals(WatchdogState.INTERRUPTED, h.state)
            assertTrue(h.effects.none { it is StartAlarm })
            // Each new attempt is refused again; the cause stays and the alarm comes.
            repeat(6) {
                h.send(AttemptStarted)
                h.silence(5)
                h.send(StreamRejected(reason))
            }
            assertEquals(WatchdogState.ALARM, h.state)
            assertEquals(reason.cause, (h.effects.first() as StartAlarm).cause)
            assertEquals(reason.cause, h.watchdog.snapshot.cause)

            val start = Harness()
            start.send(Start)
            start.send(StreamRejected(reason))
            assertEquals(WatchdogState.OFF, start.state)
            assertEquals(listOf<WatchdogEffect>(ReportStartFailure(reason.cause)), start.effects)
        }
    }

    @Test
    fun `F14 mode switch that completes in time raises nothing`() {
        val h = Harness()
        h.connectG711()
        repeat(20) {
            h.send(ModeSwitchStarted)
            assertEquals(WatchdogState.CONNECTING, h.state)
            h.silence(2)
            h.healthy(3)
            assertEquals(WatchdogState.CONNECTED, h.state)
        }
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `mode switch that never completes becomes an outage counted from its start`() {
        val h = Harness()
        h.connectG711()
        h.send(ModeSwitchStarted)
        h.silence(5)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.silence(25)
        assertEquals(WatchdogState.ALARM, h.state)
    }

    @Test
    fun `a renewal that brings sound is no outage`() {
        val h = Harness()
        h.connectG711()
        repeat(20) {
            h.send(RenewalStarted)
            assertEquals(WatchdogState.CONNECTING, h.state)
            h.silence(1)
            h.healthy(3)
            assertEquals(WatchdogState.CONNECTED, h.state)
        }
        assertTrue(h.effects.isEmpty())
    }

    /** When an outage that begins after a healthy stream is seen, when it alarms, and from when it counts. */
    private data class Outage(val seenAfterMs: Long, val alarmAfterMs: Long, val sinceMs: Long)

    /**
     * A stream that was healthy until [Harness.nowMs] falls silent; with [renewAfter] seconds a
     * renewal begins that much into the silence and brings nothing. Times after the last sign of life.
     */
    private fun silentOutage(continuous: Boolean, renewAfter: Int?): Outage {
        val h = Harness()
        h.connect(continuous)
        h.healthy(2)
        val lastHealthy = h.nowMs
        var seen: Long? = null
        repeat(60) { second ->
            if (second == renewAfter) {
                h.send(RenewalStarted)
                assertEquals(WatchdogState.CONNECTING, h.state)
            }
            h.silence(1)
            if (seen == null && h.state == WatchdogState.INTERRUPTED) seen = h.nowMs - lastHealthy
            if (h.state == WatchdogState.ALARM) {
                val since = checkNotNull(h.watchdog.snapshot.outageSinceMs)
                return Outage(checkNotNull(seen), h.nowMs - lastHealthy, since - lastHealthy)
            }
        }
        error("no alarm")
    }

    @Test
    fun `a renewal into an outage not yet seen sees it as early, counts it from the last sound and alarms one detection time earlier`() {
        val detection = 5_000L
        val grace = 30_000L
        listOf(true, false).forEach { continuous ->
            val plain = silentOutage(continuous, renewAfter = null)
            assertEquals(Outage(seenAfterMs = detection, alarmAfterMs = detection + grace, sinceMs = 0), plain, "continuous $continuous")
            for (renewAfter in 0..4) {
                val renewed = silentOutage(continuous, renewAfter)
                // Like a change of mode, the grace period runs from the beginning of the outage:
                // the alarm never comes later, one detection time earlier.
                assertEquals(Outage(seenAfterMs = detection, alarmAfterMs = grace, sinceMs = 0), renewed, "continuous $continuous, renewed after $renewAfter s")
            }
        }
    }

    @Test
    fun `a renewal only out of a working connection`() {
        val h = Harness()
        h.connectG711()
        h.send(PlayerError)
        h.send(RenewalStarted)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
    }

    @Test
    fun `mode switches cannot postpone a running grace period`() {
        val h = Harness()
        h.connectG711()
        h.send(PlayerError)
        repeat(30) {
            h.send(ModeSwitchStarted)
            assertEquals(WatchdogState.INTERRUPTED, h.state)
            h.silence(1)
        }
        assertEquals(WatchdogState.ALARM, h.state)
    }

    @Test
    fun `later errors do not restart the grace period but refine the cause`() {
        val h = Harness()
        h.connectG711()
        h.silence(5)
        assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause)
        h.silence(15)
        h.send(PlayerError)
        assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause)
        h.send(NetworkLost)
        assertEquals(OutageCause.NETWORK_LOST, h.watchdog.snapshot.cause)
        h.silence(15)
        assertEquals(WatchdogState.ALARM, h.state)
    }

    @Test
    fun `data alone does not recover a continuous stream`() {
        val h = Harness()
        h.connectG711()
        h.dataOnly(5 + 30)
        assertEquals(WatchdogState.ALARM, h.state)
    }

    @Test
    fun `stop silences a sounding alarm and returns to off`() {
        val h = Harness()
        h.driveIntoAlarm()
        h.effects.clear()
        h.send(Stop)
        assertEquals(WatchdogState.OFF, h.state)
        assertFalse(h.watchdog.snapshot.alarmSounding)
        assertEquals(listOf<WatchdogEffect>(StopAlarmSound), h.effects)
    }

    @Test
    fun `restart after stop begins with a clean slate`() {
        val h = Harness()
        h.connectG711()
        h.send(Stop)
        h.send(Start)
        h.send(StreamRejected(RejectReason.NO_AUDIO_TRACK))
        assertEquals(WatchdogState.OFF, h.state)
        assertEquals(ReportStartFailure(OutageCause.NO_AUDIO_TRACK), h.effects.last())
    }

    @Test
    fun `T1 snapshot records the time of the last transition`() {
        val h = Harness()
        h.connectG711()
        h.silence(5)
        assertEquals(h.nowMs, h.watchdog.snapshot.lastTransitionAtMs)
    }

    @Test
    fun `T3 short test timings work the same way`() {
        val h = Harness(WatchdogConfig(detectionTime = 1.seconds, gracePeriod = 2.seconds, alarmRepeat = 1.minutes))
        h.connectG711()
        h.silence(1)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.silence(2)
        assertEquals(WatchdogState.ALARM, h.state)
    }

    // --- F22a, issue #102: the first connection of a run needs sound -----------------------------

    /** The formats the service can report, and a camera whose format never becomes known. */
    private val formats: List<Boolean?> = listOf(true, false, null)

    private fun Harness.startWith(continuous: Boolean?) {
        send(Start)
        continuous?.let { send(AudioFormatDetected(it)) }
    }

    @Test
    fun `a camera that answers but never sends sound is never connected and the start fails`() {
        for (continuous in formats) {
            val h = Harness()
            h.startWith(continuous)
            repeat(5 + 30) {
                h.dataOnly(1)
                assertTrue(h.state != WatchdogState.CONNECTED, "format $continuous after ${it + 1} s")
                assertTrue(h.state != WatchdogState.ALARM, "format $continuous after ${it + 1} s")
            }
            assertEquals(WatchdogState.OFF, h.state, "format $continuous")
            assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.NO_AUDIO)), h.effects, "format $continuous")
        }
    }

    @Test
    fun `the failed start comes after the grace period counted from the start, as before`() {
        val h = Harness()
        h.startWith(continuous = false)
        h.dataOnly(5)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        // F22a (decided by the owner on 23.12.2026): no cause while the attempt may still bring its sound.
        assertNull(h.watchdog.snapshot.cause)
        h.dataOnly(24)
        assertTrue(h.effects.isEmpty())
        h.dataOnly(1)
        assertEquals(WatchdogState.OFF, h.state)
        assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.NO_AUDIO)), h.effects)
    }

    @Test
    fun `G711 data before the format is known does not connect, the first sound does`() {
        val h = Harness()
        h.send(Start)
        h.dataOnly(2)
        assertEquals(WatchdogState.CONNECTING, h.state)
        h.send(AudioFormatDetected(continuous = true))
        h.dataOnly(1)
        assertEquals(WatchdogState.CONNECTING, h.state)
        h.send(AudioDecoded)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.healthy(60)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `discontinuous format connects with the first sound and then lives on data as before`() {
        val h = Harness()
        h.startWith(continuous = false)
        h.dataOnly(3)
        assertEquals(WatchdogState.CONNECTING, h.state)
        h.send(AudioDecoded)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertEquals(h.nowMs, h.watchdog.snapshot.lastTransitionAtMs)
        h.dataOnly(600)
        assertEquals(WatchdogState.CONNECTED, h.state)
        // Now the stream worked: losing it is an outage with an alarm.
        h.silence(5 + 30)
        assertEquals(WatchdogState.ALARM, h.state)
        assertEquals(StartAlarm(OutageCause.NO_DATA, h.nowMs - 35_000), h.effects.single())
    }

    @Test
    fun `sound that comes only after the detection time is a late start, not an outage`() {
        for (continuous in formats) {
            val h = Harness()
            h.startWith(continuous)
            h.dataOnly(8)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "format $continuous")
            // F22a (decided by the owner on 23.12.2026): a start is no return; its first sound connects it.
            h.healthy(1)
            assertEquals(WatchdogState.CONNECTED, h.state, "format $continuous: no stabilisation at a start")
            assertTrue(h.effects.isEmpty(), "format $continuous")
            // From here on a lost stream is an alarm.
            h.silence(5 + 30)
            assertEquals(WatchdogState.ALARM, h.state, "format $continuous")
        }
    }

    @Test
    fun `data alone does not stretch the failed start, sound just before its end connects it`() {
        val h = Harness()
        h.startWith(continuous = false)
        h.dataOnly(29)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        // F22a (decided by the owner on 23.12.2026): the first sound, a second before the grace period
        // ends, connects the start at once; before, its stabilisation held the failed start up.
        h.healthy(1)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `a camera that answers only after the attempt timed out is told as one without sound`() {
        val h = Harness()
        h.send(Start)
        h.silence(5)
        assertEquals(OutageCause.CONNECT_TIMEOUT, h.watchdog.snapshot.cause)
        h.dataOnly(1)
        // F22a (decided by the owner on 23.12.2026): it answers; while its attempt may still bring sound, nothing more is said.
        assertNull(h.watchdog.snapshot.cause)
        h.silence(24)
        assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.NO_AUDIO)), h.effects)
    }

    @Test
    fun `an error of the player keeps its cause when the camera answered`() {
        // A path the camera does not know: it answers with an error, which is not "no sound".
        val h = Harness()
        h.send(Start)
        h.send(PlayerError)
        h.dataOnly(30)
        assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.PLAYER_ERROR)), h.effects)
    }

    @Test
    fun `a stream without an audio track never connects and ends at once`() {
        // A picture arrives first; with data alone the stream used to count as connected here.
        val h = Harness()
        h.send(Start)
        h.dataOnly(2)
        assertEquals(WatchdogState.CONNECTING, h.state)
        h.send(StreamRejected(RejectReason.NO_AUDIO_TRACK))
        assertEquals(WatchdogState.OFF, h.state)
        assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.NO_AUDIO_TRACK)), h.effects)
    }

    @Test
    fun `a new start after a stop forgets that the camera answered before`() {
        val h = Harness()
        h.send(Start)
        h.dataOnly(2)
        h.send(Stop)
        h.send(Start)
        h.silence(5 + 25)
        assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.CONNECT_TIMEOUT)), h.effects)
    }

    @Test
    fun `mode switch after a real connection of a discontinuous format completes with sound, not with data`() {
        // Decision of 12.12.2026: before, data alone completed the switch for such a format.
        val h = Harness()
        h.startWith(continuous = false)
        h.send(AudioDecoded)
        repeat(20) {
            h.send(ModeSwitchStarted)
            assertEquals(WatchdogState.CONNECTING, h.state)
            h.silence(1)
            h.dataOnly(2)
            assertEquals(WatchdogState.CONNECTING, h.state, "data of the new session is no sound")
            h.send(AudioDecoded)
            assertEquals(WatchdogState.CONNECTED, h.state)
            // No stabilisation: the switch was no outage.
            assertEquals(h.nowMs, h.watchdog.snapshot.lastTransitionAtMs)
        }
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `a mode switch that brings data but no sound is an outage of a camera without sound`() {
        for (continuous in listOf(true, false)) {
            val h = Harness()
            h.connect(continuous)
            h.send(ModeSwitchStarted)
            h.dataOnly(4)
            assertEquals(WatchdogState.CONNECTING, h.state, "format $continuous")
            h.dataOnly(1)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "format $continuous")
            assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause, "format $continuous")
            // Counted from the start of the switch, and the data does not hold up the alarm.
            h.dataOnly(25)
            assertEquals(WatchdogState.ALARM, h.state, "format $continuous")
            assertEquals(StartAlarm(OutageCause.NO_AUDIO, h.nowMs - 30_000), h.effects.single(), "format $continuous")
        }
    }

    // --- Decision of 12.12.2026: coming back after an outage needs sound -------------------------

    /** Connected with the first sound, effects cleared. [continuous] null: the format never became known. */
    private fun Harness.connect(continuous: Boolean?) {
        startWith(continuous)
        send(AudioDecoded)
        check(state == WatchdogState.CONNECTED)
        effects.clear()
    }

    @Test
    fun `data alone never brings a stream back after an outage, whatever the format`() {
        for (continuous in formats) {
            val h = Harness()
            h.connect(continuous)
            h.silence(5)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "format $continuous")
            repeat(30 + 60) {
                h.dataOnly(1)
                assertTrue(h.state != WatchdogState.CONNECTED, "format $continuous after ${it + 1} s of data")
            }
            assertEquals(WatchdogState.ALARM, h.state, "format $continuous")
            assertTrue(h.watchdog.snapshot.alarmSounding, "format $continuous")
            assertEquals(1, h.effects.count { it is StartAlarm }, "format $continuous")
        }
    }

    @Test
    fun `the alarm goes on while the camera sends data without sound and ends with sound`() {
        val h = Harness()
        h.connect(continuous = false)
        h.silence(5 + 30)
        assertEquals(WatchdogState.ALARM, h.state)
        h.effects.clear()
        h.dataOnly(60)
        assertEquals(WatchdogState.ALARM, h.state)
        assertTrue(h.watchdog.snapshot.alarmSounding, "data alone does not silence the alarm")
        assertTrue(h.effects.isEmpty())
        h.send(AudioDecoded)
        h.dataOnly(2)
        assertEquals(WatchdogState.ALARM, h.state, "stabilisation")
        h.dataOnly(1)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertEquals(listOf(StopAlarmSound, ShowOutageNotice(95_000)), h.effects)
    }

    @Test
    fun `for a format not sent continuously sound begins a return and data carries it on`() {
        val h = Harness()
        h.connect(continuous = false)
        h.silence(5)
        h.dataOnly(10)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.send(AudioDecoded)
        h.dataOnly(2)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.dataOnly(1)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
        // Connected again, data keeps it so (F19a).
        h.dataOnly(600)
        assertEquals(WatchdogState.CONNECTED, h.state)
    }

    @Test
    fun `for a continuous format data does not carry a return on`() {
        val h = Harness()
        h.connect(continuous = true)
        h.silence(5)
        h.send(AudioDecoded)
        h.dataOnly(10)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
    }

    @Test
    fun `sound that broke off does not let later data finish a return`() {
        val h = Harness()
        h.connect(continuous = false)
        h.silence(5)
        h.healthy(1)
        h.silence(3)
        repeat(20) {
            h.dataOnly(1)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "after ${it + 1} s of data")
        }
    }

    @Test
    fun `a return with sound under way when the grace period ends is given time, also when data carries it`() {
        val h = Harness()
        h.connect(continuous = false)
        h.silence(5 + 28)
        h.send(AudioDecoded)
        h.dataOnly(2)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.dataOnly(1)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `review D4 a camera back with a picture but no sound stays an outage and says so`() {
        for (continuous in formats) {
            val h = Harness()
            h.connect(continuous)
            h.silence(5)
            assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause, "format $continuous")
            // It answers again: not said at once, a return with sound may still follow.
            h.dataOnly(5)
            assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause, "format $continuous")
            // Answered for the detection time without sound.
            h.dataOnly(1)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "format $continuous")
            assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause, "format $continuous")
            h.dataOnly(24)
            assertEquals(WatchdogState.ALARM, h.state, "format $continuous")
            assertEquals(StartAlarm(OutageCause.NO_AUDIO, h.nowMs - 35_000), h.effects.single(), "format $continuous")
        }
    }

    @Test
    fun `review D4 the camera that answers without sound replaces the cause of the outage, also a specific one`() {
        val h = Harness()
        h.connect(continuous = false)
        h.send(NetworkLost)
        assertEquals(OutageCause.NETWORK_LOST, h.watchdog.snapshot.cause)
        h.dataOnly(6)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        // During the alarm as well.
        val g = Harness()
        g.connect(continuous = false)
        g.silence(5 + 30)
        assertEquals(WatchdogState.ALARM, g.state)
        g.dataOnly(6)
        assertEquals(OutageCause.NO_AUDIO, g.watchdog.snapshot.cause)
    }

    @Test
    fun `review of PR 110 a network lost after an attempt that answered is said, not a silent camera`() {
        val h = Harness()
        h.connect(continuous = false)
        h.silence(5)
        // One attempt gets the camera's answer, and nothing more.
        h.send(AttemptStarted)
        h.dataOnly(6)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        // Then the Wi-Fi is gone. Before, the next tick put "sends no sound" back, for good.
        h.send(NetworkLost)
        assertEquals(OutageCause.NETWORK_LOST, h.watchdog.snapshot.cause)
        h.silence(24)
        assertEquals(WatchdogState.ALARM, h.state, "the alarm comes on time")
        assertEquals(OutageCause.NETWORK_LOST, h.watchdog.snapshot.cause)
        assertEquals(StartAlarm(OutageCause.NETWORK_LOST, h.nowMs - 35_000), h.effects.single())
        h.silence(60)
        assertEquals(OutageCause.NETWORK_LOST, h.watchdog.snapshot.cause)
    }

    @Test
    fun `review of PR 110 a refused login after an answer during the alarm is said`() {
        val h = Harness()
        h.connect(continuous = true)
        h.silence(5 + 30)
        assertEquals(WatchdogState.ALARM, h.state)
        h.send(AttemptStarted)
        h.dataOnly(6)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        h.send(StreamRejected(RejectReason.AUTHENTICATION_FAILED))
        h.silence(20)
        assertEquals(OutageCause.AUTHENTICATION_FAILED, h.watchdog.snapshot.cause)
        assertEquals(WatchdogState.ALARM, h.state)
    }

    @Test
    fun `review of PR 110 a player error ends what the silent attempt said`() {
        val h = Harness()
        h.connect(continuous = false)
        h.silence(5)
        h.send(AttemptStarted)
        h.dataOnly(6)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        h.send(PlayerError)
        h.silence(10)
        assertEquals(OutageCause.PLAYER_ERROR, h.watchdog.snapshot.cause)
    }

    @Test
    fun `review of PR 110 an attempt that gets no answer any more says the camera does not answer`() {
        val h = Harness()
        h.connect(continuous = false)
        h.silence(5)
        h.send(AttemptStarted)
        h.dataOnly(6)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        // The next attempt hears nothing back, without an error.
        h.send(AttemptStarted)
        h.silence(4)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause, "the attempt has not had its time yet")
        h.silence(1)
        assertEquals(OutageCause.CONNECT_TIMEOUT, h.watchdog.snapshot.cause)
        // It answers again without sound: said again.
        h.send(AttemptStarted)
        h.dataOnly(6)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
    }

    @Test
    fun `review of PR 110 attempts cut short by the connect timeout say the camera does not answer`() {
        // A detection time longer than the connect timeout: no attempt lasts it.
        val h = Harness(WatchdogConfig(detectionTime = 15.seconds))
        h.connect(continuous = false)
        h.silence(15)
        h.send(AttemptStarted)
        h.dataOnly(16)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        h.send(AttemptStarted)
        h.silence(5)
        h.send(AttemptUnanswered)
        assertEquals(OutageCause.CONNECT_TIMEOUT, h.watchdog.snapshot.cause)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        repeat(3) {
            h.send(AttemptStarted)
            h.silence(5)
            h.send(AttemptUnanswered)
        }
        assertEquals(OutageCause.CONNECT_TIMEOUT, h.watchdog.snapshot.cause)
        assertEquals(WatchdogState.ALARM, h.state, "the alarm comes on time")
        assertEquals(StartAlarm(OutageCause.CONNECT_TIMEOUT, h.nowMs - 51_000), h.effects.single())
        // It answers again without sound: said again.
        h.send(AttemptStarted)
        h.dataOnly(16)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
    }

    @Test
    fun `review of PR 110 an unanswered attempt changes neither state nor any other cause`() {
        val h = Harness()
        h.connect(continuous = true)
        h.send(AttemptUnanswered)
        h.healthy(1)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.send(NetworkLost)
        h.send(AttemptStarted)
        h.silence(3)
        h.send(AttemptUnanswered)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.NETWORK_LOST, h.watchdog.snapshot.cause)
        h.silence(27)
        assertEquals(WatchdogState.ALARM, h.state)
        assertEquals(StartAlarm(OutageCause.NETWORK_LOST, h.nowMs - 30_000), h.effects.single())
        // Before the first connection, too: the start fails on its own clock.
        val g = Harness()
        g.send(Start)
        g.silence(3)
        g.send(AttemptUnanswered)
        assertEquals(WatchdogState.CONNECTING, g.state)
    }

    @Test
    fun `review of PR 110 a silent camera that answers every new attempt at once keeps its cause`() {
        val h = Harness()
        h.connect(continuous = false)
        h.silence(5)
        h.send(AttemptStarted)
        h.dataOnly(6)
        val causes = mutableSetOf<OutageCause?>()
        repeat(4) {
            // The service cuts the attempt and opens the next one, which answers within a second.
            h.send(AttemptStarted)
            h.dataOnly(6)
            causes += h.watchdog.snapshot.cause
        }
        assertEquals(setOf<OutageCause?>(OutageCause.NO_AUDIO), causes)
    }

    @Test
    fun `review of PR 110 a new attempt changes neither state nor clock`() {
        val h = Harness()
        h.send(Start)
        h.send(AttemptStarted)
        h.silence(4)
        h.send(AttemptStarted)
        assertEquals(WatchdogState.CONNECTING, h.state)
        h.silence(1)
        assertEquals(WatchdogState.INTERRUPTED, h.state, "the start is not given more time")
        val g = Harness()
        g.connect(continuous = true)
        g.silence(5)
        repeat(30) {
            g.send(AttemptStarted)
            g.silence(1)
        }
        assertEquals(WatchdogState.ALARM, g.state)
        assertEquals(StartAlarm(OutageCause.NO_DATA, g.nowMs - 35_000), g.effects.single())
    }

    @Test
    fun `review D4 a return with sound is never told as a camera without sound`() {
        val h = Harness()
        h.connect(continuous = true)
        h.silence(5)
        h.dataOnly(1)
        repeat(4) {
            h.healthy(1)
            assertTrue(h.watchdog.snapshot.cause != OutageCause.NO_AUDIO, "after ${it + 1} s")
        }
        assertEquals(WatchdogState.CONNECTED, h.state)
    }

    @Test
    fun `review D4 a stream back without an audio track keeps that cause and never connects`() {
        val h = Harness()
        h.connect(continuous = false)
        h.silence(5)
        h.send(StreamRejected(RejectReason.NO_AUDIO_TRACK))
        repeat(30) {
            h.dataOnly(1)
            assertTrue(h.state != WatchdogState.CONNECTED, "after ${it + 1} s")
            assertEquals(OutageCause.NO_AUDIO_TRACK, h.watchdog.snapshot.cause, "after ${it + 1} s")
        }
        assertEquals(WatchdogState.ALARM, h.state)
    }

    @Test
    fun `answers of an earlier connection are not taken for a camera without sound`() {
        // Data while connected answers nothing; after the outage the clock of "answered" starts anew.
        val h = Harness()
        h.connect(continuous = false)
        h.dataOnly(60)
        h.send(PlayerError)
        h.silence(10)
        assertEquals(OutageCause.PLAYER_ERROR, h.watchdog.snapshot.cause)
    }

    @Test
    fun `the snapshot tells whether the stream worked in this run`() {
        val h = Harness()
        h.send(Start)
        assertFalse(h.watchdog.snapshot.connectedOnce)
        h.dataOnly(6)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertFalse(h.watchdog.snapshot.connectedOnce, "an outage before the first sound is still the start")
        h.healthy(4)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.watchdog.snapshot.connectedOnce)
        h.silence(5)
        assertTrue(h.watchdog.snapshot.connectedOnce)
        h.send(Stop)
        assertFalse(h.watchdog.snapshot.connectedOnce)
        h.send(Resume(h.nowMs - 1_000))
        assertTrue(h.watchdog.snapshot.connectedOnce, "a resumed run had a working stream")
    }

    @Test
    fun `mode switch after a real connection that never completes is an outage, not a failed start`() {
        for (continuous in listOf(true, false)) {
            val h = Harness()
            h.startWith(continuous)
            h.dataOnly(2)
            h.send(AudioDecoded)
            h.send(ModeSwitchStarted)
            h.silence(5)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "format $continuous")
            assertEquals(OutageCause.CONNECT_TIMEOUT, h.watchdog.snapshot.cause, "format $continuous")
            h.silence(25)
            assertEquals(WatchdogState.ALARM, h.state, "format $continuous")
            assertTrue(h.effects.none { it is ReportStartFailure }, "format $continuous")
        }
    }

    @Test
    fun `F41 a resumed run is no first start and comes back with sound like any outage`() {
        // Decision of 12.12.2026: before, data alone brought a resumed run back for such a format.
        val h = Harness()
        h.send(Resume(h.nowMs - 10_000))
        h.send(AudioFormatDetected(continuous = false))
        h.dataOnly(4)
        assertEquals(WatchdogState.INTERRUPTED, h.state, "data alone is no return")
        assertEquals(OutageCause.MONITORING_INTERRUPTED, h.watchdog.snapshot.cause)
        h.send(AudioDecoded)
        h.dataOnly(3)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `F41 a resumed run whose camera answers without sound says so and alarms as an outage`() {
        val h = Harness()
        // 10 s of the 35 s to the alarm are gone with the gap.
        h.send(Resume(h.nowMs - 10_000))
        h.send(AudioFormatDetected(continuous = false))
        h.dataOnly(6)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        h.dataOnly(18)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.dataOnly(1)
        assertEquals(WatchdogState.ALARM, h.state)
        assertFalse(h.watchdog.snapshot.resumeAlarm)
        assertEquals(OutageCause.NO_AUDIO, (h.effects.single() as StartAlarm).cause)
        assertTrue(h.effects.none { it is ReportStartFailure })
    }

    // --- F41: resuming after the death of the process --------------------------------------------

    @Test
    fun `F41 a gap longer than detection and grace alarms at once on resume`() {
        val h = Harness()
        val since = h.nowMs - 36_000
        val effects = h.send(Resume(since))
        assertEquals(WatchdogState.ALARM, h.state)
        assertEquals(OutageCause.MONITORING_INTERRUPTED, h.watchdog.snapshot.cause)
        assertTrue(h.watchdog.snapshot.resumeAlarm)
        assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.MONITORING_INTERRUPTED, since)), effects)
    }

    @Test
    fun `F41 an alarm that was sounding when the process died sounds again at once, as an ordinary one`() {
        val h = Harness()
        // Camera gone 40 s before the death, detected 35 s before it; the process restarts 2 s later.
        val death = h.nowMs - 2_000
        val earlier = EarlierOutage(death - 40_000, death - 35_000, OutageCause.NO_DATA)
        val effects = h.send(Resume(death, earlier))
        assertEquals(WatchdogState.ALARM, h.state)
        assertFalse(h.watchdog.snapshot.resumeAlarm, "the gap alone was short")
        assertEquals(OutageCause.NO_DATA, h.watchdog.snapshot.cause)
        assertEquals(listOf<WatchdogEffect>(StartAlarm(OutageCause.NO_DATA, death - 40_000)), effects)
        // Ordinary rules: the stream that comes back silences it and tells the whole outage.
        h.effects.clear()
        h.send(AudioFormatDetected(continuous = true))
        h.healthy(4)
        assertEquals(listOf(StopAlarmSound, ShowOutageNotice(43_000)), h.effects)
    }

    @Test
    fun `F41 a death during the grace period does not extend it`() {
        val h = Harness()
        // Detected 20 s before the death, the process restarts 2 s later: 8 s of grace are left.
        val death = h.nowMs - 2_000
        h.send(Resume(death, EarlierOutage(death - 25_000, death - 20_000, OutageCause.NETWORK_LOST)))
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.NETWORK_LOST, h.watchdog.snapshot.cause)
        assertEquals(death - 20_000, h.watchdog.snapshot.interruptedSinceMs)
        h.silence(7)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.silence(1)
        assertEquals(WatchdogState.ALARM, h.state)
        assertFalse(h.watchdog.snapshot.resumeAlarm)
        assertEquals(StartAlarm(OutageCause.NETWORK_LOST, death - 25_000), h.effects.single())
    }

    @Test
    fun `F41 a long gap after an earlier outage is the alarm of the interruption`() {
        val h = Harness()
        val death = h.nowMs - 60_000
        h.send(Resume(death, EarlierOutage(death - 10_000, death - 5_000, OutageCause.NO_DATA)))
        assertEquals(WatchdogState.ALARM, h.state)
        assertTrue(h.watchdog.snapshot.resumeAlarm)
        assertEquals(OutageCause.MONITORING_INTERRUPTED, h.watchdog.snapshot.cause)
    }

    @Test
    fun `F41 the alarm of the interruption stays one across a second death`() {
        val h = Harness()
        // The first resume found a long gap; the stream did not come back before the second death.
        val death = h.nowMs - 2_000
        h.send(Resume(death, EarlierOutage(death - 60_000, death - 55_000, OutageCause.MONITORING_INTERRUPTED)))
        assertEquals(WatchdogState.ALARM, h.state)
        assertTrue(h.watchdog.snapshot.resumeAlarm)
        // It ends only by acknowledging, not with the stream.
        h.send(AudioFormatDetected(continuous = true))
        h.healthy(4)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.watchdog.snapshot.alarmSounding)
    }

    @Test
    fun `F41 an unacknowledged alarm of the interruption sounds again after a death with the stream back`() {
        val h = Harness()
        val effects = h.send(Resume(h.nowMs - 2_000, interruptionAlarm = true))
        assertEquals(WatchdogState.ALARM, h.state)
        assertTrue(h.watchdog.snapshot.resumeAlarm)
        assertEquals(OutageCause.MONITORING_INTERRUPTED, (effects.single() as StartAlarm).cause)
    }

    @Test
    fun `F41 the snapshot tells when the outage was detected, for the marker`() {
        val h = Harness()
        h.connectG711()
        h.silence(5)
        assertEquals(h.nowMs, h.watchdog.snapshot.interruptedSinceMs)
        h.send(AudioFormatDetected(continuous = true))
        h.healthy(4)
        assertNull(h.watchdog.snapshot.interruptedSinceMs)
    }

    @Test
    fun `F41 a gap just short of detection and grace does not alarm at once`() {
        val h = Harness()
        h.send(Resume(h.nowMs - 34_000))
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertFalse(h.watchdog.snapshot.resumeAlarm)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `F41 a short gap resumes without alarm when the stream comes back in time`() {
        val h = Harness()
        h.send(Resume(h.nowMs - 10_000))
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.send(AudioFormatDetected(continuous = true))
        h.healthy(4)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `F41 after a short gap a failing reconnect is an ordinary outage alarm with the cause of now`() {
        val h = Harness()
        h.send(Resume(h.nowMs - 20_000))
        // 5 s detection and 30 s grace after the moment of death: 15 s more.
        h.silence(14)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.silence(1)
        assertEquals(WatchdogState.ALARM, h.state)
        assertFalse(h.watchdog.snapshot.resumeAlarm)
        assertEquals(OutageCause.CONNECT_TIMEOUT, h.watchdog.snapshot.cause)
        assertEquals(StartAlarm(OutageCause.CONNECT_TIMEOUT, h.nowMs - 35_000), h.effects.single())
        // Ordinary rules: the stream that comes back silences it.
        h.effects.clear()
        h.send(AudioFormatDetected(continuous = true))
        h.healthy(4)
        assertEquals(listOf(StopAlarmSound, ShowOutageNotice(36_000)), h.effects)
    }

    @Test
    fun `F41 a resumed run that cannot connect is an outage, not a failed start, with the cause of now`() {
        val h = Harness()
        h.send(Resume(h.nowMs - 1_000))
        h.send(StreamRejected(RejectReason.AUTHENTICATION_FAILED))
        assertEquals(OutageCause.AUTHENTICATION_FAILED, h.watchdog.snapshot.cause)
        h.silence(40)
        assertEquals(WatchdogState.ALARM, h.state)
        assertTrue(h.effects.none { it is ReportStartFailure })
        assertEquals(OutageCause.AUTHENTICATION_FAILED, h.watchdog.snapshot.cause)
    }

    @Test
    fun `F41 the interruption gives way to a cause of now also during its alarm`() {
        val h = Harness()
        h.send(Resume(h.nowMs - 60_000))
        h.send(NetworkLost)
        assertEquals(OutageCause.NETWORK_LOST, h.watchdog.snapshot.cause)
        assertTrue(h.watchdog.snapshot.resumeAlarm)
    }

    @Test
    fun `F41 after acknowledging the alarm of a resume that never connected the cause is of now`() {
        val h = Harness()
        h.send(Resume(h.nowMs - 60_000))
        h.silence(10)
        h.send(AlarmAcknowledged)
        assertEquals(WatchdogState.ALARM, h.state)
        assertFalse(h.watchdog.snapshot.resumeAlarm)
        assertEquals(OutageCause.CONNECT_TIMEOUT, h.watchdog.snapshot.cause)
        // F26 as for every alarm.
        h.effects.clear()
        h.silence(5 * 60)
        assertEquals(StartAlarm(OutageCause.CONNECT_TIMEOUT, h.nowMs - 5 * 60_000 - 70_000), h.effects.single())
    }

    @Test
    fun `F41 the alarm of a resume keeps sounding when the stream is back, until acknowledged`() {
        val h = Harness()
        h.send(Resume(h.nowMs - 60_000))
        h.effects.clear()
        h.send(AudioFormatDetected(continuous = true))
        h.healthy(10)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.watchdog.snapshot.alarmSounding)
        assertTrue(h.watchdog.snapshot.resumeAlarm)
        // The gap is told by the service when the stream is back.
        assertTrue(h.effects.isEmpty())
        h.send(AlarmAcknowledged)
        assertFalse(h.watchdog.snapshot.alarmSounding)
        assertFalse(h.watchdog.snapshot.resumeAlarm)
        assertEquals(listOf<WatchdogEffect>(StopAlarmSound), h.effects)
    }

    @Test
    fun `F41 a new outage while the alarm of a resume sounds does not let the next reconnect silence it`() {
        val h = Harness()
        h.send(Resume(h.nowMs - 60_000))
        h.send(AudioFormatDetected(continuous = true))
        h.healthy(10)
        h.silence(5 + 30)
        assertEquals(WatchdogState.ALARM, h.state)
        h.effects.clear()
        h.healthy(4)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.watchdog.snapshot.alarmSounding)
        assertTrue(h.effects.none { it == StopAlarmSound })
    }

    @Test
    fun `F41 resume is ignored while monitoring runs`() {
        val h = Harness()
        h.connectG711()
        h.send(Resume(h.nowMs - 60_000))
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `F41 a stop after a resume ends the alarm`() {
        val h = Harness()
        h.send(Resume(h.nowMs - 60_000))
        h.effects.clear()
        h.send(Stop)
        assertEquals(WatchdogState.OFF, h.state)
        assertFalse(h.watchdog.snapshot.resumeAlarm)
        assertEquals(listOf<WatchdogEffect>(StopAlarmSound), h.effects)
    }

    // --- Issue #179: connected only once the player plays -----------------------------------------

    /** Started and connected with the player playing; effects cleared. */
    private fun Harness.connectPlaying(continuous: Boolean?) {
        startWith(continuous)
        send(PlaybackStarted)
        send(AudioDecoded)
        check(state == WatchdogState.CONNECTED)
        effects.clear()
    }

    /** One second with data and decoded sound, whether the player plays it or not. */
    private fun Harness.sound(seconds: Int) = repeat(seconds) {
        nowMs += 1000
        send(DataReceived)
        send(AudioDecoded)
        send(Tick)
    }

    @Test
    fun `issue 179 sound the player never plays never connects and the start fails as before`() {
        // A camera that offers a video track and sends no picture: the player buffers its sound
        // until its output is full, and then waits for good.
        for (continuous in formats) {
            val h = Harness(playsAtOnce = false)
            h.startWith(continuous)
            h.sound(1)
            h.dataOnly(3)
            assertEquals(WatchdogState.CONNECTING, h.state, "format $continuous")
            h.dataOnly(1)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "format $continuous")
            assertEquals(OutageCause.PLAYBACK_NOT_STARTED, h.watchdog.snapshot.cause, "format $continuous")
            assertFalse(h.watchdog.snapshot.connectedOnce, "format $continuous")
            h.dataOnly(24)
            assertTrue(h.effects.isEmpty(), "format $continuous")
            // At the same time as a camera that answers without sound: the grace period after the start.
            h.dataOnly(1)
            assertEquals(WatchdogState.OFF, h.state, "format $continuous")
            assertEquals(listOf<WatchdogEffect>(ReportStartFailure(OutageCause.PLAYBACK_NOT_STARTED)), h.effects, "format $continuous")
        }
    }

    @Test
    fun `issue 179 sound after a failed start is told as not playing after 2 s, and no longer once it plays`() {
        val h = Harness(playsAtOnce = false)
        h.startWith(continuous = true)
        h.silence(5)
        assertEquals(OutageCause.CONNECT_TIMEOUT, h.watchdog.snapshot.cause)
        h.sound(1)
        // F22a (decided by the owner on 23.12.2026): no "no sound" while the attempt may still bring it.
        assertNull(h.watchdog.snapshot.cause, "the camera answered; its sound is new")
        h.sound(1)
        assertNull(h.watchdog.snapshot.cause, "1 s without playing")
        h.sound(1)
        assertEquals(OutageCause.PLAYBACK_NOT_STARTED, h.watchdog.snapshot.cause, "2 s without playing")
        h.send(PlaybackStarted)
        // A start is no return: once it plays, it is connected.
        assertEquals(WatchdogState.CONNECTED, h.state, "connected once it plays")
        assertNull(h.watchdog.snapshot.cause)
        // A camera that answered only after the attempt timed out gets its cause back as well.
        val g = Harness(playsAtOnce = false)
        g.startWith(continuous = true)
        g.silence(5)
        g.nowMs += 1000
        g.send(AudioDecoded)
        g.send(Tick)
        g.silence(2)
        assertEquals(OutageCause.PLAYBACK_NOT_STARTED, g.watchdog.snapshot.cause)
        g.send(PlaybackStarted)
        assertEquals(WatchdogState.CONNECTED, g.state)
    }

    @Test
    fun `issue 179 buffered sound connects when the player begins to play`() {
        val h = Harness(playsAtOnce = false)
        h.startWith(continuous = true)
        h.sound(2)
        h.nowMs += 300
        assertEquals(WatchdogState.CONNECTING, h.state)
        h.send(PlaybackStarted)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertEquals(h.nowMs, h.watchdog.snapshot.lastTransitionAtMs)
        h.healthy(60)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `issue 179 playing alone does not connect, the first sound then does`() {
        val h = Harness(playsAtOnce = false)
        h.startWith(continuous = false)
        h.send(PlaybackStarted)
        h.dataOnly(2)
        assertEquals(WatchdogState.CONNECTING, h.state)
        h.send(AudioDecoded)
        assertEquals(WatchdogState.CONNECTED, h.state)
    }

    @Test
    fun `issue 179 a new attempt, a failure, a stop and a start forget what was played and heard`() {
        // Sound of an attempt does not connect the next one.
        val a = Harness(playsAtOnce = false)
        a.startWith(continuous = true)
        a.sound(1)
        a.send(AttemptStarted)
        a.send(PlaybackStarted)
        assertEquals(WatchdogState.CONNECTING, a.state)
        // Playing of an attempt does not let the sound of the next one connect.
        val b = Harness(playsAtOnce = false)
        b.startWith(continuous = true)
        b.send(PlaybackStarted)
        b.send(AttemptStarted)
        b.sound(1)
        assertEquals(WatchdogState.CONNECTING, b.state)
        // A failure ends the sound of the attempt.
        val c = Harness(playsAtOnce = false)
        c.startWith(continuous = true)
        c.sound(1)
        c.send(PlayerError)
        c.send(PlaybackStarted)
        assertEquals(WatchdogState.INTERRUPTED, c.state)
        assertEquals(OutageCause.PLAYER_ERROR, c.watchdog.snapshot.cause)
        // A stop and a new start forget both.
        val d = Harness(playsAtOnce = false)
        d.startWith(continuous = true)
        d.send(PlaybackStarted)
        d.send(Stop)
        d.startWith(continuous = true)
        d.sound(1)
        assertEquals(WatchdogState.CONNECTING, d.state, "played before the stop")
        val e = Harness(playsAtOnce = false)
        e.startWith(continuous = true)
        e.sound(1)
        e.send(Stop)
        e.startWith(continuous = true)
        e.send(PlaybackStarted)
        assertEquals(WatchdogState.CONNECTING, e.state, "heard before the stop")
    }

    @Test
    fun `issue 179 a change of mode and a renewal each forget what was played and heard by themselves`() {
        for (renewal in listOf(false, true)) {
            val begin = if (renewal) RenewalStarted else ModeSwitchStarted
            // Without a new attempt: the old session's playing does not complete it.
            val h = Harness(playsAtOnce = false)
            h.connectPlaying(continuous = true)
            h.send(begin)
            h.send(AudioDecoded)
            assertEquals(WatchdogState.CONNECTING, h.state, "renewal $renewal: played before it")
            h.send(PlaybackStarted)
            assertEquals(WatchdogState.CONNECTED, h.state, "renewal $renewal")
            // Nor does the old session's sound.
            val g = Harness(playsAtOnce = false)
            g.connectPlaying(continuous = true)
            g.send(AudioDecoded)
            g.send(begin)
            g.send(PlaybackStarted)
            assertEquals(WatchdogState.CONNECTING, g.state, "renewal $renewal: heard before it")
            assertTrue(h.effects.isEmpty() && g.effects.isEmpty(), "renewal $renewal")
        }
    }

    @Test
    fun `issue 179 a change of mode completes only once the new session plays`() {
        for (renewal in listOf(false, true)) {
            val h = Harness(playsAtOnce = false)
            h.connectPlaying(continuous = true)
            h.send(if (renewal) RenewalStarted else ModeSwitchStarted)
            h.send(AttemptStarted)
            h.sound(2)
            assertEquals(WatchdogState.CONNECTING, h.state, "renewal $renewal")
            h.nowMs += 200
            h.send(PlaybackStarted)
            assertEquals(WatchdogState.CONNECTED, h.state, "renewal $renewal")
            assertTrue(h.effects.isEmpty(), "renewal $renewal")
        }
    }

    @Test
    fun `issue 179 a change of mode whose new session never plays is an outage with the alarm as before`() {
        for (renewal in listOf(false, true)) {
            val h = Harness(playsAtOnce = false)
            h.connectPlaying(continuous = true)
            val since = h.nowMs
            h.send(if (renewal) RenewalStarted else ModeSwitchStarted)
            h.send(AttemptStarted)
            h.sound(1)
            h.dataOnly(3)
            assertEquals(WatchdogState.CONNECTING, h.state, "renewal $renewal")
            h.dataOnly(1)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "renewal $renewal")
            assertEquals(OutageCause.PLAYBACK_NOT_STARTED, h.watchdog.snapshot.cause, "renewal $renewal")
            // Counted from the start of the change, as for one that brings no sound at all.
            h.dataOnly(24)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "renewal $renewal")
            h.dataOnly(1)
            assertEquals(WatchdogState.ALARM, h.state, "renewal $renewal")
            assertEquals(StartAlarm(OutageCause.PLAYBACK_NOT_STARTED, since), h.effects.single(), "renewal $renewal")
        }
    }

    @Test
    fun `issue 179 once played, a wait of the player while connected is no outage, as before`() {
        for (continuous in formats) {
            val h = Harness(playsAtOnce = false)
            h.connectPlaying(continuous)
            // The player waits; its sound still reaches the meter until its output is full.
            h.sound(30)
            h.silence(4)
            assertEquals(WatchdogState.CONNECTED, h.state, "format $continuous")
            h.silence(1)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "format $continuous")
        }
    }

    @Test
    fun `issue 179 after an outage sound the player does not play brings nothing back and the alarm comes on time`() {
        for (continuous in formats) {
            val h = Harness(playsAtOnce = false)
            h.connectPlaying(continuous)
            val lost = h.nowMs
            h.silence(5)
            h.send(AttemptStarted)
            h.sound(1)
            h.dataOnly(28)
            assertEquals(WatchdogState.INTERRUPTED, h.state, "format $continuous")
            // D4: the camera answers, its sound arrives, the player does not play it.
            assertEquals(OutageCause.PLAYBACK_NOT_STARTED, h.watchdog.snapshot.cause, "format $continuous")
            h.dataOnly(1)
            assertEquals(WatchdogState.ALARM, h.state, "format $continuous")
            assertEquals(StartAlarm(OutageCause.PLAYBACK_NOT_STARTED, lost), h.effects.single(), "format $continuous")
            h.dataOnly(60)
            assertEquals(WatchdogState.ALARM, h.state, "format $continuous")
            assertTrue(h.watchdog.snapshot.alarmSounding, "format $continuous")
        }
    }

    @Test
    fun `issue 179 the camera told as not playing gives way to a failure and to an attempt without answer`() {
        val h = Harness(playsAtOnce = false)
        h.connectPlaying(continuous = false)
        h.silence(5)
        h.send(AttemptStarted)
        h.sound(1)
        h.dataOnly(5)
        assertEquals(OutageCause.PLAYBACK_NOT_STARTED, h.watchdog.snapshot.cause)
        h.send(AttemptStarted)
        h.send(AttemptUnanswered)
        assertEquals(OutageCause.CONNECT_TIMEOUT, h.watchdog.snapshot.cause)
        h.send(AttemptStarted)
        h.sound(1)
        h.dataOnly(5)
        assertEquals(OutageCause.PLAYBACK_NOT_STARTED, h.watchdog.snapshot.cause)
        h.send(NetworkLost)
        assertEquals(OutageCause.NETWORK_LOST, h.watchdog.snapshot.cause)
    }

    @Test
    fun `issue 179 a return whose sound was buffered before the player began gives no later alarm`() {
        // Sound at T', the player begins 1.9 s later, then nothing: the alarm comes when it would
        // have come had the player played the sound at once (review of PR 181, L1).
        fun alarmAt(playsAtOnce: Boolean): Long {
            val h = Harness(playsAtOnce = playsAtOnce)
            h.connectPlaying(continuous = true)
            h.silence(5 + 25)
            h.send(AttemptStarted)
            h.nowMs += 3500
            h.send(AudioDecoded)
            h.nowMs += 1900
            h.send(PlaybackStarted)
            while (h.state != WatchdogState.ALARM) {
                h.nowMs += 100
                h.send(Tick)
            }
            return h.nowMs
        }
        assertTrue(alarmAt(playsAtOnce = false) <= alarmAt(playsAtOnce = true))
    }

    @Test
    fun `issue 179 not playing does not outlive its attempt before the first connection`() {
        // Review of PR 181, N2: sound without playing, then the camera goes off.
        for (unanswered in listOf(true, false)) {
            val h = Harness(playsAtOnce = false)
            h.startWith(continuous = true)
            h.silence(5)
            h.send(AttemptStarted)
            h.sound(3)
            assertEquals(OutageCause.PLAYBACK_NOT_STARTED, h.watchdog.snapshot.cause, "unanswered $unanswered")
            // A new attempt alone changes nothing: its own sound may still come.
            h.send(AttemptStarted)
            assertEquals(OutageCause.PLAYBACK_NOT_STARTED, h.watchdog.snapshot.cause, "unanswered $unanswered")
            val now = if (unanswered) OutageCause.CONNECT_TIMEOUT else OutageCause.PLAYER_ERROR
            h.send(if (unanswered) AttemptUnanswered else PlayerError)
            assertEquals(now, h.watchdog.snapshot.cause, "unanswered $unanswered")
            h.silence(25)
            assertEquals(listOf<WatchdogEffect>(ReportStartFailure(now)), h.effects, "unanswered $unanswered")
        }
    }

    @Test
    fun `issue 179 a return healthy long enough completes with the first sound once the player plays`() {
        val h = Harness(playsAtOnce = false)
        h.connectPlaying(continuous = true)
        h.silence(5)
        h.send(AttemptStarted)
        h.sound(4)
        assertEquals(WatchdogState.INTERRUPTED, h.state, "not played yet")
        h.nowMs += 500
        h.send(PlaybackStarted)
        assertEquals(WatchdogState.INTERRUPTED, h.state, "the beginning alone completes nothing")
        h.send(AudioDecoded)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }

    @Test
    fun `issue 179 a return whose sound lapses as the player begins gives no later alarm than before`() {
        // Review of PR 181, L2: healthy for the stabilisation time on buffered sound, the player
        // begins, and then nothing comes. Before, the return was connected with its sound.
        fun alarmAt(playsAtOnce: Boolean): Long {
            val h = Harness(playsAtOnce = playsAtOnce)
            h.connectPlaying(continuous = true)
            h.silence(5 + 20)
            h.send(AttemptStarted)
            h.sound(3)
            h.nowMs += 1900
            h.send(PlaybackStarted)
            while (h.state != WatchdogState.ALARM) {
                h.nowMs += 100
                h.send(Tick)
            }
            return h.nowMs
        }
        assertTrue(alarmAt(playsAtOnce = false) <= alarmAt(playsAtOnce = true))
    }

    @Test
    fun `issue 179 brief sound of repeated attempts at the end of the grace period cannot hold the alarm`() {
        // Each attempt brings a moment of sound, buffered, never played: no return can complete,
        // so after the stabilisation time it no longer holds the alarm up.
        for (continuous in formats) {
            val h = Harness(playsAtOnce = false)
            h.connectPlaying(continuous)
            val graceEnd = h.nowMs + 35_000
            h.silence(5 + 28)
            var alarmAt: Long? = null
            repeat(10) {
                h.send(AttemptStarted)
                h.sound(1)
                if (alarmAt == null && h.state == WatchdogState.ALARM) alarmAt = h.nowMs
            }
            val at = checkNotNull(alarmAt) { "format $continuous: no alarm" }
            assertTrue(at <= graceEnd + 3_000, "format $continuous: alarm ${at - graceEnd} ms after the grace period")
            assertEquals(1, h.effects.count { it is StartAlarm }, "format $continuous")
        }
    }

    @Test
    fun `issue 179 a return begins when the player plays the buffered sound`() {
        val h = Harness(playsAtOnce = false)
        h.connectPlaying(continuous = true)
        h.silence(5 + 30)
        assertEquals(WatchdogState.ALARM, h.state)
        h.effects.clear()
        h.send(AttemptStarted)
        h.sound(1)
        h.nowMs += 500
        h.send(PlaybackStarted)
        h.healthy(2)
        assertEquals(WatchdogState.ALARM, h.state, "stabilisation")
        h.healthy(1)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertEquals(StopAlarmSound, h.effects.first())
    }

    @Test
    fun `issue 179 before the player played data carries no return, after it data does as before`() {
        // Not played: the sound alone began a return, the data does not carry it.
        val h = Harness(playsAtOnce = false)
        h.connectPlaying(continuous = false)
        h.silence(5)
        h.send(AttemptStarted)
        h.sound(1)
        h.dataOnly(3)
        h.send(PlaybackStarted)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        // Played: a quiet room, in which the player may wait again, is carried by the data
        // (review of PR 181, L2).
        val g = Harness(playsAtOnce = false)
        g.connectPlaying(continuous = false)
        g.silence(5)
        g.send(AttemptStarted)
        g.send(PlaybackStarted)
        g.sound(1)
        g.dataOnly(2)
        assertEquals(WatchdogState.INTERRUPTED, g.state)
        g.dataOnly(1)
        assertEquals(WatchdogState.CONNECTED, g.state)
        assertTrue(g.effects.isEmpty())
    }

    @Test
    fun `issue 179 a resumed run comes back only once the player plays`() {
        val h = Harness(playsAtOnce = false)
        h.send(Resume(h.nowMs - 10_000))
        h.send(AudioFormatDetected(continuous = true))
        h.sound(10)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.send(PlaybackStarted)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        h.sound(1)
        assertEquals(WatchdogState.CONNECTED, h.state)
        assertTrue(h.effects.isEmpty())
    }
}

/** The events after which the player begins a new session, or none at all (issue #179). */
private val WatchdogEvent.beginsAttempt: Boolean
    get() = this == Start || this is Resume || this == AttemptStarted || this == ModeSwitchStarted || this == RenewalStarted
