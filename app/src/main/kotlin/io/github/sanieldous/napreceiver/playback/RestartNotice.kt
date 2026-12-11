package io.github.sanieldous.napreceiver.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import io.github.sanieldous.napreceiver.MainActivity
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.start.RestartOffer
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.data.SettingsStore

/**
 * Section 14.3: the notification after a restart of the phone. Since Android 15 an app may not
 * start a service for media playback by itself after a restart, so the app can only say that
 * monitoring was running, and a tap starts it again.
 */
object RestartNotice {

    /** The service uses the numbers 1 to 5. */
    const val NOTIFICATION_ID = 6

    /** Set on the intent that a tap on the notification sends to the activity. */
    const val EXTRA_START = "io.github.sanieldous.napreceiver.extra.START_AFTER_RESTART"

    private const val CHANNEL = "restart"

    /** The service uses 0 for opening the app; with the same number the extra would get lost. */
    private const val REQUEST_TAP = 4

    /**
     * Shows the notification if monitoring was running when the phone went down, the setting is on
     * and there is a camera to start. Only reads what is stored: no service, no network. Without
     * the permission for notifications Android shows nothing.
     */
    fun showIfDue(context: Context) {
        val due = runCatching {
            RestartOffer.dueAfterBoot(
                wasMonitoring = MonitoringMarker(context).wasMonitoring,
                settings = SettingsStore(context).load(),
                // Asks for the list alone; the keystore is not needed for it.
                cameraStored = !CameraStore(context).isEmpty(),
            )
        }.getOrDefault(false)
        if (!due) return
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            // A hint that matters for safety: it is shown on top and makes the sound of a notification.
            NotificationChannel(CHANNEL, context.getString(R.string.channel_restart), NotificationManager.IMPORTANCE_HIGH),
        )
        val text = context.getString(R.string.notice_restart_text)
        notifications.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_monitor)
                .setContentTitle(context.getString(R.string.notice_restart_title))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(
                    PendingIntent.getActivity(
                        context,
                        REQUEST_TAP,
                        tapIntent(context),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .build(),
        )
    }

    /** What a tap on the notification sends: the app opens and is asked to start monitoring. */
    fun tapIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_START, true)

    /** Monitoring runs again, or the user has the app in front of them: the hint has done its job. */
    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }
}
