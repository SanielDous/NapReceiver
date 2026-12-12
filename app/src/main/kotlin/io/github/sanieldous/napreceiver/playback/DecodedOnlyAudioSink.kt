package io.github.sanieldous.napreceiver.playback

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/**
 * F19, F30: the sink takes decoded audio only. Media3 hands some encoded formats past the decoder
 * straight to the audio output, when the output supports them (passthrough in Media3 1.11.1:
 * AC-3, E-AC-3 and E-AC-3 JOC, AC-4, DTS, DTS-HD, DTS:X profile 2 and TrueHD; AAC, Opus and G.711
 * never) or when offload is switched on (it is off by default). Such audio bypasses the audio processors, so the level meter would neither
 * measure it nor count it, and the watchdog would take a camera that is heard for one without
 * sound. Refusing those formats makes the player decode them, if the phone has a decoder.
 */
@OptIn(UnstableApi::class)
internal class DecodedOnlyAudioSink(sink: AudioSink) : ForwardingAudioSink(sink) {

    override fun supportsFormat(format: Format): Boolean = decoded(format) && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (decoded(format)) super.getFormatSupport(format) else AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport = AudioOffloadSupport.DEFAULT_UNSUPPORTED

    private fun decoded(format: Format): Boolean = format.sampleMimeType == MimeTypes.AUDIO_RAW
}
