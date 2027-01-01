package io.github.sanieldous.napreceiver

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import io.github.sanieldous.napreceiver.playback.NotificationGroups
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #93: the alarm has a channel of its own, apart from what only informs, and every channel
 * says in Android's settings what it is for. An install from before, where alarm and notices shared
 * one channel, loses none of what stands on it.
 */
@RunWith(AndroidJUnit4::class)
class NotificationChannelsTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @Before
    fun setUp() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        notifications.cancelAll()
        // Android carries the removal out a little later, and it then also takes what the test has
        // posted meanwhile (run 52805801021, API 36: asked at 18:58:07.401, id 2 posted 2 ms later
        // and removed at .408 with the reason "cancelled by the app"). So let it finish first.
        SystemClock.sleep(REMOVAL_ENDS_MS)
    }

    @After
    fun tearDown() {
        notifications.cancelAll()
        runCatching { notifications.deleteNotificationChannel(OLD_CHANNEL) }
        runCatching { notifications.deleteNotificationChannel(BURST_CHANNEL) }
    }

    @Test
    fun theAlarmHasAChannelOfItsOwnAndEveryChannelSaysWhatItIsFor() {
        NotificationChannels.ensure(context)
        val alarm = channel(NotificationChannels.ALARM)
        val notices = channel(NotificationChannels.NOTICES)
        assertNotEquals(NotificationChannels.ALARM, NotificationChannels.NOTICES)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, alarm.importance)
        assertNull("the sound comes from the app on the alarm stream", alarm.sound)
        // Its visibility on the lock screen is not asked: Android lets only the user set it on a
        // channel. The notification itself is public.
        assertEquals("notices show at the top of the screen", NotificationManager.IMPORTANCE_HIGH, notices.importance)
        assertNull("notices make no sound", notices.sound)
        assertFalse("notices do not vibrate", notices.shouldVibrate())
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel(NotificationChannels.MONITORING).importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel(NotificationChannels.RESUMED).importance)
        assertTrue("the end of monitoring rings", channel(NotificationChannels.ENDED).sound != null)
        for (id in ALL) {
            val description = channel(id).description
            assertTrue("$id says what it is for", !description.isNullOrBlank())
        }
        assertEquals(context.getString(R.string.channel_alarm_text), alarm.description)
        assertNull("the channel of before is gone", notifications.getNotificationChannel(OLD_CHANNEL))
    }

    /**
     * An alarm and a notice on the channel of before: each moves to its own channel with its id,
     * and the channel of before goes. Right before the move the app posts a burst of updates, so
     * that Android may drop the moves (issue #275, more than five updates a second): the move must
     * hold all the same, whatever ran before this test.
     */
    @Test
    fun whatStoodOnTheSharedChannelMovesAndTheOldChannelGoes() {
        notifications.createNotificationChannel(
            NotificationChannel(OLD_CHANNEL, "Alarm and connection notices", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
            },
        )
        notifications.notify(
            ALARM_ID,
            Notification.Builder(context, OLD_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_monitor)
                .setContentTitle("No connection to the camera")
                .setCategory(Notification.CATEGORY_ALARM)
                .build(),
        )
        notifications.notify(
            NOTICE_ID,
            Notification.Builder(context, OLD_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_monitor)
                .setContentTitle("Connection back")
                .build(),
        )
        // The notification of the burst below stands from here on, so that each post of the burst is
        // an update Android may drop: on Android 13 and 14 one that is only queued does not count.
        notifications.createNotificationChannel(NotificationChannel(BURST_CHANNEL, "Burst", NotificationManager.IMPORTANCE_LOW))
        notifications.notify(BURST_ID, burstNotification(0))
        waitUntil {
            val active = notifications.activeNotifications
            active.count { it.notification.channelId == OLD_CHANNEL } == 2 && active.any { it.id == BURST_ID }
        }
        // Moving posts both notifications again with their ids, which Android counts as updates, and
        // Android drops updates while an app posts more than five a second (mMaxPackageEnqueueRate,
        // an average that decays with the time since the last post). The test before this one in
        // its shard leaves the rate above that: CI 51351116915, "Package enqueue rate is 6.85.
        // Shedding ...|1|" at 14:27:45, and both moved notifications dropped a second later
        // ("Cannot find enqueued record ...|2|", "...|3|"). On a phone the notifications of before
        // stood for hours before the update. After 3 s without a post, the test's own posts
        // stay below the limit; the burst below then drives it above on purpose, for the moves only.
        SystemClock.sleep(RATE_DECAYS_MS)
        // The wait above also counts a notification Android has only queued: activeNotifications
        // lists those as well. Android can still drop one of them before it is shown, and then the
        // app has nothing to move (big run 51600394062, API 33: id 2 queued at 14:26:55.095, "Cannot
        // find enqueued record ...|2|" 200 ms later, and only id 3 moved). By now both are shown or
        // gone; the test goes on only when both still stand where the app is to find them. Android 16
        // may add a summary of its own for the two on that channel (id 0 in CI 51628652483), which
        // the app does not move; it does not count here.
        val before = notifications.activeNotifications.filter { it.notification.channelId == OLD_CHANNEL }.map { it.id }.toSet()
        if (!before.containsAll(setOf(ALARM_ID, NOTICE_ID))) {
            throw AssertionError("one of the test's own posts was dropped or removed before the app ran: on the old channel ${before.sorted()}\n${diagnosis()}")
        }
        assertTrue("the notification of the burst stands", notifications.activeNotifications.any { it.id == BURST_ID })

        // Android 13 and 14 count a post only when it is shown, up to 200 ms after the call. With a
        // pause between them the first posts count while the burst still runs, so that the update
        // Android drops first, the only one it logs within 5 s, is one of the burst and not a move.
        repeat(BURST) { n ->
            notifications.notify(BURST_ID, burstNotification(n + 1))
            SystemClock.sleep(BURST_PAUSE_MS)
        }
        NotificationChannels.ensure(context)

        // Posting is asynchronous, and the old channel goes only once nothing stands on it, after
        // a second at the earliest (a move Android dropped is made again). Wait for all of it.
        waitUntil {
            val active = notifications.activeNotifications
            active.none { it.notification.channelId == OLD_CHANNEL } &&
                active.any { it.id == ALARM_ID } && active.any { it.id == NOTICE_ID } &&
                notifications.getNotificationChannel(OLD_CHANNEL) == null
        }
        val alarm = notifications.activeNotifications.single { it.id == ALARM_ID }.notification
        val notice = notifications.activeNotifications.single { it.id == NOTICE_ID }.notification
        assertEquals(NotificationChannels.ALARM, alarm.channelId)
        assertEquals("No connection to the camera", alarm.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(NotificationChannels.NOTICES, notice.channelId)
        // The alarm stays in no group; the notice joins the others under the app's summary, or
        // Android 16 would count it beside the alarm and could bundle and silence the two.
        assertNull("the moved alarm is in no group", alarm.group)
        assertEquals("the moved notice is in the group of the notices", NotificationGroups.NOTICES, notice.group)
        assertTrue("its summary stands", notifications.activeNotifications.any { it.id == NotificationGroups.SUMMARY_ID })
        assertEquals("Connection back", notice.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(notifications.getNotificationChannel(OLD_CHANNEL))
    }

    private fun burstNotification(n: Int): Notification =
        Notification.Builder(context, BURST_CHANNEL).setSmallIcon(R.drawable.ic_stat_monitor).setContentTitle("Update $n").build()

    /** Whether a monitoring service of an earlier test still runs: it cancels the app's ids 2 and 3. */
    @Suppress("DEPRECATION") // getRunningServices still lists the app's own services.
    private fun serviceRuns(): Boolean = context.getSystemService(ActivityManager::class.java)
        .getRunningServices(Int.MAX_VALUE).any { it.service.className == MonitorService::class.java.name }

    /**
     * This app's posts and removals from Android's event log, with the pid of the caller and the
     * reason as NotificationListenerService numbers it (REASON_APP_CANCEL, REASON_CHANNEL_REMOVED,
     * ...): whether the app itself or Android took a moved notification away. The requests
     * (notification_cancel, notification_cancel_all) name the caller; notification_canceled names
     * each notification that really went, with its reason, also one that was only queued.
     */
    private fun removals(): String =
        Phone.shell("logcat -d -b events -s notification_cancel notification_cancel_all notification_canceled notification_enqueue")
            .lines().filter { context.packageName in it }.takeLast(REMOVALS).joinToString("\n")

    /**
     * Android drops an update of a notification without a word to the app when the app posts more
     * than about five a second, and logs it at most every five seconds, in the system log. The
     * counts of the drops per app are in `dumpsys notification`.
     */
    private fun rateLimit(): String {
        val stats = Phone.shell("dumpsys notification").lines()
            .filter { it.contains("rate", ignoreCase = true) || it.contains("quota", ignoreCase = true) }
            .take(RATE_LINES)
        val log = Phone.shell("logcat -d -b system -s NotificationService").lines()
            .filter { it.contains("rate", ignoreCase = true) || it.contains(context.packageName) }
            .takeLast(RATE_LINES)
        return (stats + log).joinToString("\n")
    }

    private fun channel(id: String): NotificationChannel = checkNotNull(notifications.getNotificationChannel(id)) { "no channel $id" }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError("timed out: ${diagnosis()}")
    }

    private fun diagnosis(): String =
        "${notifications.activeNotifications.map { "${it.id} on ${it.notification.channelId}" }}\n" +
            "monitoring service running: ${serviceRuns()}\n" +
            "who removed this app's notifications (events log, pid of the remover, reason):\n${removals()}\n" +
            "Android's limit on updates (dumpsys notification, system log):\n${rateLimit()}"

    private companion object {
        const val OLD_CHANNEL = "alarm"
        const val ALARM_ID = 2
        const val NOTICE_ID = 3
        const val BURST_CHANNEL = "test_burst"
        const val BURST_ID = 40

        /**
         * Enough updates to bring Android above its limit from any start: its average gap begins at
         * 1000 s and keeps 0.8 of itself per post on Android 13 and 14, so 0.2 s takes about 38
         * posts, after the 200 ms (20 posts) in which none counts yet.
         */
        const val BURST = 80
        const val BURST_PAUSE_MS = 10L
        const val WAIT_MS = 10_000L
        const val POLL_MS = 100L
        const val RATE_DECAYS_MS = 3_000L
        const val REMOVAL_ENDS_MS = 1_000L
        const val REMOVALS = 60
        const val RATE_LINES = 30
        val ALL = listOf(
            NotificationChannels.MONITORING,
            NotificationChannels.ALARM,
            NotificationChannels.NOTICES,
            NotificationChannels.WARNING,
            NotificationChannels.RESUMED,
            NotificationChannels.RESTART,
            NotificationChannels.ENDED,
        )
    }
}
