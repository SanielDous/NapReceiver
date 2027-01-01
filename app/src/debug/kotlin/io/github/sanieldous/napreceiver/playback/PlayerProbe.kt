package io.github.sanieldous.napreceiver.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Debug builds only: a probe of the service player's own position, for the question of big run
 * 51523643807 (review of PR #304). The tests read the position through a MediaController, which
 * extrapolates it between the session's updates (seen about every 3 s): on the API 33 image the
 * real position stood still for 2 to 2.6 s after a short hold while the controller's ran on, and
 * the sound fell behind the camera with the player ready and no wait. This probe reads the
 * player itself.
 *
 * - [positionMs]: the player's position now, for the tests ([LiveLag] and the short holds); main
 *   thread only, as the player wants.
 * - [trackBufferMs]: the size of the audio track's buffer, which lies after the level tap, as the
 *   session's sink reports it (review of #309: where the tests read the sound waiting before the
 *   tap, this is what the output can still hold after it).
 * - While a player is attached, one logcat line a second (tag [TAG]): elapsed realtime, position,
 *   state, playing, the speed set, the player's own buffered duration and the sound of the session that passed the
 *   level tap (review of #309: where the two differ, the output reports late). Logcat only, not the diagnostic log,
 *   whose ring of details the tests read.
 *
 * The release build has its own [PlayerProbe] of stubs, which do nothing; it holds no
 * player and no line of this file. e2e/check-no-probe.sh proves that no line of the probe is in a
 * release APK.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal object PlayerProbe {
    const val TAG = "PlayerProbe"
    private const val EVERY_MS = 1_000L

    private val main = Handler(Looper.getMainLooper())
    private var player: Player? = null
    private var sink: AudioSink? = null
    private var tapSoundMs: () -> Long? = { null }

    private val line = object : Runnable {
        override fun run() {
            val held = player ?: return
            Log.i(
                TAG,
                "player probe: elapsed ${SystemClock.elapsedRealtime()} ms, position ${held.currentPosition} ms, " +
                    "state ${held.playbackState}, playing ${held.isPlaying}, speed ${held.playbackParameters.speed}, buffered ${held.totalBufferedDuration} ms ahead, " +
                    "level tap ${tapSoundMs() ?: "not counted"} ms of the session",
            )
            main.postDelayed(this, EVERY_MS)
        }
    }

    /** Main thread: the service's player from now on, or none, and the sound of the session at the level tap. */
    fun attach(player: Player?, sink: AudioSink? = null, tapSoundMs: () -> Long? = { null }) {
        main.removeCallbacks(line)
        this.player = player
        this.sink = sink
        this.tapSoundMs = tapSoundMs
        if (player != null) main.post(line)
    }

    /** Main thread: the attached player's position, or null without one. */
    fun positionMs(): Long? = player?.currentPosition

    /** Main thread: the attached player's state (Player.STATE_*), or null without one. */
    fun playbackState(): Int? = player?.playbackState

    /**
     * Not on the main thread: the size of the audio track's buffer in ms, read on the player's
     * playback thread, where the sink lives; null without a player, a sink or a track.
     */
    fun trackBufferMs(): Long? {
        check(Looper.myLooper() != Looper.getMainLooper()) { "trackBufferMs waits for the playback thread" }
        // The player and the sink are set on the main thread, so both are read there.
        val held = AtomicReference<Pair<Looper, AudioSink>?>()
        val onMain = CountDownLatch(1)
        main.post {
            val looper = (player as? ExoPlayer)?.playbackLooper
            val attached = sink
            held.set(if (looper != null && attached != null) looper to attached else null)
            onMain.countDown()
        }
        if (!onMain.await(READ_WAIT_MS, TimeUnit.MILLISECONDS)) return null
        val (playback, heldSink) = held.get() ?: return null
        val sizeUs = AtomicReference<Long?>()
        val read = CountDownLatch(1)
        Handler(playback).post {
            sizeUs.set(heldSink.audioTrackBufferSizeUs.takeIf { it != C.TIME_UNSET })
            read.countDown()
        }
        if (!read.await(READ_WAIT_MS, TimeUnit.MILLISECONDS)) return null
        return sizeUs.get()?.let { it / 1_000 }
    }

    private const val READ_WAIT_MS = 2_000L
}
