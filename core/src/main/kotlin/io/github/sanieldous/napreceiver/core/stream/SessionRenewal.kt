package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.audio.SilenceHint
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What `RTP-Info` did to the limit of a session; see [SessionRenewal.rtpInfo]. */
public enum class RtpInfoEffect {
    /** Nothing: the same value, the video, an unknown clock, or a limit that comes earlier anyway. */
    NONE,

    /** The announced value lies behind the first packet: the limit of the sound came earlier. */
    EARLIER,

    /** The announced value lies ahead of the first packet: its count wraps soon after the start; no renewal for that. */
    AHEAD,
}

/** What the service does on a tick; see [SessionRenewal.next]. */
public enum class RenewalStep {
    NONE,

    /** The connection is old enough and the room has been quiet: renew it now. */
    QUIET,

    /** The latest time before the limit has come, quiet or not: renew it now. */
    DUE,

    /**
     * The connection is past the limit: the picture may stand still since then. Renew it now. Only
     * when something held the renewal up all the time before, such as an alarm.
     */
    LATE,
}

/**
 * F5b, issue #150: Media3 1.11.1 turns the 32-bit RTP timestamp of a packet into the time of its
 * sample by the distance to the first timestamp of the session, masked to 32 bits
 * (`RtpReaderUtils.toSampleTimeUs`). That distance wraps 2^32 clock ticks after the session began,
 * for the video at 90 kHz exactly 13 h 15 min 22 s, and then the times of the samples fall back to
 * the start of the session. Then the player waits for video it already has: the times of the
 * frames lie hours behind, the buffered time of the whole stream is that of its slowest track, and
 * Media3 stops the sound as well until the watchdog's next connection (F5b, seen on the emulator).
 * The clock of the sound (8 kHz for G.711) wraps only after about 149 h, its distance counted from
 * the `rtptime` of `RTP-Info` if that came before the first packet ([rtpInfo]).
 *
 * Rewriting the timestamps cannot help: 32 bits never hold more than that time at 90 kHz, and the
 * readers count from the first timestamp of the session. Only a new session begins the count anew.
 * So a connection that has run close to the limit is renewed, the way a change of mode reconnects:
 * the sound is back within about a second, the watchdog counts it as a change and not as an
 * outage, and the alarm logic is untouched.
 *
 * The renewal comes in a quiet moment ([QUIET_FOR] without sound above the level of
 * [SilenceHint.DEFAULT_THRESHOLD_DBFS]) from [Timing.quietFromMs] on, and at [Timing.dueFromMs] in
 * any case, quiet or not; past the limit as soon as it may. Only while [next] is told it is
 * allowed: the service allows it only with a working connection, no alarm, no test alarm and no
 * change under way. A session that is younger is never renewed.
 *
 * The limit belongs to the fastest RTP clock of the session's tracks ([tracks]); until they are
 * known, the video's 90 kHz is assumed. A clock of sound whose count starts at a distance from the
 * first packet ([rtpInfo]) may bring its own limit earlier. Whatever the clocks say, a session
 * younger than [minimumAgeMs] is never renewed, and one whose data or sound stopped for the moment
 * is renewed only once the limit is near ([next]). Not thread-safe; the caller passes a monotonic
 * time.
 */
public class SessionRenewal(
    private val timingOf: (limitMs: Long) -> Timing = ::timingBefore,
    private val minimumAgeMs: Long = MINIMUM_AGE.inWholeMilliseconds,
) {

    /** When the renewal may come in a quiet moment and when it comes in any case, after the start of the session. */
    public data class Timing(val quietFromMs: Long, val dueFromMs: Long, val limitMs: Long)

    private var startedAtMs: Long? = null
    private var clockHz = VIDEO_CLOCK_HZ
    private var quietSinceMs: Long? = null

    /** The ticks at which a clock of sound starts its count, the largest for each clock. */
    private val countStarts = HashMap<Int, Long>()

    /** The limit of the current session, after which its fastest clock, or a clock that started ahead, has wrapped. */
    public val limitMs: Long
        get() = countStarts.entries.fold(limitMs(clockHz)) { limit, (hz, ticks) ->
            minOf(limit, ((1L shl 32) - ticks) * 1_000 / hz)
        }

    /** A new session begins at [nowMs]: the count starts anew, with the video's clock until [tracks]. */
    public fun sessionStarted(nowMs: Long) {
        startedAtMs = nowMs
        clockHz = VIDEO_CLOCK_HZ
        quietSinceMs = null
        countStarts.clear()
    }

    /**
     * `RTP-Info` announced [rtpTime] for a track with a clock of [clockHz] whose first packet has
     * [firstTimestamp]. Media3's readers of sound (`RtpPcmReader`, `RtpAacReader` and the others
     * that take the base in `onReceivingFirstPacket`) may count from the announced value: only if
     * the answer to PLAY wins the race against the first packet, and only if Media3 could read the
     * header. The distance is masked to 32 bits (`RtpReaderUtils.toSampleTimeUs`), so their count
     * starts at [startTicks] of the two.
     *
     * A value behind the first packet (a count that starts below 2^31) brings the wrap that much
     * earlier: the limit of this clock is lowered, never below 2^31 ticks (74.5 h at 8 kHz, 12.4 h
     * at 48 kHz) ([RtpInfoEffect.EARLIER]). A value ahead of it (2^31 and above) makes the count
     * wrap soon after the start, and run on from there for a whole 2^32 ticks: a renewal cannot
     * help with that, so nothing changes ([RtpInfoEffect.AHEAD]). The readers of H.264 and H.265
     * count from their first packet, so a clock of 90 kHz is left as it is; so are unknown clocks.
     */
    public fun rtpInfo(clockHz: Int?, rtpTime: Long, firstTimestamp: Long): RtpInfoEffect {
        if (clockHz == null || clockHz <= 0 || clockHz == VIDEO_CLOCK_HZ || startedAtMs == null) return RtpInfoEffect.NONE
        val ticks = startTicks(rtpTime, firstTimestamp)
        return when {
            ticks == 0L -> RtpInfoEffect.NONE
            ticks >= HALF_RANGE -> RtpInfoEffect.AHEAD
            else -> {
                val before = limitMs
                countStarts[clockHz] = maxOf(countStarts[clockHz] ?: 0, ticks)
                if (limitMs < before) RtpInfoEffect.EARLIER else RtpInfoEffect.NONE
            }
        }
    }

    /** No session any more, for example monitoring stopped. */
    public fun sessionEnded() {
        startedAtMs = null
        quietSinceMs = null
    }

    /**
     * The tracks of the session became known: [clocksHz] are the RTP clocks of the tracks it plays
     * (90 kHz for video, the sample rate for sound); null for a clock that is not known, which
     * counts as the video's.
     */
    public fun tracks(clocksHz: List<Int?>) {
        if (clocksHz.isEmpty()) return
        clockHz = clocksHz.maxOf { it?.takeIf { hz -> hz > 0 } ?: VIDEO_CLOCK_HZ }
    }

    /** How long the session has run at [nowMs]; 0 without one. */
    public fun ageMs(nowMs: Long): Long = startedAtMs?.let { nowMs - it } ?: 0

    /**
     * Once a tick, about once a second. [allowed] says whether a renewal may come now at all.
     * [loudestDbfs] is the loudest sound since the last call, null if none was measured: then the
     * moment does not count as quiet, as nothing can be said about it. [flowing] says whether data
     * and sound arrived since the last call: a session that stalls for a moment is not renewed,
     * as its successor would have less than the detection time for its sound, unless the limit is
     * less than [HARD_MARGIN] away.
     */
    public fun next(nowMs: Long, allowed: Boolean, loudestDbfs: Double?, flowing: Boolean = true): RenewalStep {
        val started = startedAtMs ?: return RenewalStep.NONE
        val quiet = allowed && flowing && loudestDbfs != null && loudestDbfs <= SilenceHint.DEFAULT_THRESHOLD_DBFS
        quietSinceMs = if (quiet) quietSinceMs ?: nowMs else null
        if (!allowed) return RenewalStep.NONE
        val age = nowMs - started
        if (age < minimumAgeMs) return RenewalStep.NONE
        val timing = timingOf(limitMs)
        if (!flowing && age < timing.limitMs - HARD_MARGIN.inWholeMilliseconds) return RenewalStep.NONE
        return when {
            age >= timing.limitMs -> RenewalStep.LATE
            age >= timing.dueFromMs -> RenewalStep.DUE
            age >= timing.quietFromMs && nowMs - (quietSinceMs ?: nowMs) >= QUIET_FOR.inWholeMilliseconds ->
                RenewalStep.QUIET
            else -> RenewalStep.NONE
        }
    }

    public companion object {
        /** The RTP clock of H.264 and H.265 video (RFC 6184, RFC 7798). */
        public const val VIDEO_CLOCK_HZ: Int = 90_000

        /** The quiet moment needs this long without sound above the noise floor. */
        public val QUIET_FOR: Duration = 10.seconds

        /** From this long before the limit a quiet moment is waited for. */
        public val QUIET_BEFORE_LIMIT: Duration = 75.minutes

        /** This long before the limit the renewal comes in any case. */
        public val DUE_BEFORE_LIMIT: Duration = 15.minutes

        /** Never a renewal of a younger session, whatever its clocks say. */
        public val MINIMUM_AGE: Duration = 10.minutes

        /** This close to the limit, a session is renewed also while its data or sound stalls. */
        public val HARD_MARGIN: Duration = 60.seconds

        /**
         * Where a reader that counts from [rtpTime] stands at the packet with [firstTimestamp]: the
         * distance between them modulo 2^32, as Media3 masks it.
         */
        public fun startTicks(rtpTime: Long, firstTimestamp: Long): Long = (firstTimestamp - rtpTime) and 0xFFFF_FFFFL

        /**
         * Whether a session flows in this tick, for [next]: data arrived, and with [continuousSound]
         * (G.711 and AAC, [io.github.sanieldous.napreceiver.core.watchdog.SoundFormats]) decoded
         * sound as well. Without it (Opus and others may send nothing in silence) data alone, as
         * the watchdog judges it.
         */
        public fun flowing(data: Boolean, sound: Boolean, continuousSound: Boolean): Boolean = data && (sound || !continuousSound)

        /** How long after the start a count that starts at [ticks] of a clock of [clockHz] wraps. */
        public fun wrapAfterMs(clockHz: Int, ticks: Long): Long = ((1L shl 32) - ticks) * 1_000 / clockHz

        private const val HALF_RANGE = 1L shl 31

        /** After how long the distance of a clock of [clockHz] to the first timestamp wraps: 2^32 ticks. */
        public fun limitMs(clockHz: Int): Long = (1L shl 32) * 1_000 / clockHz

        /** For the video's 90 kHz: quiet from 12 h 0 min 22 s, in any case at 13 h 0 min 22 s, limit 13 h 15 min 22 s. */
        public fun timingBefore(limitMs: Long): Timing = Timing(
            quietFromMs = limitMs - QUIET_BEFORE_LIMIT.inWholeMilliseconds,
            dueFromMs = limitMs - DUE_BEFORE_LIMIT.inWholeMilliseconds,
            limitMs = limitMs,
        )
    }
}
