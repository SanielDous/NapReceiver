package io.github.sanieldous.napreceiver.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer

/**
 * A video renderer whose decoder can be switched off while the video track stays selected.
 *
 * The stock renderer keeps decoding without a surface, onto a placeholder. Deselecting the video
 * track is no way out in general, because the player then sets up only the audio track, and some
 * cameras send nothing at all in that case (spec F10a). It is done only for cameras that passed
 * the test for it (F10b). Without a decoder the renderer skips the incoming
 * video unread and still counts as ready, so the audio plays on.
 */
@OptIn(UnstableApi::class)
internal class GatedVideoRenderer(
    builder: Builder,
    private val decodingWanted: () -> Boolean,
) : MediaCodecVideoRenderer(builder) {

    override fun shouldInitCodec(codecInfo: MediaCodecInfo): Boolean =
        decodingWanted() && super.shouldInitCodec(codecInfo)

    /** Runs on the playback thread. The decoder comes back by itself once it is wanted again. */
    override fun handleMessage(messageType: Int, message: Any?) {
        if (messageType == MSG_RELEASE_DECODER_IF_UNWANTED) {
            if (!decodingWanted() && codec != null) releaseCodec()
        } else {
            super.handleMessage(messageType, message)
        }
    }

    companion object {
        const val MSG_RELEASE_DECODER_IF_UNWANTED = MSG_CUSTOM_BASE + 1
    }
}
