package io.github.sanieldous.napreceiver.playback

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.sanieldous.napreceiver.Faults
import io.github.sanieldous.napreceiver.MainActivity
import io.github.sanieldous.napreceiver.R
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The groups of the app's notifications, so that Android never bundles the alarm with them.
 *
 * - The alarm (id 2: the alarm and the test alarm; id 11: the alarm of F41 that monitoring ended)
 *   stands in no group. The two never stand together: the service cancels 2 before it posts 11,
 *   and Android takes 11 away when the service goes in front with 1 for a new run.
 *   It must stand in none: SystemUI holds back every post of a member of a group for 200 ms before it shows
 *   it (`GroupCoalescer`, Android 13 to 16); in a group, the alarm's screen and heads-up came about
 *   0.2 s later (535 ms instead of 277 to 356 ms from the alarm to its screen, API 36).
 * - The notification of monitoring (id 1) stands in a group of its own, without a summary.
 * - Every notice (start failure 3, battery 4, camera moved 5, restart 6, interruption 7, connection
 *   back 8, "Bitte nicht stören" 9, restarting 10) stands in the one group [NOTICES], under a
 *   summary of the app ([SUMMARY_ID]). Post and cancel them only through [post] and [cancel].
 *
 * Why, by Android's source and seen in the emulator:
 * - Android 13 to 15 group an app's notifications under a summary of their own as soon as two are
 *   in no group (`config_autoGroupAtCount` is 2). With the alarm the only one, they never do.
 * - Android 16 does that per section (alerting, silent), never for a media notification such as
 *   the one of monitoring. It also counts, 3 s after its post, a member of a group without its
 *   summary, and a summary without members (`GroupHelper.onNotificationPostedWithDelay`). It marks
 *   every notification it bundles silent (`FLAG_SILENT`), and while its summary stands it bundles a
 *   newly posted notification of that section before SystemUI sees it. Seen on API 36 (big run
 *   51793924493): beside the battery warning, the alarm was bundled and marked silent, and the next
 *   alarm and the repeat (F26) opened no alarm screen. A member whose summary stands is never
 *   counted, and one group is no "sparse groups" (6 are needed), so with every notice under the
 *   app's summary the alarm stays the only notification Android could bundle, and the count never
 *   reaches two. Each half alone would be counted, so the two must stand together:
 *
 * The rules that keep them together:
 * - [post] posts the summary first, unless it stands, and then the notice, in the caller's thread
 *   and under [lock]. No notice is ever posted without its summary in front of it in Android's
 *   queue. The summary is not posted with every notice: Android drops the updates of an app that
 *   posts more than five times a second.
 * - The summary goes on the channel of the notice it is posted for, so a channel the user switched
 *   off ("Hinweise", say) never takes it while a notice on another channel (the battery warning)
 *   stands. If the channel it stands on is switched off later, Android takes it away; [tidy] posts
 *   it again on the channel of a notice that still stands. If every channel of the standing notices
 *   is off, nothing of the app stands that Android could bundle.
 * - [cancel] cancels without [lock]: it is on the alarm's path and must never wait. The summary
 *   goes later, in [tidy], which decides under [lock] from what Android lists and from what was
 *   posted in the last [FRESH_MS] (Android lists a post some milliseconds late), and cancels the summary
 *   when nothing stands. Android cancels every member with a summary, so a decision and its cancel
 *   must not let a post fall between them: [lock] keeps them apart, and a post after the cancel
 *   brings its own summary. When a decision rested on a post not yet listed, [tidy] looks again
 *   after [FRESH_MS]. A notice that is listed without the summary has lost it, however short ago
 *   the app posted the summary; [tidy] posts it again.
 * - A summary left by a process that died stands and is taken over ([summaryStands], [tidy]).
 *
 * The alarm never takes [lock]. [post] holds it across two posts and one look at Android's list;
 * [tidy] reads Android's list and the channels before it takes [lock] and holds it across one post
 * or cancel only. So a [post] on the main thread waits at most for one such call of [tidy].
 *
 * The summary never alerts ([Notification.GROUP_ALERT_CHILDREN]); each notice alerts as before
 * ([Notification.GROUP_ALERT_ALL]: being in a group silences nothing, nor a heads-up or a full
 * screen intent). SystemUI shows a group with one member as that member alone; two or more stand
 * under one header of the app. A tap on the header opens the app and takes nothing away. When the
 * user swipes away or taps the last notice, SystemUI takes the summary with it
 * (`NotifCollection.fetchSummaryToDismiss`); otherwise [tidy] takes it: after a cancel of the app,
 * 1 s after every post, when the app comes to the front, and every 30 s while monitoring runs.
 * A last look 2.5 s after every post only puts a missing summary back ([tidy]).
 */
internal object NotificationGroups {
    const val MONITORING = "napreceiver.monitoring"
    const val NOTICES = "napreceiver.notices"

    /** The app's summary of [NOTICES]; no other notification of the app has this id. */
    const val SUMMARY_ID = 20

    /** How long a post counts as standing although Android may not list it yet. */
    const val FRESH_MS = 2_000L

    private const val REQUEST_OPEN = 20

    /** When [post] looks again whether the summary stands, well before Android 16's 3 s. */
    private const val SECOND_LOOK_MS = 1_000L

    /** The last look after a post: later than any usual delay in Android, and still before those 3 s. */
    const val LAST_LOOK_MS = 2_500L

    private val lock = Any()

    /** Notices posted in the last [FRESH_MS], with the time of their post. */
    private val fresh = ConcurrentHashMap<Int, Long>()

    /** The channel of each notice the app posted and has not cancelled. */
    private val channelOf = ConcurrentHashMap<Int, String>()

    /** Under [lock]: the channel of the summary's last post by the app, and when. */
    private var summaryChannel: String? = null
    private var summaryPostedAt = 0L

    /** Under [lock]: [tidy] cancelled the summary since its last post; Android may still list it. */
    private var summaryCancelled = false

    /** [tidy] runs here, in the order of the cancels, apart from the caller. */
    private val worker = Executors.newSingleThreadScheduledExecutor()

    /**
     * Posts the summary on the notice's channel unless it stands, then the notice [notification]
     * (built with [notice]) as [id].
     */
    fun post(context: Context, id: Int, notification: Notification) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        val app = context.applicationContext
        val channel = notification.channelId ?: NotificationChannels.NOTICES
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            if (!summaryStands(notifications)) {
                runCatching { notifications.notify(SUMMARY_ID, summary(app, channel)) }
                summaryChannel = channel
                summaryPostedAt = now
                summaryCancelled = false
            }
            fresh[id] = now
            channelOf[id] = channel
            notifications.notify(id, notification)
        }
        // A second look: a removal of the summary without the app (the last notice swiped, "clear
        // all") still queued in Android when [summaryStands] looked leaves this notice without its
        // summary. Android 16 counts it 3 s after the post; this look puts the summary back at
        // about 1 s, also with monitoring off, where nothing else would look.
        worker.schedule({ tidy(app, emptySet()) }, SECOND_LOOK_MS, TimeUnit.MILLISECONDS)
        // That look sees the summary of before if Android is more than a second behind with the
        // removal; with monitoring off nothing would look again until the app is opened.
        worker.schedule({ tidy(app, emptySet(), repairFor = id) }, LAST_LOOK_MS, TimeUnit.MILLISECONDS)
    }

    /**
     * Under [lock]: whether the summary stands, so that [post] need not post it again. Android drops
     * the updates of an app that posts more than five times a second (`mMaxPackageEnqueueRate`;
     * CI 51806440177: the quiet update of "Überwachung beendet" after the acknowledge was lost when
     * every notice brought its summary), so the summary is posted only when it is missing: when
     * [tidy] cancelled it since its last post ([summaryCancelled]), or Android does not list it. One
     * left by a process that died stands and is taken over with its channel, so that the ring of
     * "Überwachung beendet" after a restart stays the app's first post (issue #370). A summary just
     * posted and not listed yet is posted once more, which costs one post; a
     * summary taken away without the app (SystemUI with the last notice, "clear all", Android with
     * its switched-off channel) must never be counted as standing (CI 51812874553).
     */
    private fun summaryStands(notifications: NotificationManager): Boolean {
        if (summaryCancelled || (Faults.summaryPostedAgain && summaryChannel == null)) return false
        val listed = runCatching { notifications.activeNotifications.firstOrNull { it.id == SUMMARY_ID } }.getOrNull() ?: return false
        if (summaryChannel == null) summaryChannel = listed.notification.channelId
        return true
    }

    /**
     * Cancels the notices [ids], without waiting; the summary goes after them if no other notice stands.
     *
     * Do not post the same id again right behind it where the notice must not be lost: until
     * Android has handled the cancel, the post counts as an update, which Android drops while the
     * app posts more than about five times a second, and the cancel then takes the old one away
     * (CI 52741089116). Wait until Android no longer lists it, as `Interruption.keepQuietly` does.
     */
    fun cancel(context: Context, vararg ids: Int) {
        ids.forEach {
            fresh.remove(it)
            channelOf.remove(it)
        }
        // Through NotificationChannels: a notice taken away is never moved to its new channel again.
        ids.forEach { NotificationChannels.cancel(context, it) }
        val app = context.applicationContext
        val gone = ids.toSet()
        worker.execute { tidy(app, gone) }
    }

    /** [tidy] on its own thread; when the app comes to the front and now and then. */
    fun tidyLater(context: Context) {
        val app = context.applicationContext
        worker.execute { tidy(app, emptySet()) }
    }

    /**
     * The summary stands exactly while a notice stands, on the channel of one of them that is not
     * switched off. [gone] were just cancelled and may still be listed.
     *
     * With [repairFor], the last look after the post of that notice, it only posts a missing
     * summary, and only while the app has not cancelled the notice. It never takes the summary away:
     * a post counts as standing for [FRESH_MS], and if Android is further behind than that and lists
     * nothing yet, the cancel would take the notice with it.
     */
    private fun tidy(context: Context, gone: Set<Int>, repairFor: Int? = null) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        // Calls into Android before the lock, so that a post waits for one call at most.
        val listed = runCatching { notifications.activeNotifications }.getOrNull() ?: return
        val listedNotices = listed.filter { it.notification.group == NOTICES && it.id != SUMMARY_ID }
            .associate { it.id to it.notification.channelId }
        val listedSummary = listed.firstOrNull { it.id == SUMMARY_ID }
        val summaryListed = listedSummary != null
        val summaryOn = synchronized(lock) {
            // Left by a process that died: taken over as in [summaryStands], not posted again.
            if (summaryChannel == null && !summaryCancelled && !Faults.summaryPostedAgain) summaryChannel = listedSummary?.notification?.channelId
            summaryChannel
        }
        val channels = (listedNotices.values + channelOf.values + listOfNotNull(summaryOn)).toSet()
        val open = channels.filter { channel ->
            runCatching { notifications.getNotificationChannel(channel) }.getOrNull()
                ?.let { it.importance != NotificationManager.IMPORTANCE_NONE } == true
        }.toSet()
        var again = false
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            val freshIds = fresh.filterValues { now - it < FRESH_MS }.keys.toSet()
            val listedIds = listedNotices.keys - gone
            val standing = listedIds + freshIds
            if (repairFor != null && (standing.isEmpty() || !channelOf.containsKey(repairFor))) return@synchronized
            again = (freshIds - listedIds).isNotEmpty()
            if (standing.isEmpty()) {
                // Also a summary not listed yet: a cancel of nothing does no harm.
                notifications.cancel(SUMMARY_ID)
                summaryChannel = null
                summaryCancelled = true
                return@synchronized
            }
            val postedJustNow = now - summaryPostedAt < FRESH_MS
            val onOpenChannel = summaryChannel?.let { it in open } == true
            // The app's own post counts only while no notice is listed either: the summary is in
            // Android's queue before its notice, so a listed notice without it has lost it (a
            // removal still queued when [post] looked), and it is posted again. Should this list
            // have been read just before the summary got in, that costs one silent post.
            val summaryComing = postedJustNow && listedIds.isEmpty()
            if ((summaryListed || summaryComing) && onOpenChannel) return@synchronized
            val channel = standing.firstNotNullOfOrNull { id -> (listedNotices[id] ?: channelOf[id])?.takeIf { it in open } }
                // Every channel of the standing notices is off: nothing stands that Android could bundle.
                ?: return@synchronized
            runCatching { notifications.notify(SUMMARY_ID, summary(context, channel)) }
            summaryChannel = channel
            summaryPostedAt = now
            summaryCancelled = false
            // The user may have swiped the last notice since the list was read; the summary would
            // stand alone then. An ordinary look, which may take it away, follows this last one.
            if (repairFor != null) again = true
        }
        if (again) worker.schedule({ tidy(context, emptySet()) }, FRESH_MS, TimeUnit.MILLISECONDS)
    }

    private fun summary(context: Context, channel: String): Notification =
        Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setColor(context.getColor(R.color.notification_accent))
            .setContentTitle(context.getString(R.string.app_name))
            .setGroup(NOTICES)
            .setGroupSummary(true)
            // The summary never makes a sound, a vibration or a heads-up of its own.
            .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            // It says the app's name only; the notices decide what the lock screen shows of them.
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            // No auto cancel: a tap on the header would take every notice with the summary.
            .setContentIntent(
                PendingIntent.getActivity(context, REQUEST_OPEN, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
            .build()
}

/** The notification of monitoring: alone in its group, which has no summary. */
internal fun Notification.Builder.alone(group: String): Notification.Builder =
    setGroup(group).setGroupAlertBehavior(Notification.GROUP_ALERT_ALL)

/** A notice: in the group of the notices, alerting as a single notification would. */
internal fun Notification.Builder.notice(): Notification.Builder =
    setGroup(NotificationGroups.NOTICES).setGroupAlertBehavior(Notification.GROUP_ALERT_ALL)
