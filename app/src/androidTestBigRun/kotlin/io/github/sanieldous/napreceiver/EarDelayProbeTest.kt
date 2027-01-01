package io.github.sanieldous.napreceiver

import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real delay from the camera's stream to the emulator's speaker, heard by the host's ear
 * (e2e/host-ear.py), where the player's reported position cannot be trusted (issue #348: on the
 * API 33 image the reported position falls behind the speaker by about 0.4 ms per second of
 * uptime, while the real delay stays flat; run 51579623294). Big run only, in the versions block:
 * once before the classes of shard 1 and once after them ([EarDelayProbeLastTest]), on the same
 * emulator, so that a delay that grows with the emulator's uptime shows (e2e/README.md, "Images
 * that report their play position late").
 *
 * The app plays the test camera as usual. Once the start has settled, the relay holds the stream
 * for [HOLD_MS], below the detection time. The moment the hold begins is marked in the ear's
 * recording; the camera's 1000 Hz tone stops at the speaker when the sound the app held when the
 * stream stopped has played out, one real delay later. Only the first hold of a session counts: in
 * run 51579623294 later holds heard no gap at all, because the sound that came in a burst after
 * the first hold outlasts the next one.
 *
 * The bound, [MAX_DELAY_MS]: run 51579623294 heard the tone stop 720 to 1000 ms after the hold
 * began (12 sessions on API 33, from 195 to 1953 s of uptime, early and late alike), and the
 * specification allows the sound 2 s behind the camera. 2 s is that limit and twice the most
 * that was measured. The hold is longer than the bound, so that a delay beyond it can be heard
 * as one and not as no gap.
 *
 * The probe first waits until the speaker plays the test's own tone steadily and starts the app
 * while that tone holds the output open (as block 7 waits for its speaker). When the emulator's
 * audio driver still fails writes during the probe ("pcm_writei failed", the speaker then plays
 * nothing), or the speaker never steadies, nothing is measured. The probe then measures once more in
 * a new session; a measurement is never repeated, whatever it says. Without one in the second try it
 * is skipped with that reason. The
 * API 35 and 36 images do that now and then, most in the first minutes after boot (2 of 6 probes
 * each in trial 51600394062), where e2e/big-run/allowed-skips.txt allows it "at times"; anywhere
 * else such a skip turns the run red, as every unexpected skip.
 *
 * Nothing is measured either when the sound had already stopped before the hold because no data of
 * the camera arrived around a Wi-Fi scan of the emulator ([NetworkSpan]): in big run 51802830370 the
 * tone "stopped" 0 ms after the hold that way. The hold is then not made. Sound that stopped before
 * the hold while the camera's data kept arriving is a failure. Each Android version still needs one
 * measured early and one measured late probe (verdict.py).
 */
@RunWith(AndroidJUnit4::class)
open class EarDelayProbeTest : ShortHoldSessions() {

    @Test
    fun theCamerasSoundReachesTheSpeakerInTime() {
        var nothing = measure() ?: return
        repeat(FURTHER_TRIES) {
            Log.w(TAG_PROBE, "ear probe: once more, in a new session: $nothing")
            // A session of its own, as if the test began anew: only the first hold of one counts.
            tearDown()
            setUp()
            nothing = measure() ?: return
        }
        assumeTrue(nothing, false)
    }

    /**
     * One measurement, which fails as the test does. Returns why nothing was measured when the emulator's
     * audio driver failed, and only then; null once the delay was measured and is within the bound.
     */
    private fun measure(): String? {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audio = context.getSystemService(AudioManager::class.java)
        val volumeBefore = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
        try {
            // The instrument first (review of #275, round 4, S1): on the API 35 and 36 images a driver
            // that fails stays failed while its stream is open, and in trial 51656579230 it was failing
            // already when the probe began (5 of 6 probes on 35 measured nothing). Wait until the
            // speaker plays the test's own tone steadily, closing the stream between tries, and start
            // the app while that tone still holds the stream open. A speaker that never steadies
            // measures nothing: a skip, as a driver error during the probe.
            val steady = runCatching {
                HostEar.waitUntilTheSpeakerIsSteady(context, STEADY_S, STEADY_WITHIN_MS) { startConnected() }
            }
            steady.exceptionOrNull()?.let { if (it !is HostAudioBroken) throw it }
            if (steady.isFailure) return "Nothing measured: ${steady.exceptionOrNull()?.message}"
            SystemClock.sleep(SETTLED_MS - LAST_STRETCH_MS)
            val dryBefore = lastDryLine()
            val stretch = NetworkSpan.begin(relay())
            SystemClock.sleep(LAST_STRETCH_MS)
            // What sits where just before the hold, so that a late sound can be told apart: queued in
            // the app before the output (N3) or in the image's output (its AudioTrack and mixer).
            val output = audioOutput()
            val load = shell("cat /proc/loadavg").trim()
            val player = playerNow()
            val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
            val buffers = meter.totalBuffers
            SystemClock.sleep(SOUND_WITHIN_MS)
            if (meter.totalBuffers == buffers || lastDryLine() != dryBefore) {
                val network = stretch.end(SoundWatch.DRY_PAUSE_MS)
                val stopped = "The sound had stopped before the hold: $network. The player: $player"
                Log.i(TAG_PROBE, "ear probe: $stopped")
                assumeTrue("Nothing measured. $stopped", NetworkSpan.ENVIRONMENT !in network)
                throw AssertionError("$stopped\n${DiagnosticLog.text()}")
            }
            val since = System.currentTimeMillis()
            val uptime = SystemClock.elapsedRealtime()
            val at = HostEar.markAt("ear probe: the relay holds the stream, uptime $uptime ms")
            relay().holdingMedia = true
            SystemClock.sleep(HOLD_MS)
            relay().holdingMedia = false
            HostEar.mark("ear probe: the relay lets the stream go")
            val stop = HostEar.toneStop(at, HOLD_MS + AFTER_MS)
            val errors = HostEar.driverErrorTimes(since - HostAudioSpans.LOOKBACK_MS, System.currentTimeMillis())
            val result = "uptime $uptime ms: tone before the hold ${stop.toneBeforeDbfs} dBFS (1500 Hz ${stop.controlBeforeDbfs}), " +
                "the tone stopped ${stop.stopMs?.let { "$it ms" } ?: "not within $HOLD_MS ms"} after the hold began " +
                "(bound $MAX_DELAY_MS ms); ${errors.size} driver write errors; the ear's stretch: ${stop.file}; " +
                "at the hold: load $load; the player: $player; the output: $output"
            Log.i(TAG_PROBE, "ear probe: $result")
            if (errors.isNotEmpty()) {
                return "Nothing measured: the emulator's audio driver failed ${errors.size} writes (\"pcm_writei failed\") during the " +
                    "probe, so its speaker played nothing whatever the app did. $result"
            }
            assertTrue("The camera's tone was not heard at the speaker before the hold: $result", stop.toneBefore)
            // Review of #275, round 4, S2: "heard" needs -60 dBFS, "stopped" is the first 200 ms under
            // -50 dBFS; a tone between the two would stop at 0 ms having measured nothing. The tone
            // arrives at about -18 dBFS on every image (trial 51656579230), the least delay measured
            // is 580 ms.
            assertTrue(
                "The camera's tone was too faint before the hold to measure when it stops (at least $TONE_BEFORE_DBFS dBFS): $result",
                stop.toneBeforeDbfs >= TONE_BEFORE_DBFS,
            )
            val delay = stop.stopMs
            assertTrue(
                "The tone stopped less than $LEAST_DELAY_MS ms after the hold began, sooner than any sound can leave the speaker: " +
                    "not a measurement. $result",
                delay == null || delay >= LEAST_DELAY_MS,
            )
            assertTrue(
                "The camera's sound reached the speaker later than $MAX_DELAY_MS ms after the stream: $result",
                delay != null && delay <= MAX_DELAY_MS,
            )
            return null
        } finally {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, volumeBefore, 0)
        }
    }

    private fun lastDryLine(): String? = DiagnosticLog.text().lines().lastOrNull { "sound output ran dry" in it }

    /**
     * The output's own figures from `dumpsys media.audio_flinger`: per output thread its latency,
     * frame counts and frames written, and the row of each track (server position, frame count,
     * frames ready, underruns, latency), joined into one line.
     */
    private fun audioOutput(): String {
        val lines = shell("dumpsys media.audio_flinger").lines()
        val picked = mutableListOf<String>()
        var tracks = false
        for (line in lines) {
            val text = line.trim()
            when {
                "FrmCnt" in text || "Server" in text && "Client" in text -> { tracks = true; picked += text }
                tracks && text.isNotEmpty() && (text.first().isDigit() || text.first() in "AFPS ") && picked.size < OUTPUT_LINES -> picked += text
                OUTPUT_FIGURES.any { it in text } -> { tracks = false; picked += text }
                else -> tracks = false
            }
            if (picked.size >= OUTPUT_LINES) break
        }
        return picked.joinToString(" | ")
    }

    private fun shell(command: String): String =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
        }

    private companion object {
        const val TAG_PROBE = "EarDelayProbe"

        /** After a measurement that the emulator's audio driver spoiled. */
        const val FURTHER_TRIES = 1
        const val OUTPUT_LINES = 40
        val OUTPUT_FIGURES = listOf("Latency", "Normal frame count", "Frames written", "Hal frame count", "Last write occurred", "Standby:")

        /** After the start: the player's first seconds, which Media3 plays slower (run 51562671712). */
        const val SETTLED_MS = 15_000L

        /** The end of [SETTLED_MS], in which the sound must not have stopped. */
        const val LAST_STRETCH_MS = 3_000L

        /** New sound comes at least this often while the camera's data arrives (a block is 128 ms at the most seen). */
        const val SOUND_WITHIN_MS = 500L

        /** Longer than [MAX_DELAY_MS] by a gap the ear can hear, and below the detection time (3 s). */
        const val HOLD_MS = 2_300L

        /** The ear listens this long after the hold, for the gap to end. */
        const val AFTER_MS = 1_000L

        const val MAX_DELAY_MS = 2_000L

        /** Well above the ear's stop level (-50 dBFS); the tone arrives at about -18 dBFS. */
        const val TONE_BEFORE_DBFS = -40.0

        /** Less is no delay but an ear that heard no tone to stop (least measured: 580 ms). */
        const val LEAST_DELAY_MS = 200L

        /** Seconds of the test's own tone heard without a driver error before the app starts. */
        const val STEADY_S = 3

        /** How long the speaker may take to steady; past it the probe measures nothing. */
        const val STEADY_WITHIN_MS = 60_000L
    }
}
