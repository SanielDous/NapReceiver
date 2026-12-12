package io.github.sanieldous.napreceiver.playback

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.CopyOnWriteArraySet

/**
 * What the media session, and with it the media card of Android, gets to see of the player.
 *
 * - The title is the state of the watchdog, not a fixed text. A card that says "monitoring is
 *   running" during an outage would be a lie.
 * - Play, pause, stop and seeking are not offered. Nobody should be able to silence the monitor
 *   from the lock screen by accident; the service offers its own "mute" and "stop" on the card,
 *   and both ask before they act.
 * - Audio attributes, track selection and speed cannot be changed through the session either.
 *

 * The service itself keeps using the real player. Main thread only.
 */
@OptIn(UnstableApi::class)
class SessionPlayer(player: Player) : ForwardingPlayer(player) {

    private val listeners = CopyOnWriteArraySet<Player.Listener>()
    private var metadata: MediaMetadata = MediaMetadata.EMPTY
    private val handler = Handler(Looper.getMainLooper())

    init {
        // Metadata of the real player, from the item or the stream, reaches the session through
        // the forwarding listeners and would stand on the card in place of the state. Right after
        // it, the state is sent again.
        player.addListener(
            object : Player.Listener {
                override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                    handler.post { listeners.forEach { it.onMediaMetadataChanged(metadata) } }
                }
            },
        )
    }

    /** F11a: the picture on the card, compressed, or null. Compared by identity, not by content. */
    private var artwork: ByteArray? = null

    /**
     * Sets title, subtitle and picture of the media card. The same again is not sent on, so that
     * the card is only redrawn when something changed. The picture (F11a) is only ever one the
     * service took for the notification; without one the card has none.
     */
    fun show(title: String, subtitle: String, picture: ByteArray? = null) {
        if (title == metadata.title?.toString() && subtitle == metadata.artist?.toString() && picture === artwork) return
        artwork = picture
        metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(subtitle)
            .apply { if (picture != null) setArtworkData(picture, MediaMetadata.PICTURE_TYPE_OTHER) }
            .build()
        listeners.forEach { it.onMediaMetadataChanged(metadata) }
    }

    override fun addListener(listener: Player.Listener) {
        listeners += listener
        super.addListener(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners -= listener
        super.removeListener(listener)
    }

    override fun getMediaMetadata(): MediaMetadata = metadata

    /**
     * F11, F33: a controller only asks for sound or silence. How loud the monitor then plays is
     * for the service to say, because a call has a word in it as well.
     */
    var onVolumeAsked: ((Float) -> Unit)? = null

    override fun setVolume(volume: Float) {
        onVolumeAsked?.invoke(volume) ?: super.setVolume(volume)
    }

    // The player would mute itself here, past the service.
    override fun mute() = setVolume(0f)

    override fun unmute() = setVolume(1f)

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon().removeAll(*BLOCKED).build()

    override fun isCommandAvailable(command: Int): Boolean =
        command !in BLOCKED && super.isCommandAvailable(command)

    private companion object {
        val BLOCKED = intArrayOf(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_CHANGE_MEDIA_ITEMS,
            // Each of these could silence the monitor, or let it fall behind, while the watchdog
            // still sees decoded audio. The service sets them on the real player.
            Player.COMMAND_SET_AUDIO_ATTRIBUTES,
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
            Player.COMMAND_SET_SPEED_AND_PITCH,
        )
    }
}
