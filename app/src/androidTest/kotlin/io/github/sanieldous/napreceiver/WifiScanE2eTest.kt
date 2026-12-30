package io.github.sanieldous.napreceiver

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F19: a Wi-Fi scan of the phone while the camera plays is no outage. Phones scan: Android looks for
 * a better Wi-Fi at every screen-on and some seconds after, and apps ask for scans. The radio leaves
 * the camera's channel for that, so the stream may stall for a moment.
 *
 * The big run keeps the emulator from scanning by itself (e2e/quiet-emulator.sh), because on the
 * virtual Wi-Fi a scan can lose a packet, after which TCP waits for its repetition: gaps of 0.6 to
 * 2 s were seen. Here [SCANS] scans are asked for on purpose, one after the other, in a session that
 * plays: the state must stay CONNECTED, with no attempt to reconnect, at the shortest detection time
 * (3 s, [ShortHoldSessions.SETTINGS]). How long the sound stood still is logged, not asserted: a
 * short gap may be heard once (working assumption on the owner's question, issue #381), and how a
 * real Wi-Fi behaves during a scan is a device test (spec 13.5). A scan during a connect is left
 * out: the connect may fail there, and the next attempt brings the camera back (F16).
 *
 * Only the big run runs this class (bigRunOnly in e2e/shard-args.sh).
 */
@RunWith(AndroidJUnit4::class)
class WifiScanE2eTest : ShortHoldSessions() {

    @Test
    fun wifiScansWhileTheCameraPlaysAreNoOutage() {
        startConnected()
        settle()
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        val begunAt = System.currentTimeMillis()
        var longestStillMs = 0L
        repeat(SCANS) { index ->
            val scansBefore = completedScans(begunAt)
            val scanAt = SystemClock.elapsedRealtime()
            Phone.shell("cmd wifi start-scan")
            // The whole detection time and more after each scan, so that an outage would show.
            val until = SystemClock.elapsedRealtime() + WATCH_MS
            var buffers = meter.totalBuffers
            var lastSoundAt = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() < until) {
                val now = SystemClock.elapsedRealtime()
                if (meter.totalBuffers != buffers) {
                    buffers = meter.totalBuffers
                    lastSoundAt = now
                }
                longestStillMs = maxOf(longestStillMs, now - lastSoundAt)
                assertEquals("state during scan ${index + 1}:\n${DiagnosticLog.text()}", WatchdogState.CONNECTED, MonitorMode.state)
                SystemClock.sleep(POLL_MS)
            }
            // The control: a scan the image refused would prove nothing.
            assertTrue("scan ${index + 1} completed", completedScans(begunAt) > scansBefore)
            Log.i(TAG, "scan ${index + 1}: the relay waited for the camera ${relay().readPauses(scanAt).map { it.lastsMs }} ms")
        }
        Log.i(TAG, "$SCANS Wi-Fi scans while playing: no new sound for at most $longestStillMs ms")
        assertFalse("no interruption: ${DiagnosticLog.text()}", "-> INTERRUPTED" in DiagnosticLog.text())
        assertFalse("no reconnect: ${DiagnosticLog.text()}", "reconnect attempt" in DiagnosticLog.text())
    }

    /** The scans Android's log says completed since [sinceMs] (wall clock). */
    private fun completedScans(sinceMs: Long): Int = NetworkSpan.completedScans().count { it >= sinceMs }

    private companion object {
        const val SCANS = 6
    }
}
