package io.github.sanieldous.napreceiver

import android.content.ComponentName
import android.os.SystemClock
import android.util.Log
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.PlayerProbe
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assume.assumeTrue

/**
 * N3 (at most 2 s behind the camera): how far behind the camera the player plays the sound of the
 * session that [relay] carries. The relay notes when it passed the session's first sound packet;
 * the player's position counts the sound's time from about that packet (Media3 1.11.1 takes the
 * time of the sound from the `rtptime` of `RTP-Info`, which the test camera's first packet
 * carries). So the time since that packet less the position is what arrived and is not played
 * yet, as the probe of run 51443274695 measured it ("wall-pos"). One session only: a new
 * connection starts a new count. Needs a relay with filtering.
 */
internal class LiveLag(private val relay: TcpRelay) : AutoCloseable {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val controller: MediaController = onMain {
        MediaController.Builder(context, SessionToken(context, ComponentName(context, MonitorService::class.java))).buildAsync()
    }

    /**
     * The median of [READINGS] readings [GAP_MS] apart, in ms, from the service player's own
     * position ([PlayerProbe], debug builds). Not the controller's: a MediaController extrapolates
     * the position between the session's updates (about 3 s apart) at the nominal speed, so on an
     * output that runs slow it reads too little lag until the next update (review of #304, big run
     * 51523643807). Fails without a player.
     *
     * A release build has no probe (review of #309: the release block of the big run runs the
     * short holds). There it is [measureControllerMs], and the log says so. That figure can only
     * read too little lag, never too much, so an assertion "at most" on it can miss a lag but never
     * fail for one that is not there; the debug runs keep the strict figure.
     */
    fun measureMs(): Long {
        if (positionReportedLate) {
            val beforeTapMs = checkNotNull(measureTapMedianMs()) { "the level tap does not count the sound of this stream" }
            val trackMs = trackBufferMs()
            return (beforeTapMs + trackMs).also {
                Log.i(TAG, "live lag $it ms: $beforeTapMs ms before the level tap and the audio track's buffer of $trackMs ms; this image reports its position late (issue #348)")
            }
        }
        if (!fromPlayer) {
            return measureControllerMs().also { Log.i(TAG, "live lag $it ms from the controller's estimate: a release build has no probe of the player") }
        }
        return measurePlayerMs()
    }

    /**
     * The size of the session's audio track buffer in ms, from its sink ([PlayerProbe], debug
     * builds). It lies after the level tap, so on an image that reports its position late
     * [measureMs] adds it to the sound before the tap: the track holds at most this much, so the
     * sum counts no less than the lag read from the position counts on the other images (review of
     * #309, round 4; the tap's own figure can be below zero, -81 ms on API 33, where the camera
     * delivered ahead of the clock; without the track the controlling hold of [ShortHoldE2eTest]
     * was 400 ms against a track of 4000 frames of the decoder's 8 kHz, about 500 ms, and did not
     * run the output dry on API 33, big run 51656579230). Fails without a track. A release build has no
     * probe, so there the test is skipped: on an image that reports its position late nothing else tells the lag.
     */
    fun trackBufferMs(): Long {
        assumeTrue("Only the debug build has the probe that reads the audio track's buffer (PlayerProbe)", BuildConfig.DEBUG)
        return checkNotNull(PlayerProbe.trackBufferMs()) { "the session has no audio track to read the buffer of" }
    }

    /** Whether [measureMs] reads the service player's own position: in debug builds, which have the probe. */
    val fromPlayer: Boolean get() = BuildConfig.DEBUG && !positionReportedLate

    /**
     * Issue #348: the instrumentation argument `positionReportedLate=true` names an image whose
     * sound output reports its position late while the sound is on time (e2e/README.md lists them
     * and why). There [measureMs] reads the sound waiting before the level tap and adds the audio
     * track's buffer ([trackBufferMs]) instead of reading the position. Off unless the argument
     * says so.
     */
    private val positionReportedLate: Boolean = reportedLate()

    /** The median of [READINGS] readings of [measureTapMs], or null where the tap does not count. */
    private fun measureTapMedianMs(): Long? {
        val readings = (1..READINGS).map {
            if (it > 1) SystemClock.sleep(GAP_MS)
            measureTapMs() ?: return null
        }
        return readings.sorted()[READINGS / 2]
    }

    private fun measurePlayerMs(): Long {
        check(relay.firstSoundAtMs > 0) { "the relay passed no sound" }
        val readings = (1..READINGS).map {
            if (it > 1) SystemClock.sleep(GAP_MS)
            val position = AtomicReference<Long?>()
            instrumentation.runOnMainSync { position.set(PlayerProbe.positionMs()) }
            val at = checkNotNull(position.get()) { "the service has no player to read the position of" }
            SystemClock.elapsedRealtime() - relay.firstSoundAtMs - at
        }
        return readings.sorted()[READINGS / 2]
    }

    /** The same median from the controller's estimate of the position, for the log beside [measureMs]. */
    fun measureControllerMs(): Long {
        check(relay.firstSoundAtMs > 0) { "the relay passed no sound" }
        val readings = (1..READINGS).map {
            if (it > 1) SystemClock.sleep(GAP_MS)
            val position = AtomicReference<Long>()
            instrumentation.runOnMainSync { position.set(controller.currentPosition) }
            SystemClock.elapsedRealtime() - relay.firstSoundAtMs - position.get()
        }
        return readings.sorted()[READINGS / 2]
    }

    /** What the controller says the player holds ahead of its position, in ms. */
    fun bufferedMs(): Long {
        val buffered = AtomicReference<Long>()
        instrumentation.runOnMainSync { buffered.set(controller.totalBufferedDuration) }
        return buffered.get()
    }

    /**
     * Review of #309: the same lag from the level tap instead of the position, logged only: the
     * time since the session's first sound packet less the sound of the session that passed the
     * tap, that is what waits before the output. It leaves out the audio track's buffer after the
     * tap ([trackBufferMs]). Where it is much smaller than [measureMs], the output reports its position late or holds
     * sound after the decoder; which of the two oracles is right on the API 33 image is decided
     * with a measurement by ear. Null where the tap does not count.
     */
    fun measureTapMs(): Long? {
        check(relay.firstSoundAtMs > 0) { "the relay passed no sound" }
        val tap = AtomicReference<Long?>()
        instrumentation.runOnMainSync { tap.set(MonitorMode.levelMeter?.sessionSoundMs()) }
        return tap.get()?.let { SystemClock.elapsedRealtime() - relay.firstSoundAtMs - it }
    }

    /** All measures, for a log line: "player X ms, controller Y ms, level tap Z ms". */
    fun bothMs(): String =
        "player ${if (BuildConfig.DEBUG) "${measurePlayerMs()} ms" else "not read (release build)"}, controller ${measureControllerMs()} ms, " +
            "level tap ${measureTapMs() ?: "not counted"} ms"

    override fun close() {
        instrumentation.runOnMainSync { controller.release() }
    }

    private fun <T> onMain(ask: () -> Future<T>): T {
        val future = AtomicReference<Future<T>>()
        instrumentation.runOnMainSync { future.set(ask()) }
        return future.get().get(CONTROLLER_S, TimeUnit.SECONDS)
    }

    companion object {
        /** N3: the most the sound may lag behind the camera; asserted after the picture's return (#309). */
        const val MOST_MS = 2_000L
        private const val READINGS = 5
        private const val GAP_MS = 200L
        private const val CONTROLLER_S = 10L
        private const val TAG = "LiveLag"
        private const val POSITION_REPORTED_LATE = "positionReportedLate"

        /** Whether this run names its image as one that reports the position late (issue #348). */
        fun reportedLate(): Boolean = InstrumentationRegistry.getArguments().getString(POSITION_REPORTED_LATE) == "true"
    }
}
