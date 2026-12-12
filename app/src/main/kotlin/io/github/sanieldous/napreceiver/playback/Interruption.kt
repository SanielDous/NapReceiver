package io.github.sanieldous.napreceiver.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.SystemClock
import io.github.sanieldous.napreceiver.AlarmActivity
import io.github.sanieldous.napreceiver.MainActivity
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.resume.GapLength
import io.github.sanieldous.napreceiver.core.resume.ResumePolicy
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.MonitoringMarker

/**
 * F41 to F43: what the user is told when the app's process died while monitoring was running.
 * Either monitoring runs again and the notice says how long it was interrupted, or it could not be
 * resumed and the notice says that nothing is monitored, with a tap that starts it again the way
 * of the start button. The home screen says that monitoring is not running any more when the app
 * is opened (F42).
 */
object Interruption {

    /** The service uses 1 to 5, the notice after a restart of the phone 6. */
    const val NOTIFICATION_ID = 7

    /** "Was interrupted and runs again": worth seeing, but the user may silence it. */
    private const val CHANNEL_RESUMED = "resumed"

    /**
     * "Ended unexpectedly": nothing is monitored. Rings like an alarm clock, also when no process
     * of the app is left to sound the alarm. A channel keeps the sound it was made with, so this
     * one has a new id; the one before it without that sound is deleted.
     */
    private const val CHANNEL_ENDED = "ended_alarm"
    private const val CHANNEL_ENDED_BEFORE = "ended"
    private const val LOG_TAG = "Interruption"
    private const val SILENT_GROUP = "interruption_silent"

    /** 0 to 4 are taken by the service and the notice after a restart of the phone. */
    private const val REQUEST_TAP = 5
    private const val REQUEST_OPEN = 6
    private const val REQUEST_FULL_SCREEN = 7

    /** Why monitoring could not be resumed. */
    enum class Ended {
        /** The process died again and again shortly after resuming (F41). */
        REPEATED,

        /** Android did not let the service go in front again, or no stored camera was there. */
        NOT_RESUMED,
    }

    /**
     * F41: monitoring runs again; said once the stream is back. Silent when the alarm sounds
     * anyway. Returns the text, for the app (F25: also when notifications are not allowed).
     */
    fun notifyResumed(context: Context, gapMs: Long, afterError: Boolean, alarm: Boolean): String {
        val gap = GapLength.of(gapMs)
        val text = context.getString(
            if (gap.inMinutes) R.string.notice_resumed_minutes else R.string.notice_resumed_seconds,
            gap.amount,
        ) + if (afterError) " " + context.getString(R.string.notice_after_error) else ""
        notify(
            context,
            builder(context, CHANNEL_RESUMED, context.getString(R.string.notice_resumed_title), text)
                .setContentIntent(openApp(context))
                .setCategory(Notification.CATEGORY_STATUS)
                .apply { if (alarm) silent() },
        )
        return text
    }

    /**
     * F41, F42: monitoring is off and could not be resumed. A tap starts it the way of the start
     * button. [ringing]: it rings like an alarm clock until it is seen, with the alarm screen over
     * the lock screen as far as Android allows; that is for when the service cannot sound the
     * alarm itself. Otherwise it comes without sound, next to the alarm of the service.
     */
    fun notifyEnded(context: Context, ended: Ended, afterError: Boolean, ringing: Boolean) {
        val text = context.getString(
            if (ended == Ended.REPEATED) R.string.notice_ended_repeated else R.string.notice_ended_text,
        ) + if (afterError) " " + context.getString(R.string.notice_after_error) else ""
        val title = context.getString(R.string.notice_ended_title)
        val builder = builder(context, CHANNEL_ENDED, title, text)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    REQUEST_TAP,
                    RestartNotice.tapIntent(context),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .setCategory(Notification.CATEGORY_ALARM)
        if (ringing) {
            builder.setFullScreenIntent(
                PendingIntent.getActivity(
                    context,
                    REQUEST_FULL_SCREEN,
                    AlarmActivity.endedIntent(
                        context,
                        context.getString(R.string.alarm_title_ended),
                        // The screen has no tap that starts monitoring; it says what to do instead.
                        context.getString(
                            if (ended == Ended.REPEATED) R.string.cause_ended_repeated else R.string.cause_ended_not_resumed,
                        ),
                    ),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
                true,
            )
        } else {
            builder.silent()
        }
        val notification = builder.build()
        // Rings again and again until the user takes notice, like the alarm itself.
        if (ringing) notification.flags = notification.flags or Notification.FLAG_INSISTENT
        context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        DiagnosticLog.add(LOG_TAG, "notice: monitoring ended ($ended), ringing=$ringing")
    }

    /**
     * The way of the support library to post without sound: a member of a group that only lets
     * its summary alert, and there is no summary.
     */
    private fun Notification.Builder.silent(): Notification.Builder =
        setGroup(SILENT_GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)

    /**
     * F42: the app is in front with monitoring off. A run of this start of the phone that nobody
     * ended is said on the home screen; a marker of an earlier start of the phone has done its job
     * with the notice after the restart (14.3) and goes.
     */
    fun checkOnOpen(context: Context) {
        if (MonitorMode.state != WatchdogState.OFF) return
        val marker = MonitoringMarker(context)
        val ended = runCatching {
            ResumePolicy.endedUnexpectedly(marker.record(), marker.bootCount(), SystemClock.elapsedRealtime())
        }.getOrDefault(false)
        if (ended) {
            if (!MonitorMode.endedUnexpectedly) DiagnosticLog.add(LOG_TAG, "app opened: monitoring ended without a stop in the app")
            MonitorMode.endedUnexpectedly = true
            // The user is at the phone: a notice that rings goes quiet, but stays until the home
            // screen shows the hint (see hintShown); the app may open on another screen.
            quieten(context)
        } else {
            marker.wasMonitoring = false
        }
    }

    /**
     * F42: the home screen shows the hint. The notice that monitoring ended has done its job, unless
     * the service still sounds the alarm, whose notice stays until it is acknowledged.
     */
    fun hintShown(context: Context) {
        if (!MonitorMode.alarmSounding && endedNotice(context) != null) cancel(context)
    }

    /** Whether the notice that monitoring ended is shown. */
    fun endedShown(context: Context): Boolean = endedNotice(context) != null

    /** The notice that monitoring ended, if it is shown. */
    private fun endedNotice(context: Context): Notification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.id == NOTIFICATION_ID && it.notification.channelId == CHANNEL_ENDED }
            ?.notification

    /** Posts a ringing notice that monitoring ended again, without sound and without the alarm screen. */
    private fun quieten(context: Context) {
        val notice = endedNotice(context) ?: return
        if (notice.flags and Notification.FLAG_INSISTENT == 0) return
        val quiet = Notification.Builder.recoverBuilder(context, notice)
            .setFullScreenIntent(null, false)
            .silent()
            .build()
        quiet.flags = quiet.flags and Notification.FLAG_INSISTENT.inv()
        context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, quiet)
    }

    /** F42: the user has seen the hint. Nothing more to say, also not after a restart of the phone. */
    fun seen(context: Context) {
        MonitorMode.endedUnexpectedly = false
        // Android may have resumed monitoring meanwhile; then the marker belongs to that run.
        if (MonitorMode.state == WatchdogState.OFF) MonitoringMarker(context).wasMonitoring = false
        cancel(context)
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private fun builder(context: Context, channel: String, title: String, text: String): Notification.Builder {
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_RESUMED, context.getString(R.string.channel_resumed), NotificationManager.IMPORTANCE_DEFAULT),
        )
        notifications.deleteNotificationChannel(CHANNEL_ENDED_BEFORE)
        notifications.createNotificationChannel(
            // The sound of the channel is the alarm sound of the phone; the one chosen in the app
            // (F23) needs the service, which is not there when this has to ring.
            NotificationChannel(CHANNEL_ENDED, context.getString(R.string.channel_ended), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        return Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
    }

    private fun notify(context: Context, builder: Notification.Builder) {
        context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, builder.build())
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE,
    )
}
