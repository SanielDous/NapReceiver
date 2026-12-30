package io.github.sanieldous.napreceiver.playback

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * F8, F1, issue #323: the decoders monitoring and the camera check ask for. Both judge a picture
 * track by what Media3 says of it with these decoders ("playable": a decoder takes its format, also
 * beyond its stated capabilities), so the two come to the same verdict. In debug builds tests can
 * take every decoder away from the picture ([MonitorService.noVideoDecoderForTests]); the sound
 * keeps its decoders.
 */
@OptIn(UnstableApi::class)
internal object PictureDecoders {

    fun selector(debuggable: Boolean, base: MediaCodecSelector = MediaCodecSelector.DEFAULT): MediaCodecSelector =
        if (!debuggable) {
            base
        } else {
            MediaCodecSelector { mimeType, secure, tunneling ->
                if (MonitorService.noVideoDecoderForTests && MimeTypes.isVideo(mimeType)) {
                    emptyList()
                } else {
                    base.getDecoderInfos(mimeType, secure, tunneling)
                }
            }
        }
}
