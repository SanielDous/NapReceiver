package io.github.sanieldous.napreceiver.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player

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
 * - While a player is attached, one logcat line a second (tag [TAG]): elapsed realtime, position,
 *   state, playing, the speed set, the player's own buffered duration and the sound of the session that passed the
 *   level tap (review of #309: where the two differ, the output reports late). Logcat only, not the diagnostic log,
 *   whose ring of details the tests read.
 *
 * The release build has its own [PlayerProbe] with [attach] alone, which does nothing; it holds no
 * player and no line of this file. e2e/check-no-probe.sh proves that no line of the probe is in a
 * release APK.
 */
internal object PlayerProbe {
    const val TAG = "PlayerProbe"
    private const val EVERY_MS = 1_000L

    private val main = Handler(Looper.getMainLooper())
    private var player: Player? = null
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
    fun attach(player: Player?, tapSoundMs: () -> Long? = { null }) {
        main.removeCallbacks(line)
        this.player = player
        this.tapSoundMs = tapSoundMs
        if (player != null) main.post(line)
    }

    /** Main thread: the attached player's position, or null without one. */
    fun positionMs(): Long? = player?.currentPosition
}
