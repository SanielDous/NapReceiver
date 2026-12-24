package io.github.sanieldous.napreceiver.playback

import androidx.media3.common.Player

/** The release build has no probe of the player (see the debug build's file): it holds nothing. */
internal object PlayerProbe {
    @Suppress("UNUSED_PARAMETER")
    fun attach(player: Player?) = Unit
}
