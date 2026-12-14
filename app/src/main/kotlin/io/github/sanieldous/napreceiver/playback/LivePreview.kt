package io.github.sanieldous.napreceiver.playback

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import io.github.sanieldous.napreceiver.core.audio.AudioLevel
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import java.util.concurrent.atomic.AtomicInteger

/** Issue #114: what the check of the camera screen found, with the stream still playing if it plays. */
class LiveCheck(
    val result: ConnectionTestResult,
    /** Decoded sound of the stream arrived in time (F19 counts decoded sound, not tracks). */
    val soundArrived: Boolean,
    /** The stream, muted, for the live picture and the level. Null if it does not play. */
    val preview: LivePreview?,
)

/**
 * Issue #114: the stream of a check that passed, kept playing muted while the check page shows it,
 * so that the user sees the picture and the level move when something makes a noise near the
 * camera. Its owner releases it on every way out (page left, screen left, app in the background,
 * monitoring started, a new check); [release] may be called more than once. Main thread only.
 */
class LivePreview internal constructor(private val exoPlayer: ExoPlayer, private val level: LevelMeter) {

    private var released = false

    init {
        open.incrementAndGet()
    }

    val player: Player get() = exoPlayer

    /** The level of the last decoded sound, in dBFS. */
    val levelDbfs: Double get() = if (released) AudioLevel.SILENCE_DBFS else level.currentDbfs

    fun release() {
        if (released) return
        released = true
        exoPlayer.release()
        open.decrementAndGet()
    }

    companion object {
        /** How many players of checks are not released. For the tests, which check it is 0 after every way out. */
        val open = AtomicInteger(0)
    }
}
