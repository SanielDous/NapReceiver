package io.github.sanieldous.napreceiver.playback

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.StreamTrack
import io.github.sanieldous.napreceiver.core.camera.TrackKind
import io.github.sanieldous.napreceiver.core.stream.LogRedaction
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * F3: "Test connection". Connects once with the same player and the same transport as monitoring,
 * reads which tracks the stream offers and disconnects again. Nothing is played.
 *
 * F15: the caller must not run this while monitoring is on; many cameras allow few connections.
 * Main thread only.
 */
@OptIn(UnstableApi::class)
class ConnectionTester(private val context: Context) {

    /** [url] carries the credentials. They never reach the result or the log. */
    suspend fun test(url: String): ConnectionTestResult {
        if (localNetworkPermissionMissing()) {
            return ConnectionTestResult.Failed(ConnectionFailure.PERMISSION_MISSING)
        }
        val player = ExoPlayer.Builder(context.applicationContext)
            .setMediaSourceFactory(RtspMediaSource.Factory().setForceUseRtpTcp(true))
            .build()
        return try {
            player.volume = 0f
            val result = withTimeoutOrNull(TIMEOUT_MS) {
                suspendCancellableCoroutine<ConnectionTestResult> { continuation ->
                    player.addListener(
                        object : Player.Listener {
                            override fun onTracksChanged(tracks: Tracks) {
                                if (tracks.groups.isNotEmpty() && continuation.isActive) {
                                    continuation.resume(ConnectionTestResult.Reachable(read(tracks)))
                                }
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                if (continuation.isActive) continuation.resume(failure(error))
                            }
                        },
                    )
                    player.setMediaItem(MediaItem.fromUri(url))
                    player.prepare()
                }
            } ?: ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER, "no answer within ${TIMEOUT_MS / 1000} s")
            DiagnosticLog.add(LOG_TAG, "connection test: ${describe(result)}")
            result
        } finally {
            player.release()
        }
    }

    private fun read(tracks: Tracks): List<StreamTrack> = tracks.groups.map { group ->
        val format = group.getTrackFormat(0)
        val mimeType = format.sampleMimeType.orEmpty()
        when (group.type) {
            C.TRACK_TYPE_VIDEO -> StreamTrack(
                TrackKind.VIDEO,
                mimeType,
                if (format.width > 0 && format.height > 0) "${format.width}x${format.height}" else "",
            )

            C.TRACK_TYPE_AUDIO -> StreamTrack(
                TrackKind.AUDIO,
                mimeType,
                if (format.sampleRate > 0) "${format.sampleRate} Hz" else "",
            )

            else -> StreamTrack(TrackKind.OTHER, mimeType)
        }
    }

    private fun failure(error: PlaybackException): ConnectionTestResult.Failed {
        var current: Throwable? = error
        while (current != null) {
            if (current.message?.contains(" 401") == true) {
                return ConnectionTestResult.Failed(ConnectionFailure.AUTHENTICATION_FAILED, error.errorCodeName)
            }
            current = current.cause
        }
        val reason = when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_TIMEOUT,
            -> ConnectionFailure.NO_ANSWER

            else -> ConnectionFailure.STREAM_UNREADABLE
        }
        // Error texts may quote the address, so credentials are removed before anything is kept (F4).
        val detail = LogRedaction.redact(error.cause?.message ?: error.message.orEmpty()).take(MAX_DETAIL)
        return ConnectionTestResult.Failed(reason, "${error.errorCodeName}: $detail")
    }

    private fun describe(result: ConnectionTestResult): String = when (result) {
        is ConnectionTestResult.Reachable ->
            result.tracks.joinToString { "${it.mimeType} ${it.detail}".trim() }.ifEmpty { "no tracks" }

        is ConnectionTestResult.Failed -> "${result.reason} ${result.technical}".trim()
    }

    private fun localNetworkPermissionMissing(): Boolean =
        Build.VERSION.SDK_INT >= SDK_LOCAL_NETWORK &&
            context.checkSelfPermission(PERMISSION_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED

    private companion object {
        const val LOG_TAG = "ConnectionTest"
        const val TIMEOUT_MS = 10_000L
        const val MAX_DETAIL = 200
        const val SDK_LOCAL_NETWORK = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
