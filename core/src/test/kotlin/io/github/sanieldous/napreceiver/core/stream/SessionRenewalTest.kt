package io.github.sanieldous.napreceiver.core.stream

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SessionRenewalTest {

    private val hour = 1.hours.inWholeMilliseconds
    private val minute = 1.minutes.inWholeMilliseconds
    private val second = 1.seconds.inWholeMilliseconds

    /** Ticks once a second from [fromMs] to [toMs]; the first step that is not NONE, with its time. */
    private fun SessionRenewal.firstStep(
        fromMs: Long,
        toMs: Long,
        allowed: (Long) -> Boolean = { true },
        loudest: (Long) -> Double? = { LOUD },
        flowing: (Long) -> Boolean = { true },
    ): Pair<Long, RenewalStep>? {
        var now = fromMs
        while (now <= toMs) {
            val step = next(now, allowed(now), loudest(now), flowing(now))
            if (step != RenewalStep.NONE) return now to step
            now += second
        }
        return null
    }

    @Test
    fun `the limit is 2^32 ticks of the clock - 13 h 15 min 22 s for the video, about 149 h for G711`() {
        assertEquals(47_721_858L, SessionRenewal.limitMs(90_000))
        assertEquals(13 * hour + 15 * minute + 21_858, SessionRenewal.limitMs(90_000))
        assertEquals(536_870_912L, SessionRenewal.limitMs(8_000))
        assertEquals(89_478_485L, SessionRenewal.limitMs(48_000))
    }

    @Test
    fun `a session younger than 12 h is never renewed, however quiet`() {
        val renewal = SessionRenewal()
        renewal.sessionStarted(0)
        renewal.tracks(listOf(90_000, 8_000))
        // Checked once a minute up to 12 h, then each second, all quiet.
        var now = 0L
        while (now < 12 * hour) {
            assertEquals(RenewalStep.NONE, renewal.next(now, allowed = true, loudestDbfs = QUIET))
            now += minute
        }
        val quietFrom = SessionRenewal.limitMs(90_000) - 75 * minute
        assertEquals(12 * hour + 21_858, quietFrom)
        assertEquals(null, renewal.firstStep(12 * hour, quietFrom - second, loudest = { QUIET }))
    }

    @Test
    fun `from 12 h on it renews after 10 s of quiet`() {
        val renewal = SessionRenewal()
        renewal.sessionStarted(0)
        val quietFrom = SessionRenewal.limitMs(90_000) - 75 * minute
        // Loud until 20 min after that, then quiet.
        val quietAt = quietFrom + 20 * minute
        val step = renewal.firstStep(quietFrom - minute, quietFrom + hour, loudest = { if (it < quietAt) LOUD else QUIET })
        assertEquals(quietAt + 10 * second to RenewalStep.QUIET, step)
    }

    @Test
    fun `quiet that began before 12 h counts, and a sound starts the 10 s anew`() {
        val quietFrom = SessionRenewal.limitMs(90_000) - 75 * minute
        val before = SessionRenewal()
        before.sessionStarted(0)
        // Loud until 5 s before the window opens, then quiet.
        val quietAt = quietFrom - 5 * second
        val step = before.firstStep(quietFrom - minute, quietFrom + hour, loudest = { if (it < quietAt) LOUD else QUIET })
        assertEquals(quietAt + 10 * second to RenewalStep.QUIET, step)

        val interrupted = SessionRenewal()
        interrupted.sessionStarted(0)
        // Quiet all along, except a sound 2 s after the window opens.
        val sound = quietFrom + 2 * second
        val afterSound = interrupted.firstStep(quietFrom + second, quietFrom + hour, loudest = { if (it == sound) LOUD else QUIET })
        assertEquals(sound + 11 * second to RenewalStep.QUIET, afterSound)
    }

    @Test
    fun `without quiet, or without a level to measure, it renews at 13 h in any case`() {
        val due = SessionRenewal.limitMs(90_000) - 15 * minute
        assertEquals(13 * hour + 21_858, due)
        listOf<(Long) -> Double?>({ LOUD }, { null }).forEach { loudest ->
            val renewal = SessionRenewal()
            renewal.sessionStarted(0)
            assertEquals(due to RenewalStep.DUE, renewal.firstStep(due - hour, due + hour, loudest = loudest))
        }
    }

    @Test
    fun `never while not allowed - an alarm, an outage, a change - and quiet then does not count`() {
        val renewal = SessionRenewal()
        renewal.sessionStarted(0)
        val quietFrom = SessionRenewal.limitMs(90_000) - 75 * minute
        val allowedAt = quietFrom + 30 * minute
        // Quiet all the time, but not allowed for the first 30 min of the window.
        val step = renewal.firstStep(quietFrom, quietFrom + hour, allowed = { it >= allowedAt }, loudest = { QUIET })
        assertEquals(allowedAt + 10 * second to RenewalStep.QUIET, step)
    }

    @Test
    fun `held up past the limit, for example by an alarm, it renews as soon as it may`() {
        val renewal = SessionRenewal()
        renewal.sessionStarted(0)
        val limit = SessionRenewal.limitMs(90_000)
        val allowedAt = limit + 7 * minute
        assertEquals(allowedAt to RenewalStep.LATE, renewal.firstStep(allowedAt - hour, allowedAt + hour, allowed = { it >= allowedAt }))
    }

    @Test
    fun `a new session starts the count anew`() {
        val renewal = SessionRenewal()
        renewal.sessionStarted(0)
        val due = SessionRenewal.limitMs(90_000) - 15 * minute
        assertEquals(due to RenewalStep.DUE, renewal.firstStep(due - second, due))
        // The service reconnects; an outage or a change of mode does the same.
        renewal.sessionStarted(due + second)
        assertEquals(null, renewal.firstStep(due + second, due + 12 * hour))
        assertEquals(2 * due + second to RenewalStep.DUE, renewal.firstStep(2 * due + second - hour, 2 * due + second))
    }

    @Test
    fun `no session, no renewal`() {
        val renewal = SessionRenewal()
        assertEquals(RenewalStep.NONE, renewal.next(20 * hour, allowed = true, loudestDbfs = QUIET))
        renewal.sessionStarted(0)
        renewal.sessionEnded()
        assertEquals(RenewalStep.NONE, renewal.next(20 * hour, allowed = true, loudestDbfs = QUIET))
    }

    @Test
    fun `the limit follows the fastest clock of the session`() {
        val renewal = SessionRenewal()
        renewal.sessionStarted(0)
        // Until the tracks are known, the video's clock.
        assertEquals(SessionRenewal.limitMs(90_000), renewal.limitMs)
        // Sound alone, G.711 at 8 kHz (a background session without video, F10b).
        renewal.tracks(listOf(8_000))
        assertEquals(SessionRenewal.limitMs(8_000), renewal.limitMs)
        assertEquals(null, renewal.firstStep(12 * hour, 20 * hour))
        val due = SessionRenewal.limitMs(8_000) - 15 * minute
        assertEquals(due to RenewalStep.DUE, renewal.firstStep(due - second, due))
        // AAC at 48 kHz.
        renewal.sessionStarted(0)
        renewal.tracks(listOf(48_000))
        assertEquals(SessionRenewal.limitMs(48_000), renewal.limitMs)
        // A clock that is not known counts as the video's; picture and sound, the video's.
        renewal.tracks(listOf(null))
        assertEquals(SessionRenewal.limitMs(90_000), renewal.limitMs)
        renewal.tracks(listOf(8_000, 90_000))
        assertEquals(SessionRenewal.limitMs(90_000), renewal.limitMs)
        // A new session starts with the video's clock until its tracks are known.
        renewal.tracks(listOf(8_000))
        renewal.sessionStarted(0)
        assertEquals(SessionRenewal.limitMs(90_000), renewal.limitMs)
    }

    @Test
    fun `a shortened timing, as the emulator tests use it`() {
        val renewal = SessionRenewal({ limit -> SessionRenewal.Timing(quietFromMs = 6_000, dueFromMs = 12_000, limitMs = limit) }, minimumAgeMs = 0)
        renewal.sessionStarted(0)
        assertEquals(12_000L to RenewalStep.DUE, renewal.firstStep(0, 60_000))
    }

    private companion object {
        /** Quiet speech; above the noise floor. */
        const val LOUD = -30.0

        /** The resting level of the tested camera. */
        const val QUIET = -69.0
    }

    @Test
    fun `an rtptime behind the first packet brings the limit of the sound earlier, never below 2^31 ticks`() {
        val renewal = SessionRenewal()
        renewal.sessionStarted(0)
        renewal.tracks(listOf(90_000, 48_000))
        val video = SessionRenewal.limitMs(90_000)
        assertEquals(video, renewal.limitMs)
        // rtptime 10 h behind the first packet at 48 kHz: the count starts at 10 h and wraps after 14 h 51 min.
        val behind = 10L * 3_600 * 48_000
        assertEquals(RtpInfoEffect.NONE, renewal.rtpInfo(48_000, rtpTime = 1_000, firstTimestamp = 1_000 + behind))
        assertEquals(video, renewal.limitMs)
        // 12 h behind, across the wrap of the timestamps: the count wraps after 12 h 51 min.
        val further = 12L * 3_600 * 48_000
        assertEquals(RtpInfoEffect.EARLIER, renewal.rtpInfo(48_000, rtpTime = (1L shl 32) - 100, firstTimestamp = further - 100))
        assertEquals(((1L shl 32) - further) * 1_000 / 48_000, renewal.limitMs)
        // Just below 2^31 ticks behind: the lowest limit there can be, 12.4 h at 48 kHz.
        renewal.rtpInfo(48_000, rtpTime = 0, firstTimestamp = (1L shl 31) - 1)
        assertEquals(((1L shl 32) - (1L shl 31) + 1) * 1_000 / 48_000, renewal.limitMs)
    }

    @Test
    fun `an rtptime ahead of the first packet changes nothing, as a renewal cannot help with it`() {
        val renewal = SessionRenewal()
        renewal.sessionStarted(0)
        renewal.tracks(listOf(90_000, 8_000))
        val video = SessionRenewal.limitMs(90_000)
        // 100 ms ahead at 8 kHz: the count starts at 2^32 - 800 and wraps 100 ms after the start.
        assertEquals(RtpInfoEffect.AHEAD, renewal.rtpInfo(8_000, rtpTime = 1_800, firstTimestamp = 1_000))
        assertEquals(100, SessionRenewal.wrapAfterMs(8_000, SessionRenewal.startTicks(1_800, 1_000)))
        assertEquals(video, renewal.limitMs)
        // 2^31 ticks and more count as ahead, across the wrap of the timestamps alike.
        assertEquals(RtpInfoEffect.AHEAD, renewal.rtpInfo(8_000, rtpTime = 0, firstTimestamp = 1L shl 31))
        assertEquals(RtpInfoEffect.AHEAD, renewal.rtpInfo(8_000, rtpTime = 100, firstTimestamp = (1L shl 32) - 700))
        assertEquals(video, renewal.limitMs)
        // No renewal in 12 h of ticks.
        assertEquals(null, renewal.firstStep(0, 12 * hour))
    }

    @Test
    fun `rtp-info leaves the video, unknown clocks and a count from the first packet alone`() {
        val renewal = SessionRenewal()
        renewal.sessionStarted(0)
        val video = SessionRenewal.limitMs(90_000)
        assertEquals(RtpInfoEffect.NONE, renewal.rtpInfo(90_000, rtpTime = 100, firstTimestamp = 50))
        assertEquals(RtpInfoEffect.NONE, renewal.rtpInfo(null, rtpTime = 100, firstTimestamp = 50))
        assertEquals(RtpInfoEffect.NONE, renewal.rtpInfo(8_000, rtpTime = 7, firstTimestamp = 7))
        assertEquals(video, renewal.limitMs)
        // The test camera: rtptime about 0.2 s behind; the video's limit comes first.
        assertEquals(RtpInfoEffect.NONE, renewal.rtpInfo(8_000, rtpTime = 3_558_902_768, firstTimestamp = 3_558_904_430))
        assertEquals(video, renewal.limitMs)
        assertEquals(1_662, SessionRenewal.startTicks(3_558_902_768, 3_558_904_430))
    }

    @Test
    fun `never younger than 10 min, whatever the clocks say`() {
        val renewal = SessionRenewal()
        renewal.sessionStarted(0)
        // An absurd clock that would wrap after 2 s.
        renewal.tracks(listOf(Int.MAX_VALUE))
        assertTrue(renewal.limitMs < 3 * second)
        assertEquals(10 * minute to RenewalStep.LATE, renewal.firstStep(0, hour))
    }

    @Test
    fun `a session flows with data and, where the sound is continuous, with sound`() {
        assertTrue(SessionRenewal.flowing(data = true, sound = true, continuousSound = true))
        assertFalse(SessionRenewal.flowing(data = true, sound = false, continuousSound = true))
        // AAC or Opus in silence: data alone.
        assertTrue(SessionRenewal.flowing(data = true, sound = false, continuousSound = false))
        assertFalse(SessionRenewal.flowing(data = false, sound = true, continuousSound = false))
        assertFalse(SessionRenewal.flowing(data = false, sound = true, continuousSound = true))
    }

    @Test
    fun `not while data or sound stall for a moment, unless the limit is less than a minute away`() {
        val renewal = SessionRenewal()
        val limit = SessionRenewal.limitMs(90_000)
        renewal.sessionStarted(0)
        val due = limit - 15 * minute
        assertEquals(RenewalStep.NONE, renewal.next(due, allowed = true, loudestDbfs = LOUD, flowing = false))
        assertEquals(RenewalStep.NONE, renewal.next(limit - 61 * second, allowed = true, loudestDbfs = LOUD, flowing = false))
        assertEquals(RenewalStep.DUE, renewal.next(limit - 60 * second, allowed = true, loudestDbfs = LOUD, flowing = false))
        assertEquals(RenewalStep.LATE, renewal.next(limit + second, allowed = true, loudestDbfs = LOUD, flowing = false))
        assertEquals(RenewalStep.DUE, renewal.next(due, allowed = true, loudestDbfs = LOUD, flowing = true))
        // A stall breaks a quiet moment as well.
        val quiet = SessionRenewal()
        quiet.sessionStarted(0)
        val from = limit - 75 * minute
        val step = quiet.firstStep(from, from + minute, loudest = { QUIET }, flowing = { it != from + 5 * second })
        assertEquals(from + 16 * second to RenewalStep.QUIET, step)
    }
}
