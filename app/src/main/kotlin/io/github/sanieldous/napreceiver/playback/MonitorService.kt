package io.github.sanieldous.napreceiver.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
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

    override fun onCreate() {
        super.onCreate()
        val loadControl = DefaultLoadControl.Builder()
            // Live stream: start quickly and keep little buffered (N3).
            .setBufferDurationsMs(1_000, 3_000, 250, 500)
            .build()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        player = ExoPlayer.Builder(this)
            // Decision 5: RTP over TCP (interleaved) by default.
            .setMediaSourceFactory(RtspMediaSource.Factory().setForceUseRtpTcp(true))
            .setLoadControl(loadControl)
            // N6: keep WLAN and CPU awake while monitoring.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // F33: other apps must never stop the monitor, so no automatic audio focus handling.
            .setAudioAttributes(audioAttributes, false)
            .build()
        session = MediaSession.Builder(this, player).build()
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
            ACTION_START -> intent.getStringExtra(EXTRA_URL)?.let(::startMonitoring)
            ACTION_STOP -> stopMonitoring()
        }
        return START_NOT_STICKY
    }

    private fun startMonitoring(url: String) {
        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        monitoring = true
        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        player.playWhenReady = true
    }

    private fun stopMonitoring() {
        monitoring = false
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
        return Notification.Builder(this, CHANNEL_MONITORING)
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setContentTitle(getString(R.string.notification_monitoring_title))
            .setContentText(getString(R.string.notification_monitoring_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.action_stop), stop).build(),
            )
            .build()
    }

    companion object {
        private const val ACTION_START = "io.github.sanieldous.napreceiver.action.START"
        private const val ACTION_STOP = "io.github.sanieldous.napreceiver.action.STOP"
        private const val EXTRA_URL = "url"
        private const val CHANNEL_MONITORING = "monitoring"
        private const val NOTIFICATION_ID = 1

        /** [url] may contain credentials. It only travels inside the app and is never logged. */
        fun startIntent(context: Context, url: String): Intent =
            Intent(context, MonitorService::class.java).setAction(ACTION_START).putExtra(EXTRA_URL, url)

        fun stopIntent(context: Context): Intent =
            Intent(context, MonitorService::class.java).setAction(ACTION_STOP)
    }
}
