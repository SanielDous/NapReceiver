package io.github.sanieldous.napreceiver.core.stream

/**
 * N3, decision of 23.12.2026 (issue #301): how far the sound the player plays has fallen behind
 * the camera in this session, measured without trusting the camera's clock against the phone's.
 *
 * Two times are compared, each in the same unit on both sides:
 * - At the connection ([audioPacket], on the thread that reads it): when each packet of the sound
 *   arrived, on the phone's clock, and its media time from the RTP timestamps, counted from the
 *   first packet of the session at the clock rate of the description. Their difference
 *   `arrival - media` is constant while packets arrive as the camera sends them.
 * - At the speaker ([measure], once a tick while the player plays): `now - position`, the
 *   player's position being the media time of the sound it plays now.
 *
 * `(now - position) - (arrival - media)` of the newest packet is the media the player received and
 * has not played yet, plus a constant: Media3 counts its position from a base of its own, which
 * may differ from the first packet (F5b, RTP-Info). The constant is found from what the player says
 * it has loaded and not played (`bufferedMs`, Media3's total buffered duration): the player never
 * loaded more than arrived, so `raw - buffered` is the constant plus what arrived and was not loaded
 * yet (Media3 loads up to 3 s and leaves the rest in its RTP queue), never less than the constant.
 * The smallest such value of the session is taken; it is the constant as soon as the player once
 * had loaded all that arrived. So [heldMs] is all the sound the player holds, never more,
 * also what a slow start left behind for good (the probe of run 51410251556: 0.6 to 1.97 s,
 * depending on how slow the start was), and what a bandwidth shortage leaves behind once the
 * backlog of the network arrived (PR #298: 5.0 s after 20 s at 80 % of the camera's rate, 10.9 s
 * at 50 %).
 *
 * Media3's buffered duration follows the slowest track: while the picture lags behind the sound
 * or is missing, it reads 0 (probe of run 51443274695), and the start delay would hide exactly
 * where the picture is late. So the first [ANCHOR_MS] of a session also take what the player
 * holds from the sound alone: the media time of the newest packet, from the session's first, less
 * the sound of the session that passed the level tap (`tapSoundMs`). The tap runs ahead of the
 * speaker by the audio track's buffer, so this is never too much, unless sound was lost or dropped
 * before it was played; that is why it is taken only at the start, where little can be lost.
 * Without either, the constant goes with the smallest
 * `raw` of the session: then only what came on top of the session's emptiest buffer counts.
 * Media3's buffered duration is the least over picture and sound, so a picture that arrives later
 * than the sound makes [heldMs] smaller, never larger.
 *
 * While the link carries less than the camera sends, the backlog is not with the player but in
 * the camera's or the network's queue: packets arrive later and later against their media time.
 * [networkMs] is how much later than the earliest of the last [NETWORK_WINDOW_MS]: a window and
 * not the whole session, so that a drift between the clocks of camera and phone (100 ppm are
 * 3 ms in 30 s) and a delay of the network that stays the same are not counted for ever.
 *
 * Errors: arrival jitter of the newest packet (a late packet makes both values smaller, never
 * larger, except [networkMs] by the jitter itself), the position (tens of ms), and lost packets,
 * which the audio sink of Media3 1.11.1 makes up for by a jump of the position once the
 * difference passes 200 ms. Together a few hundred ms; the thresholds of [LagControl] are seconds apart.
 * The sound in the audio track's own buffer after the position is outside; it is constant.
 *
 * Thread-safe: [audioPacket] comes from the thread that reads the connection.
 */
public class SoundLag(private val networkWindowMs: Long = NETWORK_WINDOW_MS) {

    /** The difference `arrival - media` of a packet, and the tick it was looked at. */
    private class Sample(val atMs: Long, val offsetMs: Long)

    private var firstTimestamp = NO_TIMESTAMP
    private var lastTimestamp = NO_TIMESTAMP
    private var unwrappedTicks = 0L
    private var newestTicks = Long.MIN_VALUE
    private var clockHz = 0

    /** `arrival - media` of the newest packet; null before the first. */
    private var newestOffsetMs: Long? = null
    private var smallestRawMs = Long.MAX_VALUE

    /** The constant of the position, from a moment the player had loaded all that arrived; see the class. */
    private var baseMs = Long.MAX_VALUE

    /** When the first measure of the session was taken; null before. */
    private var firstMeasureAtMs: Long? = null
    private val window = ArrayDeque<Sample>()

    /** A packet of the sound arrived at [arrivalMs], with RTP [timestamp] and the track's [clockHz]. */
    @Synchronized
    public fun audioPacket(arrivalMs: Long, timestamp: Long, clockHz: Int) {
        if (clockHz <= 0) return
        val stamp = timestamp and TIMESTAMP_MASK
        if (firstTimestamp == NO_TIMESTAMP || clockHz != this.clockHz) {
            firstTimestamp = stamp
            lastTimestamp = stamp
            unwrappedTicks = 0
            newestTicks = Long.MIN_VALUE
            this.clockHz = clockHz
        }
        // Modulo 2^32, as a signed step: an older packet steps back, the wrap steps on.
        val step = ((stamp - lastTimestamp) and TIMESTAMP_MASK).let { if (it >= HALF) it - FULL else it }
        unwrappedTicks += step
        lastTimestamp = stamp
        // Only the newest media time counts; a packet reordered behind it adds nothing.
        if (unwrappedTicks <= newestTicks) return
        newestTicks = unwrappedTicks
        newestOffsetMs = arrivalMs - unwrappedTicks * MS_PER_S / clockHz
    }

    /**
     * Once a tick, while the player plays the session: [positionMs] is its position, [bufferedMs]
     * what it has loaded and not played (null if unknown), [tapSoundMs] how much sound of the
     * session passed the level tap (null if not counted). Null until a packet of the sound arrived.
     */
    @Synchronized
    public fun measure(nowMs: Long, positionMs: Long, bufferedMs: Long? = null, tapSoundMs: Long? = null): Measure? {
        val offset = newestOffsetMs ?: return null
        val raw = nowMs - positionMs - offset
        if (raw < smallestRawMs) smallestRawMs = raw
        if (bufferedMs != null && bufferedMs >= 0) baseMs = minOf(baseMs, raw - bufferedMs)
        val first = firstMeasureAtMs ?: nowMs.also { firstMeasureAtMs = it }
        if (tapSoundMs != null && nowMs - first <= ANCHOR_MS) {
            val heldBySound = (newestTicks * MS_PER_S / clockHz - tapSoundMs).coerceAtLeast(0)
            baseMs = minOf(baseMs, raw - heldBySound)
        }
        window.addLast(Sample(nowMs, offset))
        while (window.isNotEmpty() && nowMs - window.first().atMs > networkWindowMs) window.removeFirst()
        val earliest = window.minOf { it.offsetMs }
        val held = if (baseMs != Long.MAX_VALUE) (raw - baseMs).coerceAtLeast(0) else raw - smallestRawMs
        return Measure(heldMs = held, networkMs = offset - earliest)
    }

    /** A new session: its packets, position and base are its own. */
    @Synchronized
    public fun reset() {
        firstTimestamp = NO_TIMESTAMP
        lastTimestamp = NO_TIMESTAMP
        unwrappedTicks = 0
        newestTicks = Long.MIN_VALUE
        clockHz = 0
        newestOffsetMs = null
        smallestRawMs = Long.MAX_VALUE
        baseMs = Long.MAX_VALUE
        firstMeasureAtMs = null
        window.clear()
    }

    /**
     * [heldMs]: sound the player received beyond its normal buffer, which playing faster wins
     * back. [networkMs]: how much later than lately the sound arrives, held in the camera's or the
     * network's queue, which only a new connection leaves behind. [totalMs]: both.
     */
    public data class Measure(val heldMs: Long, val networkMs: Long) {
        val totalMs: Long get() = heldMs + networkMs
    }

    public companion object {
        /** The window of [networkMs]. */
        public const val NETWORK_WINDOW_MS: Long = 30_000

        /** How long from the first measure of a session the sound at the level tap anchors the measure. */
        public const val ANCHOR_MS: Long = 10_000

        private const val NO_TIMESTAMP = -1L
        private const val TIMESTAMP_MASK = 0xFFFF_FFFFL
        private const val FULL = 1L shl 32
        private const val HALF = 1L shl 31
        private const val MS_PER_S = 1_000L
    }
}

/** What [LagControl] asks of the service at a tick. */
public data class LagStep(
    /** The speed the player plays at from now on, pitch kept. */
    val speed: Float,
    /** Reconnect now, as a renewal (F5b): no outage, the sound must be back within the detection time. */
    val reconnect: Boolean,
    /** Say that the sound arrives delayed: it stays behind, and no reconnect is left in the bound. */
    val delayed: Boolean,
)

/**
 * N3, decision of 23.12.2026 (issue #301): when the sound is more than about 2 s behind, catch up;
 * from a limit on, reconnect; and a link that stays too slow does not reconnect for ever.
 *
 * - **Catch up** while the player holds sound beyond its normal buffer: from [CATCH_UP_FROM_MS] of
 *   held sound it plays at [CATCH_UP_SPEED] (pitch kept), until it holds no more than
 *   [CATCH_UP_UNTIL_MS]. The gap between the two keeps it from switching to and fro. Playing faster
 *   cannot win back what the network holds, so only held sound starts it.
 * - **Reconnect** when the sound is [FAR_BEHIND_MS] or more behind for [FAR_BEHIND_FOR_MS] (catching
 *   up 5 s would take 50 s), or [BEHIND_MS] or more for [BEHIND_FOR_MS] (catching up does not get it
 *   under, as with a link too slow for the stream). A new connection starts at the live edge.
 * - **Bound:** at most [MAX_RECONNECTS] such reconnects within [RECONNECT_WINDOW_MS]. Beyond that the
 *   sound is said to be delayed ([LagStep.delayed]) while it is [BEHIND_MS] or more behind for
 *   [NOTICE_AFTER_MS], until it is under [NOTICE_ENDS_BELOW_MS] again.
 *
 * Only measures taken while the player plays count; a tick at which it waits changes nothing.
 * Not thread-safe; call from the service's thread.
 */
public class LagControl {
    private var catchingUp = false
    private var behindSinceMs: Long? = null
    private var farBehindSinceMs: Long? = null
    private var delayed = false
    private var belowSinceMs: Long? = null
    private val reconnects = ArrayDeque<Long>()

    public val reconnectsLeft: Int get() = MAX_RECONNECTS - reconnects.size

    /**
     * One tick. [standing]: the stream is connected and its session runs; if not, catching up and
     * every "for so long" end, and so does the notice. [measure] null while it stands: the player
     * waits for data for a moment (as it does again and again on a link too slow for the stream);
     * everything stays as it is, so that such waits neither end the time behind nor the catching
     * up. [mayReconnect]: the service could reconnect now (no alarm, nothing else under way).
     */
    public fun update(nowMs: Long, measure: SoundLag.Measure?, standing: Boolean, mayReconnect: Boolean): LagStep {
        while (reconnects.isNotEmpty() && nowMs - reconnects.first() >= RECONNECT_WINDOW_MS) reconnects.removeFirst()
        if (!standing) {
            catchingUp = false
            behindSinceMs = null
            farBehindSinceMs = null
            clearNotice()
            return LagStep(NORMAL_SPEED, reconnect = false, delayed = false)
        }
        if (measure == null) return LagStep(if (catchingUp) CATCH_UP_SPEED else NORMAL_SPEED, reconnect = false, delayed = delayed)
        if (measure.heldMs >= CATCH_UP_FROM_MS) catchingUp = true
        if (measure.heldMs <= CATCH_UP_UNTIL_MS) catchingUp = false
        val total = measure.totalMs
        behindSinceMs = if (total >= BEHIND_MS) behindSinceMs ?: nowMs else null
        farBehindSinceMs = if (total >= FAR_BEHIND_MS) farBehindSinceMs ?: nowMs else null
        val due = farBehindSinceMs?.let { nowMs - it >= FAR_BEHIND_FOR_MS } == true ||
            behindSinceMs?.let { nowMs - it >= BEHIND_FOR_MS } == true
        if (due && mayReconnect && reconnects.size < MAX_RECONNECTS) {
            reconnects.addLast(nowMs)
            catchingUp = false
            behindSinceMs = null
            farBehindSinceMs = null
            return LagStep(NORMAL_SPEED, reconnect = true, delayed = delayed)
        }
        belowSinceMs = if (total < NOTICE_ENDS_BELOW_MS) belowSinceMs ?: nowMs else null
        if (!delayed && reconnects.size >= MAX_RECONNECTS && behindSinceMs?.let { nowMs - it >= NOTICE_AFTER_MS } == true) {
            delayed = true
        } else if (delayed && belowSinceMs?.let { nowMs - it >= NOTICE_AFTER_MS } == true) {
            delayed = false
        }
        return LagStep(if (catchingUp) CATCH_UP_SPEED else NORMAL_SPEED, reconnect = false, delayed = delayed)
    }

    /** The connection is not standing: the notice goes, the bound stays. */
    private fun clearNotice() {
        delayed = false
        belowSinceMs = null
    }

    public companion object {
        public const val NORMAL_SPEED: Float = 1f

        /** 10 % faster: 1 s won back in 10 s, and speech keeps its pitch. */
        public const val CATCH_UP_SPEED: Float = 1.1f

        /**
         * Held sound beyond the normal buffer from which the player catches up. With the normal
         * buffer (a fraction of a second up to about 1 s) the sound is then about 2 s behind (N3).
         */
        public const val CATCH_UP_FROM_MS: Long = 1_500

        /** Held sound down to which it catches up. */
        public const val CATCH_UP_UNTIL_MS: Long = 500

        /** N3: the sound is behind. */
        public const val BEHIND_MS: Long = 2_000

        /** Behind for so long, though the player catches up: the link is too slow; reconnect. */
        public const val BEHIND_FOR_MS: Long = 60_000

        /** Far behind: catching up would take more than 30 s. */
        public const val FAR_BEHIND_MS: Long = 5_000
        public const val FAR_BEHIND_FOR_MS: Long = 10_000

        /** The bound of reconnects for lag, so that a link that stays too slow is not reconnected for ever. */
        public const val MAX_RECONNECTS: Int = 3
        public const val RECONNECT_WINDOW_MS: Long = 30 * 60_000L

        /** The notice comes after so long behind with no reconnect left, and goes after so long under [NOTICE_ENDS_BELOW_MS]. */
        public const val NOTICE_AFTER_MS: Long = 10_000
        public const val NOTICE_ENDS_BELOW_MS: Long = 1_500
    }
}
