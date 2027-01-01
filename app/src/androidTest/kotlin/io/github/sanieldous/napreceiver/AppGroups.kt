package io.github.sanieldous.napreceiver

import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import io.github.sanieldous.napreceiver.playback.NotificationGroups
import org.junit.Assert.assertTrue

/**
 * The groups of the app's notifications (`NotificationGroups`): the alarm (id 2 or 11 on the
 * alarm channel, never both) stands in no group, the notification of monitoring in a group of its own, and every
 * notice in the group of the notices, under the app's own summary, which never alerts.
 *
 * Android groups an app's notifications under a summary of its own as soon as two of them are in
 * no group (Android 13 to 15); Android 16 also counts a member of a group without a summary. With
 * the alarm the only one, that never happens. And the alarm in no group is passed to SystemUI's
 * pipeline at once, where a member of a group waits 200 ms (`GroupCoalescer`), so its screen and
 * its heads-up come without that wait. A builder that forgets its group, a notice posted without
 * the summary, or an alarm put in a group turns the tests that call [assertOnlyTheAlarmUngrouped] red.
 */
object AppGroups {

    /** `MonitorService.NOTIFICATION_ALARM`: the alarm of monitoring and the test alarm. */
    private const val ALARM_ID = 2

    /** `MonitorService.NOTIFICATION_ENDED_ALARM`: the alarm of F41 that monitoring ended. */
    private const val ENDED_ALARM_ID = 11

    /** Android's own, hidden: `Notification.FLAG_AUTOGROUP_SUMMARY` and `GroupHelper.AUTOGROUP_KEY`. */
    private const val FLAG_AUTOGROUP_SUMMARY = 0x400
    private const val AUTOGROUP_KEY = "ranker_group"

    /** Android 16 names its groups after the section: `g:Aggregate_AlertingSection` and the like. */
    private const val AGGREGATE_KEY = "Aggregate_"

    /** Only Android sets this flag; a notification of the app with the tag alone is not excused. */
    private fun isAndroidsSummary(shown: StatusBarNotification): Boolean =
        shown.notification.flags and FLAG_AUTOGROUP_SUMMARY != 0

    /** Either of the two; a test that knows which one asks for that one. */
    fun isTheAlarm(shown: StatusBarNotification): Boolean = isTheMonitoringAlarm(shown) || isTheEndedAlarm(shown)

    fun isTheMonitoringAlarm(shown: StatusBarNotification): Boolean =
        shown.id == ALARM_ID && shown.notification.channelId == NotificationChannels.ALARM

    fun isTheEndedAlarm(shown: StatusBarNotification): Boolean =
        shown.id == ENDED_ALARM_ID && shown.notification.channelId == NotificationChannels.ALARM

    /**
     * Every notification of the app stands in a group of the app, except the alarm, which stands in
     * none and is never two (issue #395). A summary Android made itself is left to [autoGrouped].
     */
    fun assertOnlyTheAlarmUngrouped(notifications: NotificationManager) {
        val active = notifications.activeNotifications
        val ungrouped = active.filter { !isTheAlarm(it) && !isAndroidsSummary(it) && it.notification.group == null }
        assertTrue("every notification but the alarm stands in a group of the app:\n${shown(notifications)}", ungrouped.isEmpty())
        assertTrue("at most one alarm notification stands:\n${shown(notifications)}", active.count { isTheAlarm(it) } <= 1)
        val alarmInGroup = active.filter { isTheAlarm(it) && it.notification.group != null }
        assertTrue("the alarm notification stands in no group:\n${shown(notifications)}", alarmInGroup.isEmpty())
        val strays = active.filter {
            !isTheAlarm(it) && !isAndroidsSummary(it) &&
                it.notification.group !in setOf<String?>(NotificationGroups.MONITORING, NotificationGroups.NOTICES)
        }
        assertTrue("every notice stands in the group of the notices:\n${shown(notifications)}", strays.isEmpty())
        assertSummaryStandsWithTheNotices(notifications)
    }

    /**
     * The app's summary of the notices: no notice is ever listed without it (the app posts it in
     * front of every notice, so this holds at every look, without a grace), it never stands alone
     * longer than [SUMMARY_ALONE_MS] (the app takes it away after the last notice), it never
     * alerts, shows the app's name only on the lock screen, and a tap on it takes nothing away.
     */
    fun assertSummaryStandsWithTheNotices(notifications: NotificationManager) {
        assertNoNoticeWithoutSummary(notifications)
        val deadline = SystemClock.elapsedRealtime() + SUMMARY_ALONE_MS
        while (summaryAlone(notifications) && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(POLL_MS)
        assertTrue("the app's summary does not stand alone:\n${shown(notifications)}", !summaryAlone(notifications))
        summary(notifications)?.notification?.let {
            assertTrue("the summary is the group's: ${it.group}", it.group == NotificationGroups.NOTICES && it.flags and Notification.FLAG_GROUP_SUMMARY != 0)
            assertTrue("the summary never alerts", it.groupAlertBehavior == Notification.GROUP_ALERT_CHILDREN)
            assertTrue("the summary shows on the lock screen with the app's name only", it.visibility == Notification.VISIBILITY_PUBLIC)
            assertTrue("a tap on the summary takes no notice away", it.flags and Notification.FLAG_AUTO_CANCEL == 0)
        }
    }

    /** At this look: a notice of the app is listed only with the app's summary. */
    fun assertNoNoticeWithoutSummary(notifications: NotificationManager) {
        val problem = noticeWithoutSummary(notifications)
        assertTrue("a notice stands without the app's summary:\n$problem", problem == null)
    }

    /** What the app's notifications look like if a notice is listed without the summary, else null. */
    fun noticeWithoutSummary(notifications: NotificationManager): String? {
        val active = notifications.activeNotifications
        val notice = active.any { it.notification.group == NotificationGroups.NOTICES && it.id != NotificationGroups.SUMMARY_ID }
        return if (notice && active.none { it.id == NotificationGroups.SUMMARY_ID }) describe(active) else null
    }

    private fun summaryAlone(notifications: NotificationManager): Boolean {
        val active = notifications.activeNotifications
        return active.any { it.id == NotificationGroups.SUMMARY_ID } &&
            active.none { it.notification.group == NotificationGroups.NOTICES && it.id != NotificationGroups.SUMMARY_ID }
    }

    /** The app's own summary of the notices, if it stands. */
    fun summary(notifications: NotificationManager): StatusBarNotification? =
        notifications.activeNotifications.firstOrNull { it.id == NotificationGroups.SUMMARY_ID }

    /** The app looks again [NotificationGroups.FRESH_MS] after a post it could not see yet; a margin on top. */
    const val SUMMARY_ALONE_MS = NotificationGroups.FRESH_MS * 2 + 1_000L
    private const val POLL_MS = 100L

    /**
     * The alarm at first sight, before Android 16 may bundle it: not a member of any group in the
     * sense of SystemUI (`StatusBarNotification.isGroup()`: no group, no sort key, no group key
     * Android gave it). That one condition is what makes SystemUI hold a post back for 200 ms
     * (`GroupCoalescer`), so this is the guard for the alarm's screen and heads-up on every image.
     */
    fun assertTheAlarmIsNoGroupMember(notifications: NotificationManager) {
        val alarm = notifications.activeNotifications.firstOrNull { isTheAlarm(it) }
            ?: throw AssertionError("the alarm notification is posted:\n${shown(notifications)}")
        assertTrue("the alarm is no member of a group for SystemUI:\n${shown(notifications)}", !alarm.isGroup)
    }

    /**
     * What Android grouped of the app's notifications by itself: its summary (flag
     * FLAG_AUTOGROUP_SUMMARY, tag "ranker_group") and its members, whose group key ends in
     * "g:ranker_group" (Android 13 to 15) or holds "g:Aggregate_" (Android 16).
     */
    fun autoGrouped(notifications: NotificationManager): List<StatusBarNotification> =
        notifications.activeNotifications.filter {
            it.notification.flags and FLAG_AUTOGROUP_SUMMARY != 0 || it.tag == AUTOGROUP_KEY ||
                it.groupKey.endsWith("|g:$AUTOGROUP_KEY") || "|g:$AGGREGATE_KEY" in it.groupKey
        }

    /**
     * The lines of `dumpsys notification` about the app's notifications. Android's record of its
     * summary carries the channel Android moved it to when a member went, which the posted
     * notification (and so [shown]) does not say.
     */
    fun records(packageName: String): String {
        val out = StringBuilder()
        var inApp = false
        for (line in Phone.shell("dumpsys notification --noredact").lines()) {
            if ("NotificationRecord(" in line) inApp = packageName in line
            if (inApp && RECORD_FIELDS.any { it in line }) out.append(line.trim()).append('\n')
        }
        return out.toString().ifEmpty { "(no record of the app)" }
    }

    /** What `dumpsys notification` says of a record that matters here. */
    private val RECORD_FIELDS = listOf("NotificationRecord(", "key=", "groupKey=", "flags=", "mId=", "channel", "importance=")

    /** Every notification of the app, for messages. */
    fun shown(notifications: NotificationManager): String = describe(notifications.activeNotifications)

    private fun describe(active: Array<StatusBarNotification>): String = active.joinToString("\n") {
        "id ${it.id} tag ${it.tag} channel ${it.notification.channelId} flags 0x${Integer.toHexString(it.notification.flags)} " +
            "group ${it.notification.group} groupKey ${it.groupKey} isGroup ${it.isGroup}"
    }
}
