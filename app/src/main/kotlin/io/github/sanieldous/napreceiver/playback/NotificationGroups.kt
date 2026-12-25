package io.github.sanieldous.napreceiver.playback

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.sanieldous.napreceiver.MainActivity
import io.github.sanieldous.napreceiver.R
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The groups of the app's notifications, so that Android never bundles the alarm with them.
 *
 * - The alarm (id 2: the alarm, the test alarm and the alarm of F41 in front) stands in no group.
 *   It must not: SystemUI holds back every post of a member of a group for 200 ms before it shows
 *   it (`GroupCoalescer`, Android 13 to 16); in a group, the alarm's screen and heads-up came about
 *   0.2 s later (535 ms instead of 277 to 356 ms from the alarm to its screen, API 36).
 * - The notification of monitoring (id 1) stands in a group of its own, without a summary.
 * - Every notice (start failure 3, battery 4, camera moved 5, restart 6, interruption 7, connection
 *   back 8, "Bitte nicht stören" 9) stands in the one group [NOTICES], which has a summary of the
 *   app ([SUMMARY_ID]) for as long as one of them stands. Post and cancel them through [post] and
 *   [cancel], which keep the summary.
 *
 * Why, by Android's source and seen in the emulator:
 * - Android 13 to 15 group an app's notifications under a summary of their own as soon as two are
 *   in no group (`config_autoGroupAtCount` is 2). With the alarm the only one, they never do.
 * - Android 16 does that per section (alerting, silent), never for a media notification such as
 *   the one of monitoring, and it also counts a member of a group without a summary 3 s after its
 *   post (`GroupHelper.onNotificationPostedWithDelay`). It marks every notification it bundles
 *   silent (`FLAG_SILENT`), and while its summary stands it bundles a newly posted notification of
 *   that section before SystemUI sees it. Seen on API 36 (big run 51793924493): beside the battery
 *   warning, the alarm was bundled and marked silent, and the next alarm and the repeat (F26)
 *   opened no alarm screen. A member of a group that has its summary is never counted
 *   (`isGroupChildWithoutSummary`), and one group is no "sparse groups" (6 are needed), so with the
 *   notices under the app's own summary the alarm stays the only notification of its section
 *   Android could bundle, and the count never reaches two.
 *
 * The summary never alerts ([Notification.GROUP_ALERT_CHILDREN]); each notice alerts as before
 * ([Notification.GROUP_ALERT_ALL]: being in a group silences nothing, nor a heads-up or a full
 * screen intent). SystemUI shows a group with one member as that member alone; two or more stand
 * under one header of the app. When the user swipes away the last notice, SystemUI takes the
 * summary with it (`NotifCollection.fetchSummaryToDismiss`); the app takes it away when it cancels
 * the last one itself, and [tidy] catches any summary left without notices.
 */
internal object NotificationGroups {
    const val MONITORING = "napreceiver.monitoring"
    const val NOTICES = "napreceiver.notices"

    /** The app's summary of [NOTICES]; no other notification of the app has this id. */
    const val SUMMARY_ID = 20

    private const val REQUEST_OPEN = 20

    /**
     * The summary is looked after on a thread of its own, in the order of the posts and cancels:
     * reading the active notifications is a call into Android, and the posts that come right before
     * an alarm (the notice of F41, the cancel of "connection is back") must not hold it up.
     */
    private val summaryThread = Executors.newSingleThreadExecutor()

    /**
     * Notices posted in the last [FRESH_MS]: Android lists a post only once it has handled it, so
     * a notice just posted counts as standing even where the list does not show it yet.
     */
    private val fresh = ConcurrentHashMap<Int, Long>()
    private const val FRESH_MS = 2_000L

    /**
     * Posts the notice [notification] (built with [notice]) as [id]; the summary follows. [now]: in
     * this call, for a caller whose process may end right after it (a receiver without the service).
     */
    fun post(context: Context, id: Int, notification: Notification, now: Boolean = false) {
        fresh[id] = SystemClock.elapsedRealtime()
        context.getSystemService(NotificationManager::class.java).notify(id, notification)
        val app = context.applicationContext
        if (now) tidy(app) else summaryThread.execute { tidy(app) }
    }

    /** Cancels the notices [ids]; the summary goes after them if no other notice stands. */
    fun cancel(context: Context, vararg ids: Int) {
        ids.forEach { fresh.remove(it) }
        val notifications = context.getSystemService(NotificationManager::class.java)
        ids.forEach { notifications.cancel(it) }
        val app = context.applicationContext
        val gone = ids.toSet()
        summaryThread.execute { tidy(app, gone) }
    }

    /** [tidy] on the summary's own thread; for a check now and then. */
    fun tidyLater(context: Context) {
        val app = context.applicationContext
        summaryThread.execute { tidy(app) }
    }

    /**
     * The summary stands exactly while a notice stands: it goes when none is left, and comes back
     * if a notice stands without it. [gone] were just cancelled and may still be listed.
     */
    private fun tidy(context: Context, gone: Set<Int> = emptySet()) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        val active = runCatching { notifications.activeNotifications }.getOrNull() ?: return
        val now = SystemClock.elapsedRealtime()
        val standing = active.filter { it.notification.group == NOTICES && it.id != SUMMARY_ID }.map { it.id }.toSet() +
            fresh.filterValues { now - it < FRESH_MS }.keys - gone
        val hasSummary = active.any { it.id == SUMMARY_ID }
        when {
            standing.isEmpty() && hasSummary -> notifications.cancel(SUMMARY_ID)
            standing.isNotEmpty() && !hasSummary -> runCatching { notifications.notify(SUMMARY_ID, summary(context)) }
        }
    }

    private fun summary(context: Context): Notification {
        NotificationChannels.ensure(context)
        return Notification.Builder(context, NotificationChannels.NOTICES)
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setColor(context.getColor(R.color.notification_accent))
            .setContentTitle(context.getString(R.string.app_name))
            .setGroup(NOTICES)
            .setGroupSummary(true)
            // The summary never makes a sound, a vibration or a heads-up of its own.
            .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(context, REQUEST_OPEN, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
            .setAutoCancel(true)
            .build()
    }
}

/** The notification of monitoring: alone in its group, which has no summary. */
internal fun Notification.Builder.alone(group: String): Notification.Builder =
    setGroup(group).setGroupAlertBehavior(Notification.GROUP_ALERT_ALL)

/** A notice: in the group of the notices, alerting as a single notification would. */
internal fun Notification.Builder.notice(): Notification.Builder =
    setGroup(NotificationGroups.NOTICES).setGroupAlertBehavior(Notification.GROUP_ALERT_ALL)
