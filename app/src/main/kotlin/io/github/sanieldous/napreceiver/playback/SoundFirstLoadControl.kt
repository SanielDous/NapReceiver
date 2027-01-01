package io.github.sanieldous.napreceiver.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import io.github.sanieldous.napreceiver.core.video.SoundFirstStart
import io.github.sanieldous.napreceiver.core.video.StartAnswer

/**
 * F5, issue #280 and step B of issue #179: the load control of [delegate], except that a new
 * session starts to play without its picture's buffer ([SoundFirstStart]). Media3 counts the
 * buffer as the least of all tracks, and a video track has nothing before its first key frame, or
 * never (a camera that sends no picture, or H.265 key frames Media3 does not take for such). The
 * sound would wait for it. Everything else is [delegate]'s; a wait that Media3 counts as a
 * rebuffer (the player played and a renderer ran dry) keeps its rule. [startedWithoutPicture] is told, on the playback thread, when the rule started a session
 * that [delegate] would have held, with the buffer Media3 counted.
 */
@OptIn(UnstableApi::class)
internal class SoundFirstLoadControl(
    private val delegate: LoadControl,
    private val startedWithoutPicture: (bufferedMs: Long) -> Unit = {},
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : LoadControl {

    private val rule = SoundFirstStart()

    override fun onPrepared(playerId: PlayerId) {
        rule.reset()
        delegate.onPrepared(playerId)
    }

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>,
    ) {
        delegate.onTracksSelected(parameters, trackGroups, trackSelections)
    }

    override fun onStopped(playerId: PlayerId) {
        rule.reset()
        delegate.onStopped(playerId)
    }

    override fun onReleased(playerId: PlayerId) {
        rule.reset()
        delegate.onReleased(playerId)
    }

    override fun getAllocator(playerId: PlayerId): Allocator = delegate.getAllocator(playerId)

    override fun getBackBufferDurationUs(playerId: PlayerId): Long = delegate.getBackBufferDurationUs(playerId)

    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = delegate.retainBackBufferFromKeyframe(playerId)

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean = delegate.shouldContinueLoading(parameters)

    override fun shouldContinuePreloading(
        playerId: PlayerId,
        timeline: Timeline,
        mediaPeriodId: MediaPeriodId,
        bufferedDurationUs: Long,
    ): Boolean = delegate.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val buffered = delegate.shouldStartPlayback(parameters)
        return when (rule.next(now(), buffered, parameters.rebuffering)) {
            StartAnswer.WAIT -> false
            StartAnswer.BUFFERED -> true
            StartAnswer.WITHOUT_THE_PICTURE -> {
                startedWithoutPicture(parameters.bufferedDurationUs / US_PER_MS)
                true
            }
        }
    }

    private companion object {
        const val US_PER_MS = 1_000L
    }
}
