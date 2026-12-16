package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.audio.SilenceHint
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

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
 * the `rtptime` of `RTP-Info` if that came before the first packet ([startsAhead]).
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
 * known, the video's 90 kHz is assumed. A clock of sound that starts its count ahead ([startsAhead])
 * may bring its own limit earlier. Not thread-safe; the caller passes a monotonic time.
 */
public class SessionRenewal(private val timingOf: (limitMs: Long) -> Timing = ::timingBefore) {

    /** When the renewal may come in a quiet moment and when it comes in any case, after the start of the session. */
    public data class Timing(val quietFromMs: Long, val dueFromMs: Long, val limitMs: Long)

    private var startedAtMs: Long? = null
    private var clockHz = VIDEO_CLOCK_HZ
    private var quietSinceMs: Long? = null

    /** The ticks by which a clock of sound starts its count ahead, the largest for each clock. */
    private val aheadTicks = HashMap<Int, Long>()

    /** The limit of the current session, after which its fastest clock, or a clock that started ahead, has wrapped. */
    public val limitMs: Long
        get() = aheadTicks.entries.fold(limitMs(clockHz)) { limit, (hz, ticks) ->
            minOf(limit, ((1L shl 32) - ticks) * 1_000 / hz)
        }

    /** A new session begins at [nowMs]: the count starts anew, with the video's clock until [tracks]. */
    public fun sessionStarted(nowMs: Long) {
        startedAtMs = nowMs
        clockHz = VIDEO_CLOCK_HZ
        quietSinceMs = null
        aheadTicks.clear()
    }

    /**
     * The first packet of a track with a clock of [clockHz] lies [ticks] ahead of the `rtptime`
     * that `RTP-Info` announced ([RtpWrapGuard.aheadTicks]). Media3's readers of sound count from
     * the announced value when it comes first, so their distance starts at [ticks] and wraps that
     * much earlier. The reader of video counts from its first packet, so a clock of 90 kHz is left
     * as it is; so is a count that starts behind, which is no earlier.
     */
    public fun startsAhead(clockHz: Int, ticks: Long) {
        if (clockHz <= 0 || clockHz == VIDEO_CLOCK_HZ || ticks <= 0 || startedAtMs == null) return
        aheadTicks[clockHz] = maxOf(aheadTicks[clockHz] ?: 0, minOf(ticks, (1L shl 32) - 1))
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
     * moment does not count as quiet, as nothing can be said about it.
     */
    public fun next(nowMs: Long, allowed: Boolean, loudestDbfs: Double?): RenewalStep {
        val started = startedAtMs ?: return RenewalStep.NONE
        val quiet = allowed && loudestDbfs != null && loudestDbfs <= SilenceHint.DEFAULT_THRESHOLD_DBFS
        quietSinceMs = if (quiet) quietSinceMs ?: nowMs else null
        if (!allowed) return RenewalStep.NONE
        val age = nowMs - started
        val timing = timingOf(limitMs)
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
