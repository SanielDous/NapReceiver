package io.github.sanieldous.napreceiver

import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
 * When the emulator's audio driver fails writes during the probe ("pcm_writei failed", the
 * speaker then plays nothing), nothing is measured and the probe is skipped with that reason. The
 * API 35 and 36 images do that now and then, most in the first minutes after boot (2 of 6 probes
 * each in trial 51600394062), where e2e/big-run/allowed-skips.txt allows it "at times"; anywhere
 * else such a skip turns the run red, as every unexpected skip.
 */
@RunWith(AndroidJUnit4::class)
open class EarDelayProbeTest : ShortHoldSessions() {

    @Test
    fun theCamerasSoundReachesTheSpeakerInTime() {
        val audio = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(AudioManager::class.java)
        val volumeBefore = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
        try {
            startConnected()
            SystemClock.sleep(SETTLED_MS)
            // What sits where just before the hold, so that a late sound can be told apart: queued in
            // the app before the output (N3) or in the image's output (its AudioTrack and mixer).
            val output = audioOutput()
            val load = shell("cat /proc/loadavg").trim()
            val player = playerNow()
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
            assumeTrue(
                "Nothing measured: the emulator's audio driver failed ${errors.size} writes (\"pcm_writei failed\") during the " +
                    "probe, so its speaker played nothing whatever the app did. $result",
                errors.isEmpty(),
            )
            assertTrue("The camera's tone was not heard at the speaker before the hold: $result", stop.toneBefore)
            val delay = stop.stopMs
            assertTrue(
                "The camera's sound reached the speaker later than $MAX_DELAY_MS ms after the stream: $result",
                delay != null && delay <= MAX_DELAY_MS,
            )
        } finally {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, volumeBefore, 0)
        }
    }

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
        const val OUTPUT_LINES = 40
        val OUTPUT_FIGURES = listOf("Latency", "Normal frame count", "Frames written", "Hal frame count", "Last write occurred", "Standby:")

        /** After the start: the player's first seconds, which Media3 plays slower (run 51562671712). */
        const val SETTLED_MS = 15_000L

        /** Longer than [MAX_DELAY_MS] by a gap the ear can hear, and below the detection time (3 s). */
        const val HOLD_MS = 2_300L

        /** The ear listens this long after the hold, for the gap to end. */
        const val AFTER_MS = 1_000L

        const val MAX_DELAY_MS = 2_000L
    }
}
