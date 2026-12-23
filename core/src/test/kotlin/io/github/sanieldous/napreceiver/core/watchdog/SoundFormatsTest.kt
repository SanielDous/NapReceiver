package io.github.sanieldous.napreceiver.core.watchdog

import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.AudioDecoded
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.AudioFormatDetected
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.DataReceived
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.PlaybackStarted
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.Start
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogEvent.Tick
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * F19, F19a and the decision of 22.12.2026 (issue #261): AAC counts as sent continuously, like
 * G.711; every other format keeps F19a.
 */
class SoundFormatsTest {

    @Test
    fun `G711 and AAC count as sent continuously`() {
        // The MIME types Media3 1.11.1 gives PCMA, PCMU, MPEG4-GENERIC and MP4A-LATM.
        for (mime in listOf("audio/g711-alaw", "audio/g711-mlaw", "audio/mp4a-latm", " AUDIO/MP4A-LATM ")) {
            assertTrue(SoundFormats.sentContinuously(mime), mime)
        }
    }

    @Test
    fun `every other format keeps F19a`() {
        // Opus, AMR, AMR-WB, L8 and L16 (audio/raw), AC-3, and a format that is not known.
        for (mime in listOf("audio/opus", "audio/3gpp", "audio/amr-wb", "audio/raw", "audio/ac3", "audio/x-unknown", "", null)) {
            assertFalse(SoundFormats.sentContinuously(mime), mime.toString())
        }
    }

    @Test
    fun `an AAC camera whose sound stops while its picture goes on falls into an outage and alarms`() {
        val h = Harness(SoundFormats.AAC)
        h.dataOnly(4)
        assertEquals(WatchdogState.CONNECTED, h.state)
        h.dataOnly(1)
        assertEquals(WatchdogState.INTERRUPTED, h.state)
        assertEquals(OutageCause.NO_AUDIO, h.watchdog.snapshot.cause)
        h.dataOnly(30)
        assertEquals(WatchdogState.ALARM, h.state)
    }

    @Test
    fun `an Opus camera whose sound stops while its picture goes on stays connected`() {
        val h = Harness("audio/opus")
        h.dataOnly(600)
        assertEquals(WatchdogState.CONNECTED, h.state)
    }

    @Test
    fun `an AAC camera with sound in every second stays connected`() {
        val h = Harness(SoundFormats.AAC)
        repeat(600) {
            h.nowMs += 1000
            h.send(DataReceived)
            h.send(AudioDecoded)
            h.send(Tick)
        }
        assertEquals(WatchdogState.CONNECTED, h.state)
    }

    /** A watchdog connected to a camera whose sound has [mime], with a fake clock. */
    private class Harness(mime: String) {
        val watchdog = Watchdog(WatchdogConfig())
        var nowMs = 1_000_000L

        val state get() = watchdog.snapshot.state

        init {
            send(Start)
            send(PlaybackStarted)
            send(AudioFormatDetected(SoundFormats.sentContinuously(mime)))
            send(DataReceived)
            send(AudioDecoded)
            check(state == WatchdogState.CONNECTED) { "expected CONNECTED but was $state" }
        }

        fun send(event: WatchdogEvent) {
            watchdog.handle(event, nowMs)
        }

        /** Lets time pass with data on the wire (the picture) but no decoded sound. */
        fun dataOnly(seconds: Int) = repeat(seconds) {
            nowMs += 1000
            send(DataReceived)
            send(Tick)
        }
    }
}
