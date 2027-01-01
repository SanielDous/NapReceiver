package io.github.sanieldous.napreceiver.playback

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import io.github.sanieldous.napreceiver.MainActivity
import io.github.sanieldous.napreceiver.R

/**
 * Issue #316, F41: the app ends its own process to resume monitoring in a new one (playback wedged
 * in the process). An ordinary notification, posted just before the end, stays when the process
 * dies (only a forced stop, a removal of the app and a restart of the phone take an app's
 * notifications away), while the service's own notification goes with the service. On a phone
 * that does not start the service again it is the one trace on the screen that monitoring is not
 * running, for the parent who has just acknowledged the alarm.
 *
 * Visible but silent: the channel of the notices shows it at the top of the screen without a tone
 * or a vibration; the parent is awake and the alarm has just been acknowledged.
 *
 * Taken away by the service that resumes ([MonitorService] at the restart by Android, whatever it
 * decides: a resumed run, or the alarm that monitoring ended, which says more), by a normal start
 * and by a stop of the user. A restart of the phone takes it away with every notification; an
 * update of the app ([io.github.sanieldous.napreceiver.UpdateReceiver]) takes it away, since the
 * new version either resumes or says that monitoring ended.
 *
 * A notice like the others: in their group, under the summary of the app ([NotificationGroups]).
 *
 * Posted once and never updated, so Android, which sheds only updates (issue #370), never drops it.
 * It is posted right before the process ends, and the next process takes it away when it resumes; until
 * that one can post it again, the playback has to wedge anew, which takes 10 s at least, so the
 * cancel is long carried out.
 */
object RestartingNotice {

    /** The service uses 1 to 5, 8, 9 and 11; [RestartNotice] 6, [Interruption] 7, [NotificationGroups] 20. */
    const val NOTIFICATION_ID = 10

    private const val CHANNEL = NotificationChannels.NOTICES

    /** Apart from the other requests of the app (0 to 11), so that no other tap is replaced. */
    private const val REQUEST_TAP = 12

    /** Posts the notice; never throws, since the process ends right after it either way. */
    fun post(context: Context) {
        runCatching {
            NotificationChannels.ensure(context)
            val text = context.getString(R.string.notice_restarting_text)
            NotificationGroups.post(
                context,
                NOTIFICATION_ID,
                Notification.Builder(context, CHANNEL)
                    .notice()
                    .setSmallIcon(R.drawable.ic_stat_monitor)
                    .setColor(context.getColor(R.color.notification_warning))
                    .setContentTitle(context.getString(R.string.notice_restarting_title))
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setContentIntent(
                        PendingIntent.getActivity(
                            context,
                            REQUEST_TAP,
                            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        ),
                    )
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .build(),
            )
        }.onFailure { DiagnosticLog.add("Restarting", "notice not posted: ${it.javaClass.simpleName}") }
    }

    /** Monitoring runs again, ended in a way that says so, or was started or stopped by the user. */
    fun cancel(context: Context) {
        runCatching { NotificationGroups.cancel(context, NOTIFICATION_ID) }
    }
}
