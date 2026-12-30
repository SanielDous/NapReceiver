package io.github.sanieldous.napreceiver.playback

import androidx.media3.common.Player
import androidx.media3.exoplayer.audio.AudioSink

/**
 * The release build has no probe of the player (see the debug build's file): it holds nothing and
 * reads nothing. [positionMs], [playbackState] and [trackBufferMs] exist only so that the emulator tests, which
 * the release smoke job compiles against this build, compile; they always say "no player".
 */
internal object PlayerProbe {
    @Suppress("UNUSED_PARAMETER")
    fun attach(player: Player?, sink: AudioSink? = null, tapSoundMs: () -> Long? = { null }) = Unit

    fun positionMs(): Long? = null

    fun playbackState(): Int? = null

    fun trackBufferMs(): Long? = null
}
