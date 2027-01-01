package io.github.sanieldous.napreceiver.playback

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import io.github.sanieldous.napreceiver.core.camera.ConnectionFailure
import io.github.sanieldous.napreceiver.core.camera.ConnectionTestResult
import io.github.sanieldous.napreceiver.core.camera.RtspAnswers
import io.github.sanieldous.napreceiver.core.camera.StreamTrack
import io.github.sanieldous.napreceiver.core.camera.TrackKind
import io.github.sanieldous.napreceiver.core.stream.CameraNetwork
import io.github.sanieldous.napreceiver.core.stream.CameraTls
import io.github.sanieldous.napreceiver.core.stream.CertificateFingerprint
import io.github.sanieldous.napreceiver.core.stream.RtspUrl
import io.github.sanieldous.napreceiver.core.stream.TimedSocketFactory
import io.github.sanieldous.napreceiver.core.stream.TlsConnectionLostException
import io.github.sanieldous.napreceiver.core.stream.TlsPeer
import io.github.sanieldous.napreceiver.core.stream.TlsProblem
import io.github.sanieldous.napreceiver.core.stream.VpnBlocksHomeNetworkException
import io.github.sanieldous.napreceiver.core.stream.VpnHint
import io.github.sanieldous.napreceiver.core.stream.WayKind
import io.github.sanieldous.napreceiver.core.stream.homeNetworkMissing
import io.github.sanieldous.napreceiver.core.stream.refusedCertificate
import io.github.sanieldous.napreceiver.core.stream.replacedCertificate
import io.github.sanieldous.napreceiver.core.stream.tlsProblem
import io.github.sanieldous.napreceiver.core.stream.vpnBlocksHomeNetwork
import io.github.sanieldous.napreceiver.core.stream.vpnWithoutNameServer
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.discovery.CameraRoutes
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * F3: "Test connection". Connects once with the same player and the same transport as monitoring,
 * waits until the stream really delivers data, reads which tracks it offers and disconnects again.
 * The sound stays muted.
 *
 * F15: many cameras allow few connections, so the test refuses to run beside monitoring.
 * Main thread only.
 */
@OptIn(UnstableApi::class)
class ConnectionTester @VisibleForTesting constructor(
    private val context: Context,
    /** N4a: the way for a host; tests may give a way of their own. */
    wayFor: ((String?) -> CameraNetwork?)?,
) {

    constructor(context: Context) : this(context, null)

    /** N4a: whether the settings allow the way through a VPN app over mobile data; read at each test. */
    private fun vpnAllowed(): Boolean = runCatching { SettingsStore(context).load().vpnOverMobileData }.getOrDefault(false)

    private val routes = CameraRoutes(context, ::vpnAllowed)
    private val wayFor: (String?) -> CameraNetwork? = wayFor ?: routes::routeFor

    /** The kind of way the last connection of the test took (N4a), for the text of a camera that does not answer. */
    @Volatile
    private var wayOfTest = WayKind.NONE

    private fun debuggable(): Boolean = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun wayTo(host: String?): CameraNetwork? {
        wayOfTest = WayKind.NONE
        return wayFor(host).also { wayOfTest = it?.kind ?: WayKind.NONE }
    }

    /**
     * The TLS connection of the test under way (F4b), heard from the socket factory; null for a
     * plain camera or before the handshake.
     */
    @Volatile
    private var peer: TlsPeer? = null

    /** [url] carries the credentials. They never reach the result or the log. */
    suspend fun test(url: String): ConnectionTestResult = run(url, audioOnly = false, certificate = "")

    /** F4b: as [test], with the [certificate] remembered or just accepted for the camera. */
    suspend fun test(url: String, certificate: String): ConnectionTestResult = run(url, audioOnly = false, certificate)

    /**
     * F10b: asks the camera for the audio track alone and passes only if sound really plays for a
     * few seconds. Some cameras confirm such a request and then send nothing (F10a).
     */
    suspend fun testAudioOnly(url: String): ConnectionTestResult = run(url, audioOnly = true, certificate = "")

    suspend fun testAudioOnly(url: String, certificate: String): ConnectionTestResult = run(url, audioOnly = true, certificate)

    private suspend fun run(url: String, audioOnly: Boolean, certificate: String): ConnectionTestResult {
        check(Looper.myLooper() == Looper.getMainLooper()) { "the connection test runs on the main thread" }
        if (MonitorMode.state != WatchdogState.OFF) {
            return ConnectionTestResult.Failed(ConnectionFailure.MONITORING_RUNNING)
        }
        if (localNetworkPermissionMissing()) {
            return ConnectionTestResult.Failed(ConnectionFailure.PERMISSION_MISSING)
        }
        // F4 before anything is logged; then the player logs like the one of monitoring, the RTSP
        // exchange only into the detailed log (section 14.3).
        DiagnosticLog.protectCredentialsIn(url)
        val kind = if (audioOnly) "audio only test" else "connection test"
        // N4a: read once per test; with the setting the texts name a VPN app as a way as well.
        val allowed = vpnAllowed()
        blockedWay(url, kind, allowed)?.let { return ConnectionTestResult.Failed(it) }
        DiagnosticLog.captureMedia3()
        // Issue #323: the decoders of monitoring, so that a picture no decoder takes counts as none.
        val renderers = DefaultRenderersFactory(context.applicationContext).setMediaCodecSelector(PictureDecoders.selector(debuggable()))
        val player = ExoPlayer.Builder(context.applicationContext, renderers)
            .setMediaSourceFactory(cameraSource(url, certificate))
            .build()
        return try {
            player.volume = 0f
            if (audioOnly) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
            }
            val result = withTimeoutOrNull<ConnectionTestResult>(TIMEOUT_MS) {
                val first = suspendCancellableCoroutine<ConnectionTestResult> { continuation ->
                    player.addListener(
                        object : Player.Listener {
                            // The tracks are known after the first answer of the camera. The test only
                            // passes once the stream is ready to play: then the camera has also accepted
                            // the transport and started to send.
                            override fun onPlaybackStateChanged(playbackState: Int) {
                                val tracks = player.currentTracks
                                if (playbackState == Player.STATE_READY && continuation.isActive) {
                                    continuation.resume(ConnectionTestResult.Reachable(read(tracks), peer))
                                }
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                if (continuation.isActive) continuation.resume(failure(error))
                            }
                        },
                    )
                    player.setMediaItem(MediaItem.fromUri(RtspUrl.forPlayer(url)))
                    player.playWhenReady = true
                    player.prepare()
                }
                if (audioOnly && first is ConnectionTestResult.Reachable && first.hasAudio) {
                    val selected = player.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
                    if (!selected) {
                        // The stream names a sound track, but this phone cannot play its format.
                        return@withTimeoutOrNull ConnectionTestResult.Failed(ConnectionFailure.STREAM_UNREADABLE)
                    }
                    // Ready is not enough here: the first buffer alone gets the player that far. The
                    // sound has to keep coming for longer than that buffer lasts, counted from here.
                    val startMs = player.currentPosition
                    while (player.currentPosition - startMs < MIN_PLAYED_MS || player.playbackState != Player.STATE_READY) {
                        player.playerError?.let { return@withTimeoutOrNull failure(it) }
                        delay(POLL_MS)
                    }
                }
                first
            } ?: if (player.currentTracks.groups.isEmpty()) {
                ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER)
            } else {
                // The camera described its stream but then sent nothing in time.
                ConnectionTestResult.Failed(ConnectionFailure.STREAM_UNREADABLE)
            }
            val told = told(result, allowed)
            DiagnosticLog.add(LOG_TAG, "$kind: ${describe(told)}")
            told
        } finally {
            player.release()
        }
    }

    /**
     * Issue #114, the check of the camera screen: tests [url] like [test] and, if the stream plays,
     * waits a few seconds for decoded sound and keeps playing it muted, for the live picture and the
     * level of the page. The caller releases the [LiveCheck.preview] on every way out; a check that
     * is cancelled before it returns releases its player itself. F15: refused beside monitoring.
     */
    suspend fun checkLive(url: String): LiveCheck = checkLive(url, certificate = "")

    /** F4b: as [checkLive], with the [certificate] remembered or just accepted for the camera. */
    suspend fun checkLive(url: String, certificate: String): LiveCheck {
        check(Looper.myLooper() == Looper.getMainLooper()) { "the check runs on the main thread" }
        if (MonitorMode.state != WatchdogState.OFF) {
            return LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.MONITORING_RUNNING), soundArrived = false, preview = null)
        }
        if (localNetworkPermissionMissing()) {
            return LiveCheck(ConnectionTestResult.Failed(ConnectionFailure.PERMISSION_MISSING), soundArrived = false, preview = null)
        }
        DiagnosticLog.protectCredentialsIn(url)
        val allowed = vpnAllowed()
        blockedWay(url, "live check", allowed)?.let {
            return LiveCheck(ConnectionTestResult.Failed(it), soundArrived = false, preview = null)
        }
        DiagnosticLog.captureMedia3()
        val level = LevelMeter()
        // The level meter taps the decoded sound, as in monitoring (F30); sound that passes the
        // decoder by is refused, so that what the page shows is what the watchdog will count.
        val renderers = object : DefaultRenderersFactory(context.applicationContext) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DecodedOnlyAudioSink(DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(TeeAudioProcessor(level))).build())
        }.setMediaCodecSelector(PictureDecoders.selector(debuggable()))
        val player = ExoPlayer.Builder(context.applicationContext, renderers)
            .setMediaSourceFactory(cameraSource(url, certificate))
            .build()
        val preview = LivePreview(player, level)
        var kept = false
        try {
            player.volume = 0f
            level.beginSession(1)
            val ready = told(awaitReady(player, url), allowed)
            var sound = false
            if (ready is ConnectionTestResult.Reachable && ready.hasAudio) {
                sound = withTimeoutOrNull(SOUND_WAIT_MS) {
                    while (level.sessionBuffers == 0 && player.playerError == null) delay(POLL_MS)
                    level.sessionBuffers > 0
                } ?: false
            }
            // An error of the player while it waited for the sound is the failure it stands for,
            // not "the sound track sends nothing".
            val error = player.playerError.takeIf { !sound && ready is ConnectionTestResult.Reachable }
            val result = error?.let { told(failure(it), allowed) } ?: ready
            DiagnosticLog.add(LOG_TAG, "live check: ${describe(result)}, decoded sound ${if (sound) "arrived" else "missing"}")
            kept = result is ConnectionTestResult.Reachable
            return LiveCheck(result, sound, preview.takeIf { kept })
        } finally {
            if (!kept) preview.release()
        }
    }

    /**
     * N4a: the tests and the check go the way monitoring goes. Without one the camera is not asked
     * at all, because the request carries its credentials: the reason, or null if there is a way.
     */
    private suspend fun blockedWay(url: String, kind: String, allowed: Boolean): ConnectionFailure? {
        routes.newAttempt()
        val blocked = try {
            val way = withContext(Dispatchers.IO) { wayTo(Uri.parse(url).host) }
            if (way == null) ConnectionFailure.NO_WIFI else null
        } catch (_: VpnBlocksHomeNetworkException) {
            ConnectionFailure.VPN_BLOCKS_HOME_NETWORK
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Android failed to tell about its networks: no way known, so the camera is not asked.
            DiagnosticLog.add(LOG_TAG, "$kind: the networks could not be read", e)
            ConnectionFailure.NO_WIFI
        }
        // With the setting the text names the VPN app as a way as well.
        val told = blocked?.let { VpnHint.failure(it, WayKind.NONE, allowed) }
        if (told != null) DiagnosticLog.add(LOG_TAG, "$kind: $told, the camera was not asked")
        return told
    }

    /**
     * N4a: every socket of the player goes the way [CameraRoutes] chooses, checked again per socket;
     * the kind of the way is kept for the text of a failure ([told]). F4b: for an `rtsps://` address
     * the TLS goes over that socket, with the [certificate] of the camera or one Android trusts.
     */
    private fun cameraSource(url: String, certificate: String): RtspMediaSource.Factory {
        peer = null
        val tls = if (RtspUrl.isSecure(url)) CameraTls(certificate, AndroidTrust, onSecured = { peer = it }) else null
        return RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .setSocketFactory(TimedSocketFactory(tls = tls, network = ::wayTo))
            .setDebugLoggingEnabled(true)
    }

    /**
     * Waits until [player] plays [url] or fails, at most [TIMEOUT_MS]. The tracks are known after the
     * first answer of the camera; the test only passes once the stream is ready to play.
     */
    private suspend fun awaitReady(player: ExoPlayer, url: String): ConnectionTestResult =
        withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                player.addListener(
                    object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_READY && continuation.isActive) {
                                continuation.resume(ConnectionTestResult.Reachable(read(player.currentTracks), peer))
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            if (continuation.isActive) continuation.resume(failure(error))
                        }
                    },
                )
                player.setMediaItem(MediaItem.fromUri(RtspUrl.forPlayer(url)))
                player.playWhenReady = true
                player.prepare()
            }
        } ?: if (player.currentTracks.groups.isEmpty()) {
            ConnectionTestResult.Failed(ConnectionFailure.NO_ANSWER)
        } else {
            ConnectionTestResult.Failed(ConnectionFailure.STREAM_UNREADABLE)
        }

    private fun read(tracks: Tracks): List<StreamTrack> = tracks.groups.map { group ->
        val format = group.getTrackFormat(0)
        val mimeType = format.sampleMimeType.orEmpty()
        when (group.type) {
            C.TRACK_TYPE_VIDEO -> StreamTrack(
                TrackKind.VIDEO,
                mimeType,
                if (format.width > 0 && format.height > 0) "${format.width}x${format.height}" else "",
                // F8, F1, issue #323: as monitoring judges it (MonitorService.onTracksChanged): a
                // decoder takes the format, also beyond its stated capabilities.
                playable = group.isSupported(/* allowExceedsCapabilities = */ true),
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
        // F4b: the certificate or the TLS of an rtsps:// camera; nothing of RTSP was sent.
        error.tlsProblem()?.let { problem ->
            val reason = when (problem) {
                TlsProblem.NOT_CONFIRMED -> ConnectionFailure.CERTIFICATE_NOT_CONFIRMED
                TlsProblem.CHANGED -> ConnectionFailure.CERTIFICATE_CHANGED
                TlsProblem.PLAIN_SERVER -> ConnectionFailure.NO_TLS
                TlsProblem.HANDSHAKE_FAILED -> ConnectionFailure.TLS_FAILED
            }
            val detail = DiagnosticLog.redact(error.cause?.message ?: error.message.orEmpty()).take(MAX_DETAIL)
            return ConnectionTestResult.Failed(
                reason,
                "${problem.words}: $detail",
                certificate = error.refusedCertificate().orEmpty(),
                rememberedCertificate = error.replacedCertificate().orEmpty(),
            )
        }
        // F4b: the connection ended during the TLS handshake. Monitoring retries that like any lost
        // connection; a test asked once, and at an rtsps:// address that is most often a port
        // without TLS that closes, or a camera that will not speak TLS with the app.
        if (generateSequence<Throwable>(error) { it.cause }.any { it is TlsConnectionLostException }) {
            val detail = DiagnosticLog.redact(error.cause?.message ?: error.message.orEmpty()).take(MAX_DETAIL)
            return ConnectionTestResult.Failed(ConnectionFailure.TLS_FAILED, "connection lost during the TLS handshake: $detail")
        }
        var current: Throwable? = error
        while (current != null) {
            val message = current.message.orEmpty()
            // The camera answered and refused: "DESCRIBE 401" for the sign-in, "DESCRIBE 404" for
            // a path it does not know. Other refusals say nothing certain and stay unreadable.
            val answer = RtspAnswers.statusIn(message)?.let(RtspAnswers::failureFor)
            if (answer != null) {
                return ConnectionTestResult.Failed(answer, "${error.errorCodeName}: ${DiagnosticLog.redact(message).take(MAX_DETAIL)}")
            }
            current = current.cause
        }
        // N4a: the way went away during the test.
        if (error.vpnBlocksHomeNetwork()) return ConnectionTestResult.Failed(ConnectionFailure.VPN_BLOCKS_HOME_NETWORK)
        // N4a, issue #131: a camera name the VPN over mobile data cannot look up without DNS server.
        if (error.vpnWithoutNameServer()) return ConnectionTestResult.Failed(ConnectionFailure.VPN_WITHOUT_NAME_SERVER)
        if (error.homeNetworkMissing()) return ConnectionTestResult.Failed(ConnectionFailure.NO_WIFI)
        // The RTSP source reports a refused or unreachable address as a plain I/O error, so the
        // kind of exception decides, not only the error code.
        val unreachable = generateSequence<Throwable>(error) { it.cause }.any {
            it is ConnectException || it is NoRouteToHostException || it is UnknownHostException ||
                it is SocketTimeoutException || it is PortUnreachableException
        }
        val reason = when {
            unreachable -> ConnectionFailure.NO_ANSWER
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT -> ConnectionFailure.NO_ANSWER

            else -> ConnectionFailure.STREAM_UNREADABLE
        }
        // Error texts may quote the address, so credentials are removed before anything is kept (F4).
        val detail = DiagnosticLog.redact(error.cause?.message ?: error.message.orEmpty()).take(MAX_DETAIL)
        return ConnectionTestResult.Failed(reason, "${error.errorCodeName}: $detail")
    }

    /**
     * N4a: a camera that did not answer through a VPN app, or a connection through it that went
     * elsewhere and was closed: the text says so.
     */
    private fun told(result: ConnectionTestResult, allowed: Boolean): ConnectionTestResult =
        if (result is ConnectionTestResult.Failed) result.copy(reason = VpnHint.failure(result.reason, wayOfTest, allowed)) else result

    private fun describe(result: ConnectionTestResult): String = when (result) {
        is ConnectionTestResult.Reachable ->
            result.tracks.joinToString { "${it.mimeType} ${it.detail}${if (it.playable) "" else " unplayable"}".trim() }.ifEmpty { "no tracks" } +
                // F4b: how the certificate was accepted; its fingerprint shortened, nothing else of it.
                result.tls?.let { tls ->
                    ", ${tls.protocol}, certificate " +
                        if (tls.trustedBySystem) "trusted by Android" else "remembered ${CertificateFingerprint.short(tls.fingerprint)}"
                }.orEmpty()

        is ConnectionTestResult.Failed -> "${result.reason} ${result.technical}".trim()
    }

    private fun localNetworkPermissionMissing(): Boolean =
        Build.VERSION.SDK_INT >= SDK_LOCAL_NETWORK &&
            context.checkSelfPermission(PERMISSION_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED

    private companion object {
        const val LOG_TAG = "ConnectionTest"
        const val TIMEOUT_MS = 15_000L
        const val MIN_PLAYED_MS = 3_000L
        const val POLL_MS = 100L

        /** How long a stream with a sound track may take to give the first decoded sound. */
        const val SOUND_WAIT_MS = 5_000L
        const val MAX_DETAIL = 200
        const val SDK_LOCAL_NETWORK = 37
        const val PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
