package io.github.sanieldous.napreceiver.core.stream

import io.github.sanieldous.napreceiver.core.watchdog.Watchdog
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogConfig
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEffect
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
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
    ): FallbackStep = fallback.attemptFailed(
        FailedAttempt(url, failure, soundArrived = sound, dataUntilEnd = dataUntilEnd, wayStood = wayStood),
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
    ): Boolean = step(fallback, failure, url, sound, bg, dataUntilEnd, wayStood) != FallbackStep.NONE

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
    fun `a session that brought sound failed as an outage, not as a stream`() {
        val fallback = BackgroundFallback()
        assertFalse(failed(fallback, AttemptFailure.UNREADABLE, sound = true))
        assertFalse(fallback.active)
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
            fun send(event: WatchdogEvent) = watchdog.handle(event, now).forEach { if (it is WatchdogEffect.StartAlarm) alarms += now }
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
}
