package io.github.sanieldous.napreceiver.playback

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.sanieldous.napreceiver.MainActivity
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.start.RestartOffer
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.CameraStore
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.data.SettingsStore
import io.github.sanieldous.napreceiver.data.StartTicketStore

/**
 * Section 14.3: the notification after a restart of the phone. Since Android 15 an app may not
 * start a service for media playback by itself after a restart, so the app can only say that
 * monitoring was running, and a tap starts it again.
 */
object RestartNotice {

    /** The service uses the numbers 1 to 5. */
    const val NOTIFICATION_ID = 6

    /**
     * Set on the intent that a tap on the notification sends to the activity. Issue #261 (10): it
     * holds the ticket of [StartTicketStore], not just "true", because any app may open the
     * activity with any extra; only the ticket makes it a start.
     */
    const val EXTRA_START = "io.github.sanieldous.napreceiver.extra.START_AFTER_RESTART"

    private const val CHANNEL = NotificationChannels.RESTART
    private const val LOG_TAG = "Restart"

    /** The service uses 0 for opening the app; with the same number the extra would get lost. */
    private const val REQUEST_TAP = 4

    /**
     * Shows the notification if monitoring was running when the phone went down, the setting is on
     * and there is a camera to start. Only reads what is stored: no service, no network. Without
     * the permission for notifications Android shows nothing.
     */
    fun showIfDue(context: Context) {
        // Android may tell late about the restart: the user can have started monitoring by then.
        if (MonitorMode.state != WatchdogState.OFF) {
            DiagnosticLog.add(LOG_TAG, "start of the phone reported, monitoring already runs: no notice")
            return
        }
        val due = runCatching {
            val marker = MonitoringMarker(context)
            val record = marker.record()
            val bootCount = marker.bootCount()
            val nowMs = SystemClock.elapsedRealtime()
            val settings = SettingsStore(context).load()
            // Asks for the list alone; the keystore is not needed for it.
            val cameraStored = !CameraStore(context).isEmpty()
            if (record.running && !RestartOffer.phoneRestarted(record, bootCount, nowMs)) {
                // Since Android 15 the app gets this broadcast also when it leaves the stopped state.
                DiagnosticLog.add(LOG_TAG, "the phone did not restart since the run: no notice")
                return@runCatching false
            }
            DiagnosticLog.add(
                LOG_TAG,
                "start of the phone reported, was monitoring=${record.running}, " +
                    "setting=${settings.startAfterBoot}, camera stored=$cameraStored",
            )
            RestartOffer.dueAfterBoot(record, bootCount, nowMs, settings, cameraStored)
        }.getOrElse {
            // The class alone: a message could name what is stored.
            DiagnosticLog.add(LOG_TAG, "start of the phone reported, stored state not read: ${it.javaClass.simpleName}")
            false
        }
        if (!due) return
        val notifications = context.getSystemService(NotificationManager::class.java)
        // A hint that matters for safety: it is shown on top and makes the sound of a notification.
        NotificationChannels.ensure(context)
        val text = context.getString(R.string.notice_restart_text)
        notifications.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL)
                .alone(NotificationGroups.RESTART)
                .setSmallIcon(R.drawable.ic_stat_monitor)
                .setColor(context.getColor(R.color.notification_warning))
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

    /**
     * What a tap on the notification sends: the app opens and is asked to start monitoring. Only
     * for the app's own notifications: the intent carries the secret ticket (issue #261 (10)).
     * Never throws: the notice "monitoring ended" is built ahead of its alarm. Without a ticket the
     * tap only opens the app.
     */
    fun tapIntent(context: Context): Intent {
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { StartTicketStore(context).issue() }
            .onSuccess { intent.putExtra(EXTRA_START, it) }
            .onFailure { DiagnosticLog.add(LOG_TAG, "no ticket for the tap: ${it.javaClass.simpleName}; the tap only opens the app") }
        return intent
    }

    /** Monitoring runs again, or the user has the app in front of them: the hint has done its job. */
    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }
}
