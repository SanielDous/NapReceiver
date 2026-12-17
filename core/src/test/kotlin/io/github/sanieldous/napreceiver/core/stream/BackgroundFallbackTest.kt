package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.watchdog.Watchdog
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogConfig
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEffect
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class BackgroundFallbackTest {

    private val main = "rtsp://192.0.2.10:554/stream1"
    private val background = "rtsp://192.0.2.10:554/stream2"

    /** A background stream on another server, as a go2rtc beside the camera. */
    private val elsewhere = "rtsp://192.0.2.20:8554/camera"

    private fun step(
        fallback: BackgroundFallback,
        failure: AttemptFailure,
        url: String = background,
        sound: Boolean = false,
        bg: String = background,
        dataUntilEnd: Boolean = true,
        wayStood: Boolean = true,
        connected: Boolean = false,
        soundFor: Duration = Duration.ZERO,
    ): FallbackStep = fallback.attemptFailed(
        FailedAttempt(url, failure, soundArrived = sound, soundFor = soundFor, dataUntilEnd = dataUntilEnd, wayStood = wayStood),
        mainUrl = main,
        backgroundUrl = bg,
        connected = connected,
    )

    private fun failed(
        fallback: BackgroundFallback,
        failure: AttemptFailure,
        url: String = background,
        sound: Boolean = false,
        bg: String = background,
        dataUntilEnd: Boolean = true,
        wayStood: Boolean = true,
        soundFor: Duration = Duration.ZERO,
    ): Boolean = step(fallback, failure, url, sound, bg, dataUntilEnd, wayStood, soundFor = soundFor) != FallbackStep.NONE

    @Test
    fun `the faults of the stream itself fall back to the main stream`() {
        listOf(AttemptFailure.STREAM_REFUSED, AttemptFailure.UNREADABLE, AttemptFailure.NO_AUDIO_TRACK, AttemptFailure.NO_SOUND).forEach { failure ->
            val fallback = BackgroundFallback()
            assertTrue(failed(fallback, failure), "$failure")
            assertTrue(fallback.active)
            assertEquals(failure, fallback.reason)
        }
    }

    @Test
    fun `a renewal of a stream that played never falls back, whatever ends it and however early`() {
        AttemptFailure.entries.forEach { failure ->
            listOf(false, true).forEach { sound ->
                val fallback = BackgroundFallback()
                val step = fallback.attemptFailed(
                    FailedAttempt(background, failure, soundArrived = sound, soundFor = if (sound) 1.seconds else Duration.ZERO, renewal = true),
                    mainUrl = main,
                    backgroundUrl = background,
                    connected = false,
                )
                assertEquals(FallbackStep.NONE, step, "$failure, sound $sound")
                assertFalse(fallback.active)
                // The same failure of a session that was no renewal falls back as before.
                if (failure == AttemptFailure.UNREADABLE && !sound) assertTrue(failed(BackgroundFallback(), failure))
            }
        }
    }

    @Test
    fun `failures that would hit the main stream alike do not fall back`() {
        listOf(AttemptFailure.NO_WAY, AttemptFailure.LOGIN_REFUSED, AttemptFailure.CAMERA_REFUSED, AttemptFailure.NO_ANSWER).forEach { failure ->
            val fallback = BackgroundFallback()
            assertFalse(failed(fallback, failure), "$failure")
            assertFalse(fallback.active)
            assertNull(fallback.reason)
        }
    }

    @Test
    fun `no answer counts only for a background stream on another server`() {
        assertFalse(failed(BackgroundFallback(), AttemptFailure.NO_ANSWER, url = background, bg = background))
        assertTrue(failed(BackgroundFallback(), AttemptFailure.NO_ANSWER, url = elsewhere, bg = elsewhere))
        // Another port on the same host is another server too.
        val otherPort = "rtsp://192.0.2.10:8554/stream2"
        assertTrue(failed(BackgroundFallback(), AttemptFailure.NO_ANSWER, url = otherPort, bg = otherPort))
        // The usual port written out is the same server.
        val samePort = "rtsp://user:pass@192.0.2.10/stream2"
        assertFalse(failed(BackgroundFallback(), AttemptFailure.NO_ANSWER, url = samePort, bg = samePort))
        // Still never a reason that has nothing to do with the stream, nor after the way went.
        assertFalse(failed(BackgroundFallback(), AttemptFailure.NO_WAY, url = elsewhere, bg = elsewhere))
        assertFalse(failed(BackgroundFallback(), AttemptFailure.NO_ANSWER, url = elsewhere, bg = elsewhere, wayStood = false))
    }

    @Test
    fun `another server only where it surely is one`() {
        // Two IP addresses or two names that differ, or another port.
        assertTrue(BackgroundFallback.ownServer("rtsp://192.0.2.10:554/a", "rtsp://192.0.2.20:554/b"))
        assertTrue(BackgroundFallback.ownServer("rtsp://camera.example:554/a", "rtsp://go2rtc.example:554/b"))
        assertTrue(BackgroundFallback.ownServer("rtsp://camera.example/a", "rtsp://camera.example:8554/b"))
        // A name beside an IP address may be the same camera, written twice.
        assertFalse(BackgroundFallback.ownServer("rtsp://camera.example:554/a", "rtsp://192.0.2.10:554/b"))
        assertFalse(BackgroundFallback.ownServer("rtsp://192.0.2.10/a", "rtsp://Camera.example/b"))
        // The same host, also in other letters.
        assertFalse(BackgroundFallback.ownServer("rtsp://Camera.example/a", "rtsp://camera.example/b"))
        assertFalse(BackgroundFallback.ownServer("rtsp://192.0.2.10/a", "rtsp://u:p@192.0.2.10:554/b"))
    }

    @Test
    fun `a network blip is not the stream's fault`() {
        // A session that stalled after the answers: no sound, but no data either.
        assertFalse(failed(BackgroundFallback(), AttemptFailure.NO_SOUND, dataUntilEnd = false))
        assertTrue(failed(BackgroundFallback(), AttemptFailure.NO_SOUND, dataUntilEnd = true))
        // A read error after the way to the camera went.
        assertFalse(failed(BackgroundFallback(), AttemptFailure.UNREADABLE, wayStood = false))
        assertTrue(failed(BackgroundFallback(), AttemptFailure.UNREADABLE, wayStood = true))
        // What the camera says itself holds whatever the network did.
        assertTrue(failed(BackgroundFallback(), AttemptFailure.STREAM_REFUSED, wayStood = false, dataUntilEnd = false))
        assertTrue(failed(BackgroundFallback(), AttemptFailure.NO_AUDIO_TRACK, wayStood = false))
    }

    @Test
    fun `beside a connection the failure is still told to the watchdog`() {
        val connected = BackgroundFallback()
        assertEquals(FallbackStep.REPORTED, step(connected, AttemptFailure.UNREADABLE, connected = true))
        assertTrue(connected.active)
        val switching = BackgroundFallback()
        assertEquals(FallbackStep.QUIET, step(switching, AttemptFailure.UNREADABLE, connected = false))
        assertEquals(FallbackStep.NONE, step(BackgroundFallback(), AttemptFailure.NO_WAY, connected = true))
    }

    @Test
    fun `a session that brought sound for a while failed as an outage, not as a stream`() {
        listOf(AttemptFailure.UNREADABLE, AttemptFailure.STREAM_REFUSED, AttemptFailure.NO_SOUND, AttemptFailure.NO_ANSWER).forEach { failure ->
            val fallback = BackgroundFallback()
            assertFalse(failed(fallback, failure, sound = true, soundFor = BackgroundFallback.EARLY_END), "$failure")
            assertFalse(failed(fallback, failure, sound = true, soundFor = 2.hours), "$failure")
            assertFalse(fallback.active)
        }
    }

    // --- A session that ends early (F18b, device test) -------------------------------------------

    private fun earlyEnd(
        fallback: BackgroundFallback,
        failure: AttemptFailure = AttemptFailure.UNREADABLE,
        soundFor: Duration = 1_300.milliseconds,
        url: String = background,
        bg: String = background,
        wayStood: Boolean = true,
        connected: Boolean = true,
    ): FallbackStep = fallback.attemptFailed(
        FailedAttempt(url, failure, soundArrived = true, soundFor = soundFor, wayStood = wayStood),
        mainUrl = main,
        backgroundUrl = bg,
        connected = connected,
    )

    @Test
    fun `a background stream that the camera ends a second after its sound falls back`() {
        // The log of a device test: sound after 322 ms, the camera ends the connection 1.3 s later.
        val fallback = BackgroundFallback()
        assertEquals(FallbackStep.REPORTED, earlyEnd(fallback))
        assertTrue(fallback.active)
        assertTrue(fallback.endedEarly)
        assertEquals(AttemptFailure.UNREADABLE, fallback.reason)
        assertEquals("ended_early", fallback.logReason)
        // The main stream from now on, in every mode.
        assertEquals(WantedStream(main, audioOnly = false), fallback.wanted(foreground = false, main, background, audioOnlyInBackground = true))
        // During an outage the stream is not connected yet: the next attempt goes at once.
        assertEquals(FallbackStep.QUIET, earlyEnd(BackgroundFallback(), connected = false))
        // A refusal of the stream in the running session counts as well.
        assertEquals(FallbackStep.REPORTED, earlyEnd(BackgroundFallback(), AttemptFailure.STREAM_REFUSED))
    }

    @Test
    fun `early means less than the threshold after the first sound`() {
        assertEquals(10.seconds, BackgroundFallback.EARLY_END)
        assertTrue(BackgroundFallback.EARLY_END > WatchdogConfig().stabilisationTime * 3)
        assertNotEquals(FallbackStep.NONE, earlyEnd(BackgroundFallback(), soundFor = Duration.ZERO))
        assertNotEquals(FallbackStep.NONE, earlyEnd(BackgroundFallback(), soundFor = 9_999.milliseconds))
        assertEquals(FallbackStep.NONE, earlyEnd(BackgroundFallback(), soundFor = 10.seconds))
        assertEquals(FallbackStep.NONE, earlyEnd(BackgroundFallback(), soundFor = 10.minutes))
    }

    @Test
    fun `an early end by the network or the camera as a whole does not fall back`() {
        // The way to the camera went: a read error is the network's.
        assertEquals(FallbackStep.NONE, earlyEnd(BackgroundFallback(), wayStood = false))
        // What would hit the main stream alike, and a stall, never count.
        listOf(
            AttemptFailure.NO_WAY,
            AttemptFailure.LOGIN_REFUSED,
            AttemptFailure.CAMERA_REFUSED,
            AttemptFailure.NO_ANSWER,
            AttemptFailure.NO_SOUND,
        ).forEach { failure ->
            val fallback = BackgroundFallback()
            assertEquals(FallbackStep.NONE, earlyEnd(fallback, failure), "$failure")
            // Also not for a background stream on another server.
            assertEquals(FallbackStep.NONE, earlyEnd(fallback, failure, url = elsewhere, bg = elsewhere), "$failure")
            assertFalse(fallback.active)
        }
        // The main stream ending early is no reason to leave it.
        assertEquals(FallbackStep.NONE, earlyEnd(BackgroundFallback(), url = main))
        assertEquals(FallbackStep.NONE, earlyEnd(BackgroundFallback(), url = main, bg = ""))
    }

    @Test
    fun `an early end falls back once in a run`() {
        val fallback = BackgroundFallback()
        assertEquals(FallbackStep.REPORTED, earlyEnd(fallback))
        // The next sessions, and a second report of the same one, change nothing.
        assertEquals(FallbackStep.NONE, earlyEnd(fallback))
        assertEquals(FallbackStep.NONE, earlyEnd(fallback, connected = false))
        assertFalse(failed(fallback, AttemptFailure.STREAM_REFUSED))
        assertEquals("ended_early", fallback.logReason)
        // The other way round: after a fallback for a refusal, the reason stays.
        val refused = BackgroundFallback()
        assertTrue(failed(refused, AttemptFailure.STREAM_REFUSED))
        assertEquals(FallbackStep.NONE, earlyEnd(refused))
        assertFalse(refused.endedEarly)
        assertEquals("stream_refused", refused.logReason)
        assertNull(BackgroundFallback().logReason)
    }

    @Test
    fun `only an attempt to a background stream of its own falls back`() {
        // The main stream failing is no reason to leave it.
        assertFalse(failed(BackgroundFallback(), AttemptFailure.STREAM_REFUSED, url = main))
        // Without a background stream of its own, or with the same address, there is nothing to fall back from.
        assertFalse(failed(BackgroundFallback(), AttemptFailure.STREAM_REFUSED, url = main, bg = ""))
        assertFalse(failed(BackgroundFallback(), AttemptFailure.STREAM_REFUSED, url = main, bg = main))
    }

    @Test
    fun `refusals are told apart by their status`() {
        assertEquals(AttemptFailure.LOGIN_REFUSED, AttemptFailure.ofRefusal(401))
        assertEquals(AttemptFailure.STREAM_REFUSED, AttemptFailure.ofRefusal(404))
        assertEquals(AttemptFailure.STREAM_REFUSED, AttemptFailure.ofRefusal(400))
        assertEquals(AttemptFailure.STREAM_REFUSED, AttemptFailure.ofRefusal(461))
        assertEquals(AttemptFailure.STREAM_REFUSED, AttemptFailure.ofRefusal(410))
        assertEquals(AttemptFailure.STREAM_REFUSED, AttemptFailure.ofRefusal(415))
        // A busy camera, not a stream it does not have.
        assertEquals(AttemptFailure.CAMERA_REFUSED, AttemptFailure.ofRefusal(453))
        assertEquals(AttemptFailure.CAMERA_REFUSED, AttemptFailure.ofRefusal(406))
        assertEquals(AttemptFailure.CAMERA_REFUSED, AttemptFailure.ofRefusal(503))
        assertEquals(AttemptFailure.CAMERA_REFUSED, AttemptFailure.ofRefusal(500))
    }

    @Test
    fun `the fallback stays for the run and is said once`() {
        val fallback = BackgroundFallback()
        assertTrue(failed(fallback, AttemptFailure.STREAM_REFUSED))
        // Later failures change nothing: the main stream stays, and the first reason with it.
        assertFalse(failed(fallback, AttemptFailure.NO_SOUND))
        assertFalse(failed(fallback, AttemptFailure.NO_WAY))
        assertEquals(AttemptFailure.STREAM_REFUSED, fallback.reason)
        // In every mode from now on, also after the app was in front again.
        assertEquals(WantedStream(main, audioOnly = false), fallback.wanted(foreground = false, main, background, audioOnlyInBackground = false))
        assertEquals(WantedStream(main, audioOnly = false), fallback.wanted(foreground = true, main, background, audioOnlyInBackground = false))
        assertEquals(WantedStream(main, audioOnly = false), fallback.wanted(foreground = false, main, background, audioOnlyInBackground = true))
    }

    @Test
    fun `without a fallback the modes keep their streams`() {
        val fallback = BackgroundFallback()
        assertEquals(WantedStream(main, false), fallback.wanted(foreground = true, main, background, audioOnlyInBackground = true))
        assertEquals(WantedStream(background, true), fallback.wanted(foreground = false, main, background, audioOnlyInBackground = true))
        assertEquals(WantedStream(background, false), fallback.wanted(foreground = false, main, background, audioOnlyInBackground = false))
        // F2: an empty background address means the main stream.
        assertEquals(WantedStream(main, false), fallback.wanted(foreground = false, main, "", audioOnlyInBackground = false))
    }

    // --- The watchdog's clock with the fallback (F18b, "Uhr") -------------------------------------

    /**
     * Plays what the service does: a failed attempt to the background stream that falls back is
     * not told to the watchdog, the attempt to the main stream begins at once. [withFallback]
     * false plays the service without it, which tells the failure and tries the background stream
     * again.
     */
    private class Run(val withFallback: Boolean, config: WatchdogConfig = WatchdogConfig()) {
        val watchdog = Watchdog(config)
        var nowMs = 1_000_000L
        val alarms = mutableListOf<Long>()

        fun send(event: WatchdogEvent) {
            watchdog.handle(event, nowMs).forEach { if (it is WatchdogEffect.StartAlarm) alarms += nowMs }
            if (event.beginsSession) watchdog.handle(WatchdogEvent.PlaybackStarted, nowMs)
        }

        val state get() = watchdog.snapshot.state

        fun healthy(seconds: Int) = repeat(seconds) {
            nowMs += 1000
            send(WatchdogEvent.DataReceived)
            send(WatchdogEvent.AudioDecoded)
            send(WatchdogEvent.Tick)
        }

        fun silence(seconds: Int) = repeat(seconds) {
            nowMs += 1000
            send(WatchdogEvent.Tick)
        }

        /** The background stream refuses at once (404). */
        fun backgroundRefuses() {
            nowMs += 200
            if (withFallback) {
                send(WatchdogEvent.AttemptStarted)
            } else {
                send(WatchdogEvent.PlayerError)
            }
        }

        fun connected() {
            send(WatchdogEvent.Start)
            send(WatchdogEvent.AudioFormatDetected(continuous = true))
            healthy(3)
            check(state == WatchdogState.CONNECTED)
        }
    }

    @Test
    fun `a switch that falls back to a working main stream ends without an outage`() {
        val run = Run(withFallback = true)
        run.connected()
        run.send(WatchdogEvent.ModeSwitchStarted)
        run.send(WatchdogEvent.AttemptStarted)
        run.backgroundRefuses()
        run.healthy(1)
        assertEquals(WatchdogState.CONNECTED, run.state)
        run.healthy(120)
        assertEquals(emptyList(), run.alarms)
    }

    @Test
    fun `if the main stream fails too, the alarm comes exactly when it would have`() {
        listOf(10, 30, 120).forEach { grace ->
            val config = WatchdogConfig(gracePeriod = grace.seconds)
            val times = listOf(true, false).map { withFallback ->
                val run = Run(withFallback, config)
                run.connected()
                val switchAt = run.nowMs
                run.send(WatchdogEvent.ModeSwitchStarted)
                run.send(WatchdogEvent.AttemptStarted)
                run.backgroundRefuses()
                // The main stream (or, without the fallback, the background stream again) brings nothing.
                run.silence(grace + 10)
                assertEquals(1, run.alarms.size, "grace $grace, fallback $withFallback")
                run.alarms.single() - switchAt
            }
            assertEquals(times[0], times[1], "grace $grace")
            // F22c: the outage of a switch counts from its beginning; the grace period from there.
            assertTrue(times[0] in grace * 1000L..grace * 1000L + 1000L, "grace $grace: ${times[0]}")
        }
    }

    @Test
    fun `an outage that falls back keeps its clock and is over with the main stream`() {
        val config = WatchdogConfig(gracePeriod = 30.seconds)
        val times = listOf(true, false).map { withFallback ->
            val run = Run(withFallback, config)
            run.connected()
            // The background stream ran and stops (a camera updating its firmware).
            run.silence(5)
            assertEquals(WatchdogState.INTERRUPTED, run.state)
            val detectedAt = run.nowMs
            // Attempts to the background stream now get 404; with the fallback the next one is the main stream.
            run.send(WatchdogEvent.AttemptStarted)
            run.backgroundRefuses()
            run.silence(40)
            run.alarms.single() - detectedAt
        }
        assertEquals(times[0], times[1])
        // The grace period counts from the detection, not from the fallback.
        assertTrue(times[0] in 30_000L..31_000L, "${times[0]}")

        // With a working main stream there is no alarm: it is back after the stabilisation time.
        val run = Run(withFallback = true, config)
        run.connected()
        run.silence(5)
        run.send(WatchdogEvent.AttemptStarted)
        run.backgroundRefuses()
        run.healthy(4)
        assertEquals(WatchdogState.CONNECTED, run.state)
        run.healthy(60)
        assertEquals(emptyList(), run.alarms)
    }

    @Test
    fun `a start that falls back keeps the grace period of the start`() {
        val config = WatchdogConfig(gracePeriod = 30.seconds)
        val run = Run(withFallback = true, config)
        val startAt = run.nowMs
        run.send(WatchdogEvent.Start)
        run.send(WatchdogEvent.AttemptStarted)
        run.backgroundRefuses()
        val ended = mutableListOf<WatchdogEffect>()
        repeat(40) {
            run.nowMs += 1000
            ended += run.watchdog.handle(WatchdogEvent.Tick, run.nowMs)
            if (run.state == WatchdogState.OFF) return@repeat
        }
        // F22a: no alarm before the first connection; the start ends after the grace period from the start.
        assertTrue(ended.any { it is WatchdogEffect.ReportStartFailure })
        assertEquals(emptyList(), run.alarms)
        assertTrue(run.watchdog.snapshot.lastTransitionAtMs - startAt in 30_000L..31_000L)
    }
    @Test
    fun `beside a connection, telling the failure keeps the alarm from coming later`() {
        // AAC: data alone keeps a connection; the failure of its session arrives while it stands.
        fun alarmAfter(tell: Boolean): Long {
            val watchdog = Watchdog(WatchdogConfig(gracePeriod = 30.seconds))
            var now = 1_000_000L
            val alarms = mutableListOf<Long>()
            fun send(event: WatchdogEvent) {
                watchdog.handle(event, now).forEach { if (it is WatchdogEffect.StartAlarm) alarms += now }
                if (event.beginsSession) watchdog.handle(WatchdogEvent.PlaybackStarted, now)
            }
            send(WatchdogEvent.Start)
            send(WatchdogEvent.AudioFormatDetected(continuous = false))
            repeat(3) {
                now += 1000
                send(WatchdogEvent.DataReceived)
                send(WatchdogEvent.AudioDecoded)
                send(WatchdogEvent.Tick)
            }
            check(watchdog.snapshot.state == WatchdogState.CONNECTED)
            val failedAt = now + 200
            now = failedAt
            assertEquals(
                if (tell) FallbackStep.REPORTED else FallbackStep.QUIET,
                BackgroundFallback().attemptFailed(
                    FailedAttempt(background, AttemptFailure.UNREADABLE),
                    main,
                    background,
                    connected = tell,
                ),
            )
            if (tell) send(WatchdogEvent.PlayerError)
            send(WatchdogEvent.AttemptStarted)
            repeat(60) {
                now += 1000
                send(WatchdogEvent.Tick)
            }
            return alarms.single() - failedAt
        }
        val told = alarmAfter(tell = true)
        // Told, the outage begins with the failure: the alarm after the grace period from there.
        assertTrue(told in 29_000L..30_000L, "$told")
        // Kept from the watchdog, only the missing data would show it, a detection time later.
        assertTrue(alarmAfter(tell = false) > told)
    }

    /**
     * The sequence of the device test, in steps of 100 ms with a tick every second: the change to
     * the background stream completes with its first sound, the camera ends the connection 1.3 s
     * later, and then every attempt to the background stream does the same.
     */
    private class EarlyEndRun(grace: Int) {
        val watchdog = Watchdog(WatchdogConfig(gracePeriod = grace.seconds))
        var nowMs = 1_000_000L
        val alarms = mutableListOf<Long>()
        var connectedAgainAt: Long? = null
        var failedAt = 0L

        val state get() = watchdog.snapshot.state

        fun send(event: WatchdogEvent) {
            watchdog.handle(event, nowMs).forEach { if (it is WatchdogEffect.StartAlarm) alarms += nowMs }
            if (event.beginsSession) watchdog.handle(WatchdogEvent.PlaybackStarted, nowMs)
        }

        fun advance(ms: Long, sound: Boolean) = repeat((ms / STEP_MS).toInt()) {
            nowMs += STEP_MS
            if (sound) {
                send(WatchdogEvent.DataReceived)
                send(WatchdogEvent.AudioDecoded)
            }
            if (nowMs % 1000 == 0L) send(WatchdogEvent.Tick)
            if (failedAt > 0 && connectedAgainAt == null && state == WatchdogState.CONNECTED) connectedAgainAt = nowMs
        }

        /** Up to the moment the camera ends the first session of the background stream. */
        fun untilTheEarlyEnd() {
            send(WatchdogEvent.Start)
            send(WatchdogEvent.AudioFormatDetected(continuous = true))
            advance(3_000, sound = true)
            check(state == WatchdogState.CONNECTED)
            send(WatchdogEvent.ModeSwitchStarted)
            send(WatchdogEvent.AttemptStarted)
            advance(300, sound = false)
            advance(1_300, sound = true)
            // The change completed with its first sound, as in the log.
            check(state == WatchdogState.CONNECTED)
            failedAt = nowMs
        }

        fun earlyEnd() = send(WatchdogEvent.PlayerError)

        companion object {
            const val STEP_MS = 100L
        }
    }

    @Test
    fun `an early end that falls back to a working main stream ends the outage without an alarm`() {
        val run = EarlyEndRun(grace = 30)
        run.untilTheEarlyEnd()
        val step = BackgroundFallback().attemptFailed(
            FailedAttempt(background, AttemptFailure.UNREADABLE, soundArrived = true, soundFor = 1_300.milliseconds),
            main,
            background,
            connected = run.state == WatchdogState.CONNECTED,
        )
        assertEquals(FallbackStep.REPORTED, step)
        // Reported: the outage begins with the end, and the next attempt, 1 s later, is the main stream.
        run.earlyEnd()
        assertEquals(WatchdogState.INTERRUPTED, run.state)
        run.advance(1_000, sound = false)
        run.send(WatchdogEvent.AttemptStarted)
        run.advance(300, sound = false)
        run.advance(120_000, sound = true)
        assertEquals(emptyList(), run.alarms)
        assertEquals(WatchdogState.CONNECTED, run.state)
        // Back after the wait, the first sound and the stabilisation time of 3 s.
        val back = checkNotNull(run.connectedAgainAt) - run.failedAt
        assertTrue(back in 4_300L..5_400L, "$back")
    }

    @Test
    fun `an early end that falls back to a failing main stream keeps the alarm on time`() {
        listOf(10, 30, 120).forEach { grace ->
            // Without the fallback, as on the device: every attempt brings 1.3 s of sound and ends.
            val without = EarlyEndRun(grace)
            without.untilTheEarlyEnd()
            without.earlyEnd()
            var attempt = 0
            while (without.alarms.isEmpty() && without.nowMs - without.failedAt < (grace + 60) * 1_000L) {
                attempt++
                without.advance(minOf(1_000L shl (attempt - 1), 10_000L), sound = false)
                without.send(WatchdogEvent.AttemptStarted)
                without.advance(400, sound = false)
                without.advance(1_300, sound = true)
                without.earlyEnd()
            }
            val withoutAt = without.alarms.first() - without.failedAt

            // With it: the main stream, tried 1 s later, brings nothing either.
            val with = EarlyEndRun(grace)
            with.untilTheEarlyEnd()
            with.earlyEnd()
            with.advance(1_000, sound = false)
            with.send(WatchdogEvent.AttemptStarted)
            with.advance((grace + 10) * 1_000L, sound = false)
            assertEquals(1, with.alarms.size, "grace $grace")
            val withAt = with.alarms.single() - with.failedAt

            // The outage counts from the end of the session; the alarm a grace period after it,
            // at the next tick, and never later than without the fallback.
            assertTrue(withAt in grace * 1_000L..grace * 1_000L + 1_000L, "grace $grace: $withAt")
            assertTrue(withAt <= withoutAt, "grace $grace: $withAt, without $withoutAt")
        }
    }
}

/** Issue #179: the player of these runs plays every new session from its beginning. */
private val WatchdogEvent.beginsSession: Boolean
    get() = this == WatchdogEvent.Start || this == WatchdogEvent.AttemptStarted ||
        this == WatchdogEvent.ModeSwitchStarted || this == WatchdogEvent.RenewalStarted
