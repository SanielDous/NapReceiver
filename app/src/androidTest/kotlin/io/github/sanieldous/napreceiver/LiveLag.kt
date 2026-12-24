package io.github.sanieldous.napreceiver

import android.content.ComponentName
import android.os.SystemClock
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.PlayerProbe
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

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
     * The median of [READINGS] readings [GAP_MS] apart, in ms: the controller's position is an
     * estimate between the session's updates.
     */
    fun measureMs(): Long {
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
     * The probe (test/real-position-probe): the same median, read from the service player's own
     * position ([PlayerProbe], debug builds) instead of the controller's estimate; null without a
     * player. Logged beside [measureMs], asserted nowhere yet.
     */
    fun measureRealMs(): Long? {
        check(relay.firstSoundAtMs > 0) { "the relay passed no sound" }
        val readings = (1..READINGS).mapNotNull {
            if (it > 1) SystemClock.sleep(GAP_MS)
            val position = AtomicReference<Long?>()
            instrumentation.runOnMainSync { position.set(PlayerProbe.positionMs()) }
            position.get()?.let { at -> SystemClock.elapsedRealtime() - relay.firstSoundAtMs - at }
        }
        return readings.sorted().getOrNull(readings.size / 2)
    }

    /** Both measures, for a log line: "controller X ms, player Y ms". */
    fun bothMs(): String {
        val controller = measureMs()
        return "controller $controller ms, player ${measureRealMs() ?: "none"} ms"
    }

    override fun close() {
        instrumentation.runOnMainSync { controller.release() }
    }

    private fun <T> onMain(ask: () -> Future<T>): T {
        val future = AtomicReference<Future<T>>()
        instrumentation.runOnMainSync { future.set(ask()) }
        return future.get().get(CONTROLLER_S, TimeUnit.SECONDS)
    }

    companion object {
        /** N3: the most the sound may lag behind the camera; asserted after the return with #309. */
        const val MOST_MS = 2_000L
        private const val READINGS = 5
        private const val GAP_MS = 200L
        private const val CONTROLLER_S = 10L
    }
}
