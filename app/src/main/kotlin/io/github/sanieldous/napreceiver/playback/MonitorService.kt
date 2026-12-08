package io.github.sanieldous.napreceiver.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import io.github.sanieldous.napreceiver.MainActivity
import io.github.sanieldous.napreceiver.R

/**
 * Milestone 1 prototype of the monitoring service (spec section 4, decision 4).
 *
 * The service owns the player. The activity only connects a controller to show the picture.
 * There is no watchdog, no reconnect and no alarm yet: this build exists to answer the
 * questions P1 to P3 of spec section 8 on a real camera.
 */
@OptIn(UnstableApi::class)
class MonitorService : MediaSessionService() {

    private lateinit var player: ExoPlayer
    private var session: MediaSession? = null
    private var monitoring = false
    private var currentItem: MediaItem? = null
    private var mainUrl = ""
    private var backgroundUrl = ""
    private var activeUrl = ""
    private val handler = Handler(Looper.getMainLooper())
    private var lastRxBytes = 0L

    private var startedAtMs = 0L
    private var batteryAtStart = 0
    private var everReady = false
    private var rebuffers = 0
    private var rebuffersTotal = 0
    private val minuteRates = mutableListOf<Long>()
    private val levelMeter = LevelMeter().also { MonitorMode.levelMeter = it }

    /**
     * Prototype: writes the received data rate into the log, so that a log alone answers P1.
     * In the compact log there is one line per minute with average, range, rebuffers and battery.
     */
    private val rateLogger = object : Runnable {
        override fun run() {
            val now = TrafficStats.getUidRxBytes(Process.myUid())
            val kbit = (now - lastRxBytes) * 8 / 1000 / RATE_LOG_SECONDS
            lastRxBytes = now
            if (DiagnosticLog.verbose) {
                DiagnosticLog.add(LOG_TAG, "receiving $kbit kbit/s, playback state ${player.playbackState}")
            }
            minuteRates += kbit
            if (minuteRates.size >= 60 / RATE_LOG_SECONDS) {
                DiagnosticLog.add(
                    LOG_TAG,
                    "1 min: ${minuteRates.average().toLong()} kbit/s (${minuteRates.min()} to ${minuteRates.max()}), " +
                        "rebuffers $rebuffers, state ${player.playbackState}, battery ${batteryPercent()} %, " +
                        audioSummary(),
                )
                minuteRates.clear()
                rebuffers = 0
            }
            handler.postDelayed(this, RATE_LOG_SECONDS * 1000L)
        }
    }

    private fun audioSummary(): String {
        val audio = levelMeter.takeSummary()
        return if (audio.buffers == 0) {
            "no audio decoded"
        } else {
            "audio ${audio.averageDbfs} dBFS (${audio.minDbfs} to ${audio.maxDbfs}), " +
                "digital silence ${audio.silentPercent} %"
        }
    }

    private fun batteryPercent(): Int =
        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    override fun onCreate() {
        super.onCreate()
        DiagnosticLog.captureMedia3()
        val loadControl = DefaultLoadControl.Builder()
            // Live stream: start quickly and keep little buffered (N3).
            .setBufferDurationsMs(1_000, 3_000, 250, 500)
            .build()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        // The level meter taps the decoded audio on its way to the speaker (F30).
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(TeeAudioProcessor(levelMeter)))
                .build()
        }
        player = ExoPlayer.Builder(this, renderersFactory)
            // Decision 5: RTP over TCP (interleaved) by default.
            .setMediaSourceFactory(
                RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    // Prototype: log the RTSP exchange so that SETUP requests can be inspected (P1).
                    .setDebugLoggingEnabled(true),
            )
            .setLoadControl(loadControl)
            // N6: keep WLAN and CPU awake while monitoring.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // F33: other apps must never stop the monitor, so no automatic audio focus handling.
            .setAudioAttributes(audioAttributes, false)
            .build()
        player.addListener(
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    DiagnosticLog.add(LOG_TAG, "player error ${error.errorCodeName}", error)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    // A return to buffering after playback had started is an audible dropout.
                    val rebuffer = playbackState == Player.STATE_BUFFERING && everReady
                    if (rebuffer) {
                        rebuffers++
                        rebuffersTotal++
                    }
                    val routine = rebuffer || (playbackState == Player.STATE_READY && everReady)
                    if (playbackState == Player.STATE_READY) everReady = true
                    if (playbackState == Player.STATE_IDLE) everReady = false
                    if (DiagnosticLog.verbose || !routine) {
                        DiagnosticLog.add(LOG_TAG, "playback state $playbackState")
                    }
                }

                override fun onTracksChanged(tracks: Tracks) {
                    val summary = tracks.groups.joinToString { group ->
                        "${group.getTrackFormat(0).sampleMimeType} selected=${group.isSelected}"
                    }
                    DiagnosticLog.add(LOG_TAG, "tracks: $summary")
                }
            },
        )
        session = MediaSession.Builder(this, player).build()
        MonitorMode.listener = { if (monitoring) applyMode() }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_MONITORING,
                getString(R.string.channel_monitoring),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> intent.getStringExtra(EXTRA_URL)?.let { url ->
                startMonitoring(url, intent.getStringExtra(EXTRA_BACKGROUND_URL).orEmpty())
            }
            ACTION_STOP -> stopMonitoring()
        }
        return START_NOT_STICKY
    }

    private fun startMonitoring(url: String, background: String) {
        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        monitoring = true
        mainUrl = url
        backgroundUrl = background
        activeUrl = ""
        startedAtMs = SystemClock.elapsedRealtime()
        batteryAtStart = batteryPercent()
        rebuffers = 0
        rebuffersTotal = 0
        minuteRates.clear()
        levelMeter.takeSummary()
        DiagnosticLog.add(
            LOG_TAG,
            "start monitoring, own background stream=${background.isNotBlank()}, battery $batteryAtStart %",
        )
        applyMode()
        handler.removeCallbacks(rateLogger)
        lastRxBytes = TrafficStats.getUidRxBytes(Process.myUid())
        handler.postDelayed(rateLogger, RATE_LOG_SECONDS * 1000L)
    }

    /**
     * F10 as far as the device test (issue #9) allows: the Tapo C110 sends nothing at all when only
     * the audio track is set up, and rejects changes to a running session. So both tracks stay
     * selected, and the modes differ only in the stream: main stream while the picture is wanted,
     * background stream (typically a low resolution) otherwise. Without a surface the video is
     * not shown. If both addresses are the same, a mode change does not touch the connection.
     */
    private fun applyMode() {
        val foreground = MonitorMode.foreground
        val target = if (foreground) mainUrl else backgroundUrl.ifBlank { mainUrl }
        if (target == activeUrl) return
        val first = activeUrl.isEmpty()
        activeUrl = target
        currentItem = MediaItem.Builder()
            .setUri(target)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(getString(R.string.notification_monitoring_title))
                    .setArtist(getString(R.string.app_name))
                    .build(),
            )
            .build()
        val stream = if (target == mainUrl) "main" else "background"
        DiagnosticLog.add(LOG_TAG, (if (first) "connecting to " else "mode change, reconnecting to ") + "$stream stream")
        connect()
    }

    /**
     * Opens a fresh RTSP session. The position is reset on purpose: a live stream always starts
     * at zero, and resuming at the old position makes the player wait that long for the picture.
     * Stopping first closes the old connection before the new one opens (F15).
     */
    private fun connect() {
        val item = currentItem ?: return
        player.stop()
        player.setMediaItem(item, true)
        player.prepare()
        player.playWhenReady = true
    }

    private fun monitoringWasOn(): Boolean = currentItem != null

    private fun stopMonitoring() {
        monitoring = false
        if (monitoringWasOn()) {
            val minutes = (SystemClock.elapsedRealtime() - startedAtMs) / 60_000
            DiagnosticLog.add(
                LOG_TAG,
                "stop monitoring after $minutes min, rebuffers $rebuffersTotal, " +
                    "battery $batteryAtStart % to ${batteryPercent()} %",
            )
        }
        handler.removeCallbacks(rateLogger)
        currentItem = null
        player.stop()
        player.clearMediaItems()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * The service keeps its own notification for as long as monitoring is switched on, also while
     * the player is connecting or has failed. The default media notification would let go of the
     * foreground state exactly then.
     */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) = Unit

    /** F12: swiping the app away does not end monitoring. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!monitoring) stopSelf()
    }

    override fun onDestroy() {
        MonitorMode.listener = null
        handler.removeCallbacks(rateLogger)
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, MonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_MONITORING)
        // Shows the monitor like a music player, so it is obvious where the sound comes from.
        session?.let { builder.setStyle(Notification.MediaStyle().setMediaSession(it.platformToken)) }
        return builder
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setContentTitle(getString(R.string.notification_monitoring_title))
            .setContentText(getString(R.string.notification_monitoring_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.action_stop), stop).build(),
            )
            .build()
    }

    companion object {
        private const val ACTION_START = "io.github.sanieldous.napreceiver.action.START"
        private const val ACTION_STOP = "io.github.sanieldous.napreceiver.action.STOP"
        private const val EXTRA_URL = "url"
        private const val EXTRA_BACKGROUND_URL = "backgroundUrl"
        private const val CHANNEL_MONITORING = "monitoring"
        private const val NOTIFICATION_ID = 1
        private const val LOG_TAG = "Monitor"
        private const val RATE_LOG_SECONDS = 5

        /** The addresses may contain credentials. They only travel inside the app and are never logged. */
        fun startIntent(context: Context, url: String, backgroundUrl: String): Intent =
            Intent(context, MonitorService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_BACKGROUND_URL, backgroundUrl)

        fun stopIntent(context: Context): Intent =
            Intent(context, MonitorService::class.java).setAction(ACTION_STOP)
    }
}
