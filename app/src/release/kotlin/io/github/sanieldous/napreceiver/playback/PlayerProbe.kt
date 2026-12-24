package io.github.sanieldous.napreceiver.playback

import androidx.media3.common.Player

/**
 * The release build has no probe of the player (see the debug build's file): it holds nothing and
 * reads nothing. [positionMs] exists only so that the emulator tests, which the release smoke job
 * compiles against this build, compile; it always says "no player".
 */
internal object PlayerProbe {
    @Suppress("UNUSED_PARAMETER")
    fun attach(player: Player?, tapSoundMs: () -> Long? = { null }) = Unit

    fun positionMs(): Long? = null
}
