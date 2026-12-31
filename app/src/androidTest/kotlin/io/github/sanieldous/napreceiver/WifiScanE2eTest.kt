package io.github.sanieldous.napreceiver

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F16, F18: a Wi-Fi scan of the phone while the camera plays never ends in an alarm, and the sound
 * comes back by itself. Phones scan: Android looks for a better Wi-Fi at every screen-on and some
 * seconds after, and apps ask for scans.
 *
 * The big run keeps the emulator from scanning by itself as far as its image lets it
 * (e2e/quiet-emulator.sh). Here [SCANS] full scans are asked for on purpose, one after the other, in
 * a session that plays. On the images of API 33 to 36 such a scan takes about 3.8 s, in which nothing
 * of the camera arrives; "no outage" cannot be asked there: at the shortest detection time (3 s)
 * "Unterbrochen" is what F19 demands, and it came 3 s after the last data (big run 52663675394). On
 * API 37.2 a scan takes about 8.6 s, and some of them were an outage as well (big run 52672697472).
 * That whole seconds are lost is the emulator's virtual Wi-Fi; how a real one behaves during a scan is a device test (spec
 * 13.5). A short gap may be heard once (N8, the owner's decision in issue #381). So the length of
 * the stall and whether it became an outage are logged, not asserted.
 *
 * Only the big run runs this class (bigRunOnly in e2e/shard-args.sh).
 */
@RunWith(AndroidJUnit4::class)
class WifiScanE2eTest : ShortHoldSessions() {

    @Test
    fun wifiScansWhileTheCameraPlaysEndInNoAlarm() {
        startConnected()
        settle()
        val meter = checkNotNull(MonitorMode.levelMeter) { "the service publishes its level meter" }
        repeat(SCANS) { index ->
            val scan = "scan ${index + 1}"
            val askedAt = System.currentTimeMillis()
            val began = SystemClock.elapsedRealtime()
            var interrupted = false
            Phone.shell("cmd wifi start-scan")
            // The control: a scan the image refused would prove nothing.
            waitUntil("$scan completed", SCAN_MS) {
                interrupted = interrupted || MonitorMode.state == WatchdogState.INTERRUPTED
                NetworkSpan.completedScans().any { it >= askedAt }
            }
            val tookMs = SystemClock.elapsedRealtime() - began
            // The watchdog looks once a second: an outage of this scan may show only at its next look.
            SystemClock.sleep(TICK_MS)
            interrupted = interrupted || MonitorMode.state == WatchdogState.INTERRUPTED
            val buffers = meter.totalBuffers
            // Within less than the grace period (30 s), or the alarm would come.
            waitUntil("connected with new sound after $scan", BACK_MS) {
                interrupted = interrupted || MonitorMode.state == WatchdogState.INTERRUPTED
                MonitorMode.state == WatchdogState.CONNECTED && meter.totalBuffers > buffers
            }
            Log.i(
                TAG,
                "$scan took $tookMs ms, an outage: $interrupted, the relay waited for the camera " +
                    "${relay().readPauses(began).map { it.lastsMs }} ms, back ${SystemClock.elapsedRealtime() - began - tookMs} ms after it",
            )
            settle()
        }
        waitUntil("connected at the end", BACK_MS) { MonitorMode.state == WatchdogState.CONNECTED }
        assertFalse("no alarm: ${DiagnosticLog.text()}", "-> ALARM" in DiagnosticLog.text())
    }

    private companion object {
        const val SCANS = 3

        /** A full scan took 3.8 s on API 33 to 36 and 8.6 s on 37.2. */
        const val SCAN_MS = 20_000L
        const val BACK_MS = 20_000L
        const val TICK_MS = 1_500L
    }
}
