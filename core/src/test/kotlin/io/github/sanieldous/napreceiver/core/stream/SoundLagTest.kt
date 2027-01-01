package io.github.sanieldous.napreceiver.core.stream

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SoundLagTest {

    /**
     * A camera sending G.711 (8 kHz) in packets of 20 ms over a link to a player. Times in ms of
     * the phone. [cameraPpm] makes the camera's clock run fast (+) or slow (-) against the phone's.
     * Packets the link does not pass yet wait in [queue], as in the camera's send queue.
     */
    private class Stream(val cameraPpm: Double = 0.0) {
        val lag = SoundLag()
        var nowMs = 10_000L
        var timestamp = 4_294_000_000L
        private var ticks = 0.0
        val queue = ArrayDeque<Long>()

        /** The player's position: Media3 counts it from a base of its own. */
        var positionMs = 123_456L

        /** The camera sends a packet; the link passes [pass] of the waiting ones. */
        private fun packet(pass: Int) {
            nowMs += PACKET_MS
            ticks += PACKET_TICKS * (1 + cameraPpm / 1e6)
            val whole = ticks.toLong()
            ticks -= whole
            timestamp = (timestamp + whole) and 0xFFFF_FFFFL
            queue.addLast(timestamp)
            repeat(minOf(pass, queue.size)) { lag.audioPacket(nowMs, queue.removeFirst(), CLOCK_HZ) }
        }

        /** [ms] pass, the link passes everything, and the player plays at [speed] (0: it waits). */
        fun run(ms: Long, speed: Double = 1.0) = repeat((ms / PACKET_MS).toInt()) {
            packet(pass = Int.MAX_VALUE)
            positionMs += (PACKET_MS * speed).toLong()
        }

        /** [ms] pass and nothing arrives; the player waits once its buffer is gone. */
        fun stall(ms: Long) = repeat((ms / PACKET_MS).toInt()) { packet(pass = 0) }

        /** [ms] pass with a link that passes 4 of 5 packets, and the player plays what arrives. */
        fun slowLink(ms: Long) = repeat((ms / PACKET_MS).toInt()) { i ->
            val pass = if (i % 5 == 0) 0 else 1
            packet(pass)
            positionMs += PACKET_MS * pass
        }

        fun measure(): SoundLag.Measure = checkNotNull(lag.measure(nowMs, positionMs))

        /**
         * [ms] pass while the camera's sound is dropped and its picture goes on: nothing arrives,
         * the player's position stands, and a measure each second sees that. Then the sound comes
         * back and Media3 resyncs the position past the gap.
         */
        fun dropSound(ms: Long, eachSecond: (SoundLag.Measure) -> Unit) {
            repeat((ms / PACKET_MS).toInt()) { i ->
                packet(pass = 0)
                queue.clear()
                if ((i + 1) % (1_000 / PACKET_MS).toInt() == 0) eachSecond(measure())
            }
            positionMs += ms
        }

        companion object {
            const val PACKET_MS = 20L
            const val CLOCK_HZ = 8_000
            const val PACKET_TICKS = 160
        }
    }

    @Test
    fun `nothing to measure before the first packet`() {
        assertNull(SoundLag().measure(1_000, 0))
    }

    @Test
    fun `a stream that flows has no lag, also across the wrap of the RTP timestamps`() {
        val s = Stream()
        // From 120.9 s below 2^32: across the wrap and 59 s beyond it.
        repeat(180) {
            s.run(1_000)
            val m = s.measure()
            assertEquals(0, m.heldMs)
            assertEquals(0, m.networkMs)
        }
    }

    @Test
    fun `held sound after a stall is measured, and playing faster wins it back`() {
        val s = Stream()
        s.run(5_000)
        s.measure()
        // The link stalls for 4 s, the player waits; then the backlog arrives at once.
        s.stall(4_000)
        s.run(Stream.PACKET_MS)
        val held = s.measure().heldMs
        assertTrue(held in 3_900..4_100, "held $held")
        // At 1.1, 0.1 s is won back per second.
        repeat(10) {
            s.run(1_000, speed = 1.1)
            s.measure()
        }
        val after = s.measure().heldMs
        assertTrue(after in held - 1_100..held - 900, "held $after after 10 s at 1.1")
        assertEquals(0, s.measure().networkMs)
    }

    @Test
    fun `a link slower than the stream shows as network lag, not as held sound`() {
        val s = Stream()
        s.run(5_000)
        s.measure()
        repeat(20) {
            s.slowLink(1_000)
            s.measure()
        }
        val m = s.measure()
        assertTrue(m.networkMs in 3_800..4_200, "network ${m.networkMs}")
        assertTrue(m.heldMs < 300, "held ${m.heldMs}")
    }

    @Test
    fun `a delay of the network that stays is forgotten after the window`() {
        val lag = SoundLag()
        var now = 0L
        var timestamp = 0L
        var position = 0L
        fun second() {
            repeat(50) {
                now += 20
                timestamp += 160
                lag.audioPacket(now, timestamp, 8_000)
                position += 20
            }
            lag.measure(now, position)
        }
        repeat(5) { second() }
        // From now on every packet arrives 1.5 s after it was sent, not at once; the player waits once.
        now += 1_500
        repeat(5) { second() }
        val during = checkNotNull(lag.measure(now, position))
        assertEquals(1_500, during.networkMs)
        assertEquals(0, during.heldMs)
        repeat(31) { second() }
        assertEquals(0, checkNotNull(lag.measure(now, position)).networkMs)
    }

    @Test
    fun `a camera clock off by 100 ppm either way adds no network lag over a night`() {
        for (ppm in listOf(-100.0, 100.0)) {
            val s = Stream(cameraPpm = ppm)
            repeat(12 * 3600) {
                s.run(1_000)
                if (it % 10 == 0) s.measure()
            }
            assertTrue(s.measure().networkMs < 50, "$ppm ppm: ${s.measure()}")
        }
    }

    @Test
    fun `sound that stops while the picture goes on and comes back is neither held nor network lag`() {
        // StreamFormatsE2eTest L16 and OutageE2eTest #301 in CI run 51568341982: the position
        // stood while no sound came, the measure counted the standing time as held (2 to 16 s,
        // catching up and a reconnect), and the jump of the media time at the return counted as
        // network lag.
        val s = Stream()
        s.run(10_000)
        s.measure()
        s.dropSound(20_000) { m ->
            assertTrue(m.heldMs <= 20, "held ${m.heldMs} while no sound comes")
            assertTrue(m.networkMs <= 20, "network ${m.networkMs} while no sound comes")
        }
        repeat(15) {
            s.run(1_000)
            val m = s.measure()
            assertTrue(m.heldMs <= 20, "held ${m.heldMs} after the sound came back")
            assertTrue(m.networkMs <= 20, "network ${m.networkMs} after the sound came back")
        }
    }

    @Test
    fun `held sound does not grow while nothing arrives, and a stall after it is still measured`() {
        val s = Stream()
        s.run(5_000)
        s.measure()
        // A stall the player waits through: the measures during it stay where they were.
        repeat(4) {
            s.stall(1_000)
            assertTrue(s.measure().heldMs <= 20, "held during the stall")
        }
        s.run(Stream.PACKET_MS)
        val held = s.measure().heldMs
        assertTrue(held in 3_900..4_100, "held $held once the backlog arrived")
    }

    @Test
    fun `a reordered packet adds nothing`() {
        val s = Stream()
        s.run(5_000)
        val before = s.measure()
        s.lag.audioPacket(s.nowMs, (s.timestamp - 10 * Stream.PACKET_TICKS) and 0xFFFF_FFFFL, Stream.CLOCK_HZ)
        assertEquals(before, s.measure())
    }

    /**
     * A player that starts late: G.711 packets of 20 ms flow from the first on, the player begins
     * to play only after [startMs], from the first sample, and holds what arrived meanwhile for
     * good. [cap] is the most it loads (Media3: 3 s); the rest waits in its RTP queue.
     */
    internal class SlowStart(
        startMs: Long,
        val cap: Long = 3_000,
        /** The picture lags or is missing: Media3's buffered duration reads 0 (run 51443274695). */
        val pictureLate: Boolean = false,
        /** The sound at the level tap is counted (PCM 16 bit). */
        val tap: Boolean = false,
    ) {
        val lag = SoundLag()
        var nowMs = 50_000L
        private var mediaMs = 0L
        private var timestamp = 4_294_900_000L
        private var playedMs = 0L
        private var playedExact = 0.0

        /** Media3's position: a base of its own plus what was played. */
        val positionMs get() = 777_000L + playedMs
        val bufferedMs get() = if (pictureLate) 0 else minOf(mediaMs - playedMs, cap)

        /** The tap runs ahead of what was heard by the audio track's buffer. */
        val tapMs get() = minOf(playedMs + 200, mediaMs)

        init {
            packets(startMs, speed = 0.0)
        }

        /** [ms] pass with packets as sent; the player plays at [speed] (0: not yet). */
        fun packets(ms: Long, speed: Double = 1.0, arrive: Boolean = true) = repeat((ms / 20).toInt()) {
            nowMs += 20
            if (arrive) {
                mediaMs += 20
                timestamp = (timestamp + 160) and 0xFFFF_FFFFL
                lag.audioPacket(nowMs, timestamp, 8_000)
            }
            playedExact = minOf(mediaMs.toDouble(), playedExact + 20 * speed)
            playedMs = playedExact.toLong()
        }

        /** [ms] of media that waited in the camera's queue arrive at once. */
        fun burst(ms: Long) = repeat((ms / 20).toInt()) {
            mediaMs += 20
            timestamp = (timestamp + 160) and 0xFFFF_FFFFL
            lag.audioPacket(nowMs, timestamp, 8_000)
        }

        fun measure() = checkNotNull(lag.measure(nowMs, positionMs, bufferedMs, if (tap) tapMs else null))
    }

    /**
     * Probe of run 51410251556: a slow start leaves the player up to 1.97 s behind for good. The
     * session's emptiest buffer is that delay, so without the buffered duration nothing counts;
     * with it the whole start delay is held sound, and playing faster wins it back.
     */
    @Test
    fun `a slow start counts as held sound, and playing faster wins it back`() {
        val s = SlowStart(startMs = 2_000)
        s.packets(5_000)
        assertEquals(0, checkNotNull(s.lag.measure(s.nowMs, s.positionMs)).heldMs, "without the buffered duration")
        val held = s.measure().heldMs
        assertTrue(held in 1_950..2_050, "held $held")
        assertEquals(0, s.measure().networkMs)
        s.packets(10_000, speed = 1.1)
        val after = s.measure().heldMs
        assertTrue(after in held - 1_100..held - 900, "held $after after 10 s at 1.1")
    }

    /**
     * Probe of run 51410251556, end to end in `core`: a start 1.97 s late is caught up at 1.1 down
     * to 0.5 s within 15 s, without a reconnect, and the speed is normal again after it.
     */
    @Test
    fun `a slow start is caught up without a reconnect`() {
        val s = SlowStart(startMs = 1_970)
        val control = LagControl()
        var speed = 1f
        var caughtUpAt = -1L
        var reconnects = 0
        for (second in 1..40L) {
            s.packets(1_000, speed = speed.toDouble())
            val step = control.update(s.nowMs, s.measure(), standing = true, mayReconnect = true)
            if (step.reconnect) reconnects++
            if (speed > 1f && step.speed == 1f && caughtUpAt < 0) caughtUpAt = second
            speed = step.speed
        }
        assertEquals(0, reconnects)
        assertEquals(1f, speed)
        assertTrue(caughtUpAt in 14..17, "caught up after $caughtUpAt s")
        assertTrue(s.measure().heldMs <= 600, "${s.measure()}")
    }

    /**
     * Probe of run 51443274695 (API 33): a start 1.0 s late, then the player plays 6 % slow for
     * 20 s while packets arrive on time (the emulator's audio output), 1.2 s more. Both count as
     * held sound: without catching up the player holds 2.2 s, which starts it; with it, the lag
     * ends at 0.5 s or less once the output runs on time again, without a reconnect.
     */
    @Test
    fun `a start lag and a slow output add up, and catching up wins both back`() {
        val alone = SlowStart(startMs = 1_000)
        repeat(20) { alone.packets(1_000, speed = 0.94) }
        val held = alone.measure().heldMs
        assertTrue(held in 2_100..2_300, "held $held")
        assertEquals(LagControl.CATCH_UP_SPEED, LagControl().update(alone.nowMs, alone.measure(), standing = true, mayReconnect = true).speed)

        val s = SlowStart(startMs = 1_000)
        val control = LagControl()
        var speed = 1f
        var caughtUp = false
        var reconnects = 0
        for (second in 1..60) {
            val output = if (second <= 20) 0.94 else 1.0
            s.packets(1_000, speed = speed * output)
            val step = control.update(s.nowMs, s.measure(), standing = true, mayReconnect = true)
            if (step.speed > 1f) caughtUp = true
            if (step.reconnect) reconnects++
            speed = step.speed
        }
        assertTrue(caughtUp, "catching up started")
        assertEquals(0, reconnects)
        assertTrue(s.measure().heldMs <= 600, "${s.measure()}")
    }

    /**
     * Probe of run 51443274695: while the picture lags, Media3's buffered duration reads 0 and
     * says nothing. The sound at the level tap still shows the start delay, less the audio track's
     * buffer, and it stays known after the first seconds.
     */
    @Test
    fun `a slow start counts also while the picture lags, from the sound at the tap`() {
        val blind = SlowStart(startMs = 2_000, pictureLate = true)
        blind.packets(5_000)
        assertEquals(0, blind.measure().heldMs, "without the tap")
        val s = SlowStart(startMs = 2_000, pictureLate = true, tap = true)
        s.packets(5_000)
        assertTrue(s.measure().heldMs in 1_750..1_850, "${s.measure()}")
        // Later, past the anchor, the tap is no longer read, and the measure keeps its base.
        s.packets(60_000)
        assertTrue(s.measure().heldMs in 1_750..1_850, "${s.measure()}")
    }

    /**
     * A stream with sound alone: Media3's buffered duration is the sound's own, and the tap agrees,
     * less the audio track's buffer after the tap (200 ms here), which playing faster cannot drain.
     */
    @Test
    fun `a slow start of a stream without picture counts by either measure`() {
        val byPosition = SlowStart(startMs = 1_500)
        byPosition.packets(5_000)
        assertTrue(byPosition.measure().heldMs in 1_450..1_550, "${byPosition.measure()}")
        val withTap = SlowStart(startMs = 1_500, tap = true)
        withTap.packets(5_000)
        assertTrue(withTap.measure().heldMs in 1_250..1_350, "${withTap.measure()}")
        assertTrue(withTap.measure().byPositionMs in 1_450..1_550, "${withTap.measure()}")
        // The tap alone, as for a player that tells no buffered duration.
        val s = SlowStart(startMs = 1_500, pictureLate = true, tap = true)
        s.packets(5_000)
        assertTrue(s.measure().heldMs in 1_250..1_550, "${s.measure()}")
    }

    /** The buffered duration stops at what Media3 loads (3 s); the rest of a backlog still counts. */
    @Test
    fun `a backlog beyond what the player loads still counts in full`() {
        val s = SlowStart(startMs = 1_000)
        s.packets(5_000)
        assertTrue(s.measure().heldMs in 950..1_050, "${s.measure()}")
        // The link stalls for 4 s; the player plays its buffer of 1 s and waits 3 s. Then the
        // backlog of 4 s arrives at once: 4 s behind, of which the player loads 3 s.
        s.packets(4_000, arrive = false)
        s.burst(4_000)
        val m = s.measure()
        assertEquals(3_000, s.bufferedMs)
        assertTrue(m.heldMs in 3_950..4_050, "$m")
    }

    /** The buffered duration is never more than arrived, so it never makes the lag larger than it is. */
    @Test
    fun `a stream that started at once has no lag with the buffered duration either`() {
        val s = SlowStart(startMs = 0)
        repeat(60) {
            s.packets(1_000)
            assertEquals(0, s.measure().heldMs)
        }
    }

    /**
     * Review of #309 (24.12.2026): a session at the level of packets, to check that the measure
     * of held sound is never too small for sound that waits before the output, and too large in
     * none of the ways that make on-time sound stutter. G.711 packets of 20 ms from the camera go
     * through a link that passes [linkShare] of them (the rest wait in the network) and may lose
     * some; arrived packets wait in the player's queue, from which the output takes them into its
     * track buffer of 200 ms (the level tap counts what goes there) and plays them at the speed set.
     * The player waits once its queue runs dry, until 250 ms are there again. Its position is the
     * media time of what it plays (Media3 follows a jump of the media time); [lateMs] makes the
     * output report it that much late (the API 33 image, phones with a bad timestamp).
     */
    internal class Packets(
        private val lateMs: Long = 0,
        firstTimestamp: Long = 1_000_000L,
        private val tapCounts: Boolean = true,
    ) {
        val lag = SoundLag()
        var nowMs = 200_000L
        private var timestamp = firstTimestamp
        private var mediaMs = 0L
        private val network = ArrayDeque<Long>()
        private val queue = ArrayDeque<Long>()
        private var trackMs = 0.0
        private var playingMediaMs = 0.0
        private var tapMs = 0L
        private var linkCredit = 0.0
        private var skipFirstMs = 0L
        private var sentMs = 0L
        private var trackEndMediaMs: Long? = null
        var waiting = true
        var underruns = 0
        var dryCalls = mutableListOf<Boolean>()

        /** Sound that waits before the output: what a faster speed can win back. */
        val waitingMs get() = queue.size * 20L

        /** The player starts playing only from this much media after the first packet. */
        fun startAt(ms: Long) {
            skipFirstMs = ms
        }

        /** The camera's media clock jumps by [ms] (a changed description), the player follows. */
        fun jump(ms: Long) {
            timestamp = (timestamp + ms * 8) and 0xFFFF_FFFFL
            mediaMs += ms
        }

        /**
         * [ms] pass. [linkShare] of the packets get through, [lose] loses every packet that gets
         * through, [speed] is the speed set; [onDry] is called when the player begins to wait while
         * it catches up, as the service does.
         */
        fun run(ms: Long, speed: Float = 1f, linkShare: Double = 1.0, lose: Boolean = false, onDry: (() -> Unit)? = null) =
            repeat((ms / 20).toInt()) {
                nowMs += 20
                timestamp = (timestamp + 160) and 0xFFFF_FFFFL
                mediaMs += 20
                sentMs += 20
                network.addLast(timestamp)
                val media = mediaMs
                val sent = sentMs
                linkCredit += linkShare
                while (linkCredit >= 1 && network.isNotEmpty()) {
                    linkCredit -= 1
                    val stamp = network.removeFirst()
                    if (lose) continue
                    lag.audioPacket(nowMs, stamp, 8_000)
                    val packetMedia = media - network.size * 20L
                    if (sent - network.size * 20L > skipFirstMs) queue.addLast(packetMedia)
                }
                if (network.isEmpty()) linkCredit = minOf(linkCredit, 1.0)
                if (waiting) {
                    if (queue.size * 20 >= 250) waiting = false
                    return@repeat
                }
                // The output takes from the queue into its track and plays 20 ms of output.
                while (trackMs < 200 && queue.isNotEmpty()) {
                    val packet = queue.removeFirst()
                    val end = trackEndMediaMs
                    if (end == null || trackMs <= 0) {
                        playingMediaMs = packet - 20.0
                    } else if (abs(packet - 20 - end) > 200) {
                        // Media3 resyncs its position past 200 ms: a jump of the media time.
                        playingMediaMs += packet - 20 - end
                    }
                    trackEndMediaMs = packet
                    trackMs += 20
                    tapMs += 20
                }
                val played = minOf(trackMs, 20.0 * speed)
                trackMs -= played
                playingMediaMs += played
                if (trackMs <= 0 && queue.isEmpty()) {
                    waiting = true
                    underruns++
                    if (speed > 1f && onDry != null) onDry()
                }
            }

        fun measure(): SoundLag.Measure? {
            if (waiting) return null
            val position = 900_000L + playingMediaMs.toLong() - lateMs
            val buffered = waitingMs + trackMs.toLong() + lateMs
            return lag.measure(nowMs, position, buffered, if (tapCounts) tapMs else null)
        }
    }

    /** Run [p] with the lag control for [seconds], as the service does once a second. */
    private fun control(p: Packets, seconds: Int, linkShare: (Int) -> Double = { 1.0 }): Triple<List<Int>, List<Int>, Float> {
        val control = LagControl()
        var speed = 1f
        val catchUps = mutableListOf<Int>()
        val reconnects = mutableListOf<Int>()
        for (second in 1..seconds) {
            p.run(1_000, speed, linkShare(second)) { p.dryCalls += p.lag.playerRanDry(p.nowMs) }
            val step = control.update(p.nowMs, p.measure(), standing = true, mayReconnect = true)
            if (step.speed > speed) catchUps += second
            if (step.reconnect) reconnects += second
            speed = step.speed
        }
        return Triple(catchUps, reconnects, speed)
    }

    /** The measure where it can be read, and the truth: sound that waits before the output. */
    private fun assertNeverTooSmall(p: Packets, case: String) {
        val m = checkNotNull(p.measure()) { "$case: the player waits" }
        assertTrue(m.heldMs >= p.waitingMs - 60, "$case: held ${m.heldMs} ms, waiting ${p.waitingMs} ms: $m")
    }

    @Test
    fun `held by the tap is never too small, also across lost packets, a later start, a jump and the wrap`() {
        // A real lag of 2 s before the output, in each case.
        val lost = Packets()
        lost.run(2_000)
        lost.run(500, lose = true)
        lost.run(5_000)
        lost.run(2_000, linkShare = 0.0)
        lost.run(2_000, linkShare = 2.0)
        assertNeverTooSmall(lost, "lost packets")

        val later = Packets()
        later.startAt(1_000)
        later.run(3_000)
        later.run(2_000, linkShare = 0.0)
        later.run(2_000, linkShare = 2.0)
        assertNeverTooSmall(later, "a later start point")

        for (jumpMs in listOf(10_000L, -10_000L)) {
            val jumped = Packets()
            jumped.run(3_000)
            jumped.run(2_000, linkShare = 0.0)
            jumped.run(2_000, linkShare = 2.0)
            jumped.jump(jumpMs)
            jumped.run(5_000)
            assertNeverTooSmall(jumped, "a jump of $jumpMs ms")
            val m = checkNotNull(jumped.measure())
            assertTrue(m.networkMs < 200, "a jump of $jumpMs ms is no network lag: $m")
            assertTrue(m.heldMs <= jumped.waitingMs + 300, "a jump of $jumpMs ms adds no held sound: $m, waiting ${jumped.waitingMs}")
        }

        val wrap = Packets(firstTimestamp = 0xFFFF_FFFFL - 8_000 * 2)
        wrap.run(3_000)
        wrap.run(2_000, linkShare = 0.0)
        wrap.run(2_000, linkShare = 2.0)
        assertNeverTooSmall(wrap, "the wrap of the timestamps")

        val beforeTap = Packets(tapCounts = false)
        beforeTap.run(3_000)
        beforeTap.run(2_000, linkShare = 0.0)
        beforeTap.run(2_000, linkShare = 2.0)
        assertNeverTooSmall(beforeTap, "no count at the tap yet")
    }

    /**
     * A link too slow for the stream: packets arrive late and wait in the network. Neither measure
     * counts that as held (the player's queue is not longer for it), the network part does, and
     * the total = held + network still reconnects the session.
     */
    @Test
    fun `a link too slow for the stream is network lag, and the session still reconnects`() {
        val p = Packets()
        p.run(5_000)
        val (catchUps, reconnects, _) = control(p, 60) { second -> if (second <= 40) 0.5 else 1.0 }
        assertEquals(emptyList(), catchUps, "nothing held to catch up")
        assertTrue(reconnects.isNotEmpty(), "the session reconnects: $reconnects")
    }

    /**
     * The output reports its position late while the sound is on time (review of #309): before,
     * from 1.3 s the app caught up for good and the player ran dry every few seconds, and from
     * 2.5 s it also reconnected three times and said the sound was delayed. With the tap it does
     * nothing. Where the tap does not count, the backstop ends it at the first wait.
     */
    @Test
    fun `an output that reports its position late makes no catching up`() {
        for (late in listOf(1_100L, 1_300L, 2_500L)) {
            val p = Packets(lateMs = late)
            val (catchUps, reconnects, _) = control(p, 600)
            assertEquals(emptyList(), catchUps, "$late ms late, tap")
            assertEquals(emptyList(), reconnects, "$late ms late, tap")
            assertEquals(0, p.underruns, "$late ms late, tap: the player never waits")

            val blind = Packets(lateMs = late, tapCounts = false)
            val (blindCatchUps, blindReconnects, speed) = control(blind, 600)
            assertTrue(blindCatchUps.size <= 1, "$late ms late, no tap: $blindCatchUps")
            assertEquals(emptyList(), blindReconnects, "$late ms late, no tap")
            assertTrue(blind.underruns <= 1, "$late ms late, no tap: ${blind.underruns} waits")
            assertEquals(1f, speed)
        }
    }

    /**
     * The backstop must not take away a real lag: a short hold of the network while the player
     * catches up 3 s, long enough to run its queue dry, is explained by the gap in the data, so
     * the measure is kept, and the backlog that arrives after the hold is caught up.
     */
    @Test
    fun `a hold of the network while catching up does not count as running dry`() {
        val p = Packets(tapCounts = false)
        p.run(3_000)
        p.run(3_000, linkShare = 0.0)
        p.run(3_000, linkShare = 2.0)
        val control = LagControl()
        var speed = 1f
        var caughtUpAt: Int? = null
        for (second in 1..120) {
            // At 10 s into catching up the link holds 2.5 s, longer than what is left in the queue.
            val share = if (second in 11..13) 0.0 else if (second in 14..16) 1.9 else 1.0
            p.run(1_000, speed, share) { p.dryCalls += p.lag.playerRanDry(p.nowMs) }
            val step = control.update(p.nowMs, p.measure(), standing = true, mayReconnect = true)
            if (speed > 1f && step.speed == 1f && caughtUpAt == null) caughtUpAt = second
            speed = step.speed
        }
        assertTrue(p.dryCalls.isNotEmpty(), "the hold ran the queue dry while catching up")
        assertTrue(p.dryCalls.none { it }, "a wait the gap explains is not a dry run: ${p.dryCalls}")
        assertTrue(checkNotNull(caughtUpAt) { "caught up" } > 16, "caught up at $caughtUpAt s, after the backlog")
        assertTrue(p.waitingMs <= 600, "the real lag is won back: ${p.waitingMs} ms")
    }

    /** Where the tap counts and still held sound, a wait is not the queue running dry (the picture, say). */
    @Test
    fun `a wait with sound before the tap is not a dry run`() {
        val p = Packets()
        p.run(3_000)
        p.run(2_000, linkShare = 0.0)
        p.run(2_000, linkShare = 2.0)
        checkNotNull(p.measure())
        assertFalse(p.lag.playerRanDry(p.nowMs))
    }

    /** Review of #309 (mutation run): the smaller figure counts also where it is the position's. */
    @Test
    fun `held is the position's figure where the tap counts more`() {
        val s = Stream()
        repeat(15) {
            s.run(1_000)
            s.measure()
        }
        // The tap 3 s behind the newest media (sound lost under 1 s inflates it so), the position on time.
        val media = 15_000L - Stream.PACKET_MS
        val m = checkNotNull(s.lag.measure(s.nowMs, s.positionMs, null, media - 3_000))
        assertTrue(m.byTapMs!! in 2_900..3_100, "by the tap: $m")
        assertTrue(m.heldMs <= 20, "held is the smaller, the position's: $m")
    }

    /**
     * Review of #309 (mutation run): a step back of the media clock of 1 s or more is a jump, not a
     * reordered packet, and it moves the network window with it, so that it adds neither network
     * lag nor held sound. Media3 moves the position back with it.
     */
    @Test
    fun `a jump back of the media clock of 2 s or 10 s adds no lag`() {
        for (jumpMs in listOf(2_000L, 10_000L)) {
            val s = Stream()
            repeat(10) {
                s.run(1_000)
                s.measure()
            }
            s.timestamp = (s.timestamp - jumpMs * Stream.CLOCK_HZ / 1_000) and 0xFFFF_FFFFL
            s.positionMs -= jumpMs
            // Past the jump: a step back taken for a reordered packet would hold the newest packet
            // until the media time passed it again, and count the difference as network lag then.
            repeat(3) { second ->
                s.run(1_000)
                val m = s.measure()
                assertTrue(m.networkMs <= 20, "a jump back of $jumpMs ms is no network lag, ${second + 1} s after: $m")
                assertTrue(m.heldMs <= 20, "a jump back of $jumpMs ms is no held sound, ${second + 1} s after: $m")
            }
        }
    }

    /** Review of #309 (mutation run): the backstop fires only with all its conditions, and then counts the error. */
    @Test
    fun `the backstop needs packets without a gap and little before the tap, and then takes the position's error out`() {
        fun lateSession(): Stream = Stream().apply {
            repeat(5) {
                run(1_000)
                measure()
            }
            // The output now reports its position 2 s late.
            positionMs -= 2_000
            run(Stream.PACKET_MS)
            assertTrue(measure().heldMs in 1_950..2_050, "by the position: ${measure()}")
        }
        val dry = lateSession()
        assertTrue(dry.lag.playerRanDry(dry.nowMs), "all conditions met")
        dry.run(1_000)
        assertTrue(dry.measure().heldMs <= 40, "the error is out: ${dry.measure()}")

        val gap = lateSession()
        gap.stall(400)
        gap.run(Stream.PACKET_MS)
        gap.measure()
        assertFalse(gap.lag.playerRanDry(gap.nowMs), "a gap of 400 ms explains the wait")

        val tap = lateSession()
        val media = 5_000L
        checkNotNull(tap.lag.measure(tap.nowMs, tap.positionMs, null, media - 1_000))
        assertFalse(tap.lag.playerRanDry(tap.nowMs), "1 s waits before the tap")
    }

    /**
     * Review of #309: ordinary jitter (up to 150 ms) and a sender that holds 400 ms every 3 s, for
     * 10 min, with a player that plays on 600 ms behind: never catching up, never a reconnect.
     */
    @Test
    fun `jitter and bursts of the sender neither catch up nor reconnect`() {
        val lag = SoundLag()
        val control = LagControl()
        val random = kotlin.random.Random(7)
        var nowMs = 0L
        var timestamp = 1_000L
        var lastArrivalMs = 0L
        val pending = ArrayDeque<Pair<Long, Long>>()
        var catchUps = 0
        var reconnects = 0
        var mostTotal = 0L
        var mostHeld = 0L
        for (i in 1..10 * 60 * 50) {
            nowMs += 20
            timestamp += 160
            val burst = if (i % 150 < 20) (20 - i % 150) * 20L else 0
            // In order, as over TCP.
            lastArrivalMs = maxOf(lastArrivalMs, nowMs + random.nextLong(0, 150) + burst)
            pending.addLast(lastArrivalMs to timestamp)
            while (pending.isNotEmpty() && pending.first().first <= nowMs) {
                val (arrival, stamp) = pending.removeFirst()
                lag.audioPacket(arrival, stamp, 8_000)
            }
            if (i % 50 == 0) {
                val m = lag.measure(nowMs, 500_000L + nowMs - 600, null, null) ?: continue
                val step = control.update(nowMs, m, standing = true, mayReconnect = true)
                if (step.speed > 1f) catchUps++
                if (step.reconnect) reconnects++
                if (i > 50 * 30) {
                    mostTotal = maxOf(mostTotal, m.totalMs)
                    mostHeld = maxOf(mostHeld, m.heldMs)
                }
            }
        }
        assertEquals(0, catchUps, "no catching up: held at most $mostHeld ms")
        assertEquals(0, reconnects, "no reconnect: total at most $mostTotal ms")
        assertTrue(mostTotal < LagControl.BEHIND_MS, "total at most $mostTotal ms")
    }

    /**
     * Review of #309: a real lag of 3 s before the output on an output that also reports its
     * position 1.3 s late. The real lag is caught up once, the late position is not, and the
     * player does not run dry for it; without the tap the backstop ends it at the first wait.
     */
    @Test
    fun `a real lag on an output that reports its position late is caught up, and only it`() {
        val stall = { second: Int -> if (second in 6..8) 0.0 else if (second in 9..11) 2.0 else 1.0 }
        val p = Packets(lateMs = 1_300)
        val (catchUps, reconnects, speed) = control(p, 120, stall)
        assertEquals(1, catchUps.size, "one catching up: $catchUps")
        assertEquals(emptyList(), reconnects)
        assertEquals(1f, speed)
        assertTrue(p.waitingMs <= 600, "the real lag is won back: ${p.waitingMs} ms")
        assertTrue(p.underruns <= 1, "only the stall ran the player dry: ${p.underruns}")

        val blind = Packets(lateMs = 1_300, tapCounts = false)
        val (blindCatchUps, blindReconnects, blindSpeed) = control(blind, 120, stall)
        assertTrue(blindCatchUps.size in 1..2, "no tap: $blindCatchUps")
        assertEquals(emptyList(), blindReconnects)
        assertEquals(1f, blindSpeed)
        assertTrue(blind.waitingMs <= 600, "no tap, the real lag is won back: ${blind.waitingMs} ms")
        assertTrue(blind.underruns <= 2, "no tap: the stall and at most one dry run: ${blind.underruns}")
    }

    @Test
    fun `a new session starts from scratch`() {
        val s = Stream()
        s.run(5_000)
        s.measure()
        s.lag.reset()
        assertNull(s.lag.measure(s.nowMs, s.positionMs))
    }
}

class LagControlTest {

    private fun m(held: Long, network: Long = 0) = SoundLag.Measure(held, network)

    @Test
    fun `catches up from 1,5 s of held sound down to 0,5 s, and not before`() {
        val c = LagControl()
        assertEquals(1f, c.update(0, m(1_400), true, true).speed)
        assertEquals(1.1f, c.update(1_000, m(1_500), true, true).speed)
        assertEquals(1.1f, c.update(2_000, m(900), true, true).speed)
        assertEquals(1f, c.update(3_000, m(500), true, true).speed)
        // Hysteresis: not again until 1.5 s.
        assertEquals(1f, c.update(4_000, m(1_200), true, true).speed)
    }

    @Test
    fun `sound held by the network is not caught up by playing faster`() {
        val c = LagControl()
        assertEquals(1f, c.update(0, m(200, 4_000), true, true).speed)
        // Held under the start, total over it: only held sound starts catching up.
        assertEquals(1f, c.update(1_000, m(800, 4_000), true, true).speed)
        assertEquals(1f, c.update(2_000, m(1_499, 4_000), true, true).speed)
    }

    @Test
    fun `catching up ends at 0,5 s held and not at 0,501 s`() {
        val c = LagControl()
        assertEquals(1.1f, c.update(0, m(1_600), true, true).speed)
        assertEquals(1.1f, c.update(1_000, m(501), true, true).speed)
        assertEquals(1f, c.update(2_000, m(500), true, true).speed)
    }

    @Test
    fun `behind means 2 s or more, for 60 s`() {
        val under = LagControl()
        for (t in 0..120) assertFalse(under.update(t * 1_000L, m(0, 1_999), true, true).reconnect, "1999 ms at $t s")
        val at = LagControl()
        for (t in 0..59) assertFalse(at.update(t * 1_000L, m(0, 2_000), true, true).reconnect, "2000 ms at $t s")
        assertTrue(at.update(60_000, m(0, 2_000), true, true).reconnect)
    }

    @Test
    fun `far behind means 5 s or more, for 10 s`() {
        // Under 60 s, so that the rule of 2 s does not come in.
        val under = LagControl()
        for (t in 0..58) assertFalse(under.update(t * 1_000L, m(0, 4_999), true, true).reconnect, "4999 ms at $t s")
        val at = LagControl()
        for (t in 0..9) assertFalse(at.update(t * 1_000L, m(0, 5_000), true, true).reconnect, "5000 ms at $t s")
        assertTrue(at.update(10_000, m(0, 5_000), true, true).reconnect)
    }

    /**
     * Review of #309: a reconnect that is due waits for a tick at which data and sound arrived,
     * with its times kept: no session that stalls for a moment, and none of a camera that sends no
     * sound in silence (F19a), is replaced by one that would have to bring its sound in time.
     */
    @Test
    fun `a due reconnect waits for a tick at which data and sound arrive`() {
        val c = LagControl()
        for (t in 0..9) assertFalse(c.update(t * 1_000L, m(6_000), true, true, flowing = true).reconnect)
        for (t in 10..14) assertFalse(c.update(t * 1_000L, m(6_000), true, true, flowing = false).reconnect, "not flowing at $t s")
        assertTrue(c.update(15_000, m(6_000), true, true, flowing = true).reconnect)
        // The time behind went on while nothing flowed: the reconnect does not start a new 10 s.
        val again = LagControl()
        for (t in 0..9) again.update(t * 1_000L, m(6_000), true, true, flowing = t < 3)
        assertTrue(again.update(10_000, m(6_000), true, true, flowing = true).reconnect)
    }

    @Test
    fun `far behind for 10 s reconnects`() {
        val c = LagControl()
        for (t in 0..9) assertFalse(c.update(t * 1_000L, m(6_000), true, true).reconnect)
        val step = c.update(10_000, m(6_000), true, true)
        assertTrue(step.reconnect)
        assertEquals(1f, step.speed)
    }

    @Test
    fun `behind for 60 s although catching up reconnects`() {
        val c = LagControl()
        for (t in 0..59) assertFalse(c.update(t * 1_000L, m(500, 2_000), true, true).reconnect)
        assertTrue(c.update(60_000, m(500, 2_000), true, true).reconnect)
    }

    @Test
    fun `a moment under the limit starts the time anew`() {
        val c = LagControl()
        for (t in 0..8) c.update(t * 1_000L, m(6_000), true, true)
        c.update(9_000, m(4_000), true, true)
        for (t in 10..19) assertFalse(c.update(t * 1_000L, m(6_000), true, true).reconnect)
        assertTrue(c.update(20_000, m(6_000), true, true).reconnect)
    }

    @Test
    fun `no reconnect while the service may not, and the time starts anew once the stream does not stand`() {
        val c = LagControl()
        for (t in 0..30) assertFalse(c.update(t * 1_000L, m(6_000), true, false).reconnect)
        assertEquals(1f, c.update(31_000, null, false, true).speed)
        // The time starts anew after the stream did not stand.
        assertFalse(c.update(32_000, m(6_000), true, true).reconnect)
    }

    /** A link too slow for the stream: the player waits again and again; the time behind goes on. */
    @Test
    fun `ticks at which the player waits neither end the time behind nor the catching up`() {
        val c = LagControl()
        assertEquals(1.1f, c.update(0, m(6_000), true, true).speed)
        for (t in 1..9) {
            val measure = if (t % 2 == 0) m(6_000) else null
            val step = c.update(t * 1_000L, measure, true, true)
            assertFalse(step.reconnect)
            assertEquals(1.1f, step.speed)
        }
        assertTrue(c.update(10_000, m(6_000), true, true).reconnect)
    }

    @Test
    fun `at most 3 reconnects in 30 min, then the sound is said to be delayed`() {
        val c = LagControl()
        var t = 0L
        val reconnectsAt = mutableListOf<Long>()
        var delayedAt: Long? = null
        while (t < 29 * 60_000L) {
            val step = c.update(t, m(0, 6_000), true, true)
            if (step.reconnect) reconnectsAt += t
            if (step.delayed && delayedAt == null) delayedAt = t
            t += 1_000
        }
        assertEquals(listOf(10_000L, 21_000L, 32_000L), reconnectsAt)
        assertEquals(0, c.reconnectsLeft)
        // After the third, 10 s behind with none left: the notice.
        assertEquals(43_000L, delayedAt)
    }

    @Test
    fun `the notice goes once the sound is under 1,5 s for 10 s, and the bound frees after 30 min`() {
        val c = LagControl()
        var t = 0L
        while (!c.update(t, m(0, 6_000), true, true).delayed) t += 1_000
        for (i in 1..10) {
            t += 1_000
            assertTrue(c.update(t, m(0, 1_000), true, true).delayed, "at $i s")
        }
        t += 1_000
        assertFalse(c.update(t, m(0, 1_000), true, true).delayed)
        // The first reconnect was at 10 s; 30 min later one is free again.
        t = 10_000 + 30 * 60_000L
        var reconnected = false
        for (i in 0..10) {
            if (c.update(t, m(0, 6_000), true, true).reconnect) reconnected = true
            t += 1_000
        }
        assertTrue(reconnected)
    }

    @Test
    fun `the notice ends under 1,5 s and not at 1,5 s, and goes when the connection does not stand`() {
        fun delayedControl(): Pair<LagControl, Long> {
            val c = LagControl()
            var t = 0L
            while (!c.update(t, m(0, 6_000), true, true).delayed) t += 1_000
            return c to t
        }
        val (at, atStart) = delayedControl()
        for (i in 1..30) assertTrue(at.update(atStart + i * 1_000L, m(0, 1_500), true, true).delayed, "1500 ms at $i s")
        val (under, underStart) = delayedControl()
        for (i in 1..10) under.update(underStart + i * 1_000L, m(0, 1_499), true, true)
        assertFalse(under.update(underStart + 11_000, m(0, 1_499), true, true).delayed)
        val (gone, goneStart) = delayedControl()
        assertFalse(gone.update(goneStart + 1_000, null, false, true).delayed)
        assertFalse(gone.update(goneStart + 2_000, m(0, 6_000), true, false).delayed, "and not back at once")
    }

    /**
     * An output that runs slow: the player's position advances [growthMsPerS] ms a second less
     * than the speed it is set to, while G.711 packets of 20 ms arrive on time (the API 33 image,
     * big runs 51523643807 and 51545808032: the lag grows by up to about 90 ms/s with the player
     * ready and no wait). Each session starts with 250 ms of normal buffer; a reconnect is a new
     * session 1 s later. The clock runs on across sessions, the [LagControl] is the run's.
     */
    private class SlowOutput(growthMsPerS: Int) {
        private val rate = 1.0 - growthMsPerS / 1_000.0
        var nowMs = 100_000L
        private var lag = SoundLag()
        private var mediaMs = 0L
        private var played = 0.0
        private var timestamp = 4_294_900_000L

        /** What arrived and is not played yet: the live lag the tests read from the position. */
        val liveLagMs get() = mediaMs - played.toLong()

        init {
            newSession()
        }

        fun newSession() {
            lag = SoundLag()
            mediaMs = 0
            played = 0.0
            nowMs += 1_000
            repeat(250 / 20) { packet() }
        }

        private fun packet() {
            nowMs += 20
            mediaMs += 20
            timestamp = (timestamp + 160) and 0xFFFF_FFFFL
            lag.audioPacket(nowMs, timestamp, 8_000)
        }

        /** A second of packets, played at [speed] on the slow output. */
        fun second(speed: Float) = repeat(50) {
            packet()
            played = minOf(mediaMs.toDouble(), played + 20 * speed * rate)
        }

        fun measure() = checkNotNull(lag.measure(nowMs, 900_000L + played.toLong(), minOf(liveLagMs, 3_000)))
    }

    /** What a run of [minutes] on a [SlowOutput] did. */
    private class SlowRun(
        val catchUpFromS: Long?,
        val reconnectsAtS: List<Long>,
        val delayedFromS: Long?,
        val speedChangesAtS: List<Long>,
        val mostLagMs: Long,
        val lastSpeed: Float,
    )

    private fun slowRun(growthMsPerS: Int, minutes: Int = 60): SlowRun {
        val out = SlowOutput(growthMsPerS)
        val control = LagControl()
        val startMs = out.nowMs
        var speed = 1f
        var catchUpFrom: Long? = null
        var delayedFrom: Long? = null
        val reconnects = mutableListOf<Long>()
        val changes = mutableListOf<Long>()
        var most = 0L
        repeat(minutes * 60) {
            out.second(speed)
            most = maxOf(most, out.liveLagMs)
            val step = control.update(out.nowMs, out.measure(), standing = true, mayReconnect = true)
            val atS = (out.nowMs - startMs) / 1_000
            if (step.speed > 1f && catchUpFrom == null) catchUpFrom = atS
            if (step.delayed && delayedFrom == null) delayedFrom = atS
            if (step.speed != speed) changes += atS
            speed = step.speed
            if (step.reconnect) {
                reconnects += atS
                out.newSession()
            }
        }
        return SlowRun(catchUpFrom, reconnects, delayedFrom, changes, most, speed)
    }

    /** The speed never changes twice within [MIN_SPEED_CHANGE_S]. */
    private fun assertCalm(run: SlowRun, case: String) {
        val tightest = run.speedChangesAtS.zipWithNext { a, b -> b - a }.minOrNull()
        assertTrue(tightest == null || tightest >= MIN_SPEED_CHANGE_S, "$case: speed changes ${run.speedChangesAtS.take(20)}")
    }

    /**
     * Issue #301, review of #309 for the API 33 image: at 1.1x the lag changes by
     * 1.1 * g - 100 ms/s. At 60 ms/s catching up wins it back, and the speed goes to and fro, at
     * most about every 17 s; at 90 ms/s it no longer wins anything (-1 ms/s) and stays at 1.1x
     * with the lag at about 1.5 s; neither reconnects, says the sound is delayed, or lets the lag
     * pass 2 s. The lag control has no way to raise an alarm (a reconnect is a renewal, F5b).
     */
    @Test
    fun `an output slow by 60 or 90 ms a second is caught up and held under 2 s without a reconnect`() {
        for (growth in listOf(60, 90)) {
            val run = slowRun(growth)
            val case = "$growth ms/s: catching up from ${run.catchUpFromS} s, lag at most ${run.mostLagMs} ms, " +
                "reconnects ${run.reconnectsAtS}, ${run.speedChangesAtS.size} changes of speed"
            // Catching up starts once the lag reaches 1.5 s: (1500 - 250) / g seconds.
            val due = (LagControl.CATCH_UP_FROM_MS - 250) / growth
            assertTrue(run.catchUpFromS in due..due + 2, case)
            assertEquals(emptyList(), run.reconnectsAtS, case)
            assertNull(run.delayedFromS, case)
            assertTrue(run.mostLagMs < LagControl.BEHIND_MS, case)
            assertCalm(run, case)
        }
        // At 90 ms/s it stays at 1.1x, held at the threshold.
        val ninety = slowRun(90)
        assertEquals(LagControl.CATCH_UP_SPEED, ninety.lastSpeed, "${ninety.speedChangesAtS}")
        assertTrue(ninety.mostLagMs <= LagControl.CATCH_UP_FROM_MS + 100, "${ninety.mostLagMs}")
    }

    /**
     * At 110 ms/s even 1.1x loses 21 ms/s: the lag passes 2 s and stays there, so after 60 s the
     * app reconnects. At most 3 such reconnects in any 30 min; after the third the home screen
     * says the sound is delayed. No alarm: the lag control only sets the speed, renews the
     * connection or shows the notice.
     */
    @Test
    fun `an output slow by 110 ms a second reconnects at most three times in 30 min, then says so`() {
        val run = slowRun(110)
        val case = "catching up from ${run.catchUpFromS} s, reconnects ${run.reconnectsAtS}, delayed from ${run.delayedFromS} s"
        assertTrue(checkNotNull(run.catchUpFromS, { case }) <= (LagControl.CATCH_UP_FROM_MS - 250) / 110 + 2, case)
        val firstHalfHour = run.reconnectsAtS.filter { it < 30 * 60 }
        assertEquals(LagControl.MAX_RECONNECTS, firstHalfHour.size, case)
        for (at in run.reconnectsAtS) {
            assertTrue(run.reconnectsAtS.count { it in at until at + 30 * 60 } <= LagControl.MAX_RECONNECTS, case)
        }
        val third = firstHalfHour.last()
        assertTrue(checkNotNull(run.delayedFromS, { case }) > third, case)
        assertCalm(run, case)
    }

    /**
     * A session that starts [deficitMs] behind and then plays at exactly 1.000x: the API 33 probe
     * (one slow phase at about 0.90x at the start of each session, Media3 sliding its position to
     * the output's timestamp, then steady; the deficit never made up). Here the deficit is real
     * sound the player holds in its queue, so catching up can win it back.
     */
    private fun deficitRun(deficitMs: Long, minutes: Int = 30): Triple<List<Long>, Int, Long> {
        val s = SoundLagTest.SlowStart(startMs = deficitMs)
        val control = LagControl()
        val startMs = s.nowMs
        var speed = 1f
        val changes = mutableListOf<Long>()
        var reconnects = 0
        repeat(minutes * 60) {
            s.packets(1_000, speed = speed.toDouble())
            val step = control.update(s.nowMs, s.measure(), standing = true, mayReconnect = true)
            if (step.speed != speed) changes += (s.nowMs - startMs) / 1_000
            if (step.reconnect) reconnects++
            speed = step.speed
        }
        return Triple(changes, reconnects, s.measure().heldMs)
    }

    /**
     * Big-run probe on API 33 (24.12.2026): a deficit of 0.5 s or 1.1 s stays below the 1.5 s at
     * which catching up starts, so nothing changes and the sound stays that far behind, within N3.
     * A deficit of 2.5 s is caught up once, in about 20 s, and then the speed stays normal; no
     * reconnect.
     */
    @Test
    fun `a session that starts behind and then runs at 1,000x is caught up once if at all`() {
        for (deficit in listOf(500L, 1_100L)) {
            val (changes, reconnects, heldAtEnd) = deficitRun(deficit)
            assertEquals(emptyList(), changes, "$deficit ms")
            assertEquals(0, reconnects, "$deficit ms")
            assertTrue(heldAtEnd in deficit - 50..deficit + 50, "$deficit ms: held $heldAtEnd ms at the end")
        }
        val (changes, reconnects, heldAtEnd) = deficitRun(2_500)
        assertEquals(2, changes.size, "one catching up and its end: $changes")
        assertTrue(changes[1] - changes[0] in 19L..22L, "caught up in ${changes[1] - changes[0]} s: $changes")
        assertEquals(0, reconnects)
        assertTrue(heldAtEnd <= LagControl.CATCH_UP_UNTIL_MS, "held $heldAtEnd ms at the end")
    }

    private companion object {
        /** Catching up switches no more often than this. */
        const val MIN_SPEED_CHANGE_S = 10L
    }
}
