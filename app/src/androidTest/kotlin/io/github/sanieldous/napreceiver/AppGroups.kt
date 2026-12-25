package io.github.sanieldous.napreceiver

import android.app.NotificationManager
import android.service.notification.StatusBarNotification
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import org.junit.Assert.assertTrue

/**
 * The groups of the app's notifications (`NotificationGroups`): every notification of the app
 * stands in a group of the app, except the alarm (id 2 on the alarm channel), which stands in none.
 *
 * Android groups an app's notifications under a summary of its own as soon as two of them are in
 * no group (Android 13 to 15). With the alarm the only one, that never happens. And the alarm in no
 * group is passed to SystemUI's pipeline at once, where a member of a group waits 200 ms
 * (`GroupCoalescer`), so its screen and its heads-up come without that wait. A builder that forgets
 * its group, or an alarm put in one, turns the tests that call [assertOnlyTheAlarmUngrouped] red.
 */
object AppGroups {

    /** `MonitorService.NOTIFICATION_ALARM`: the alarm, the test alarm and the alarm of F41 in front. */
    private const val ALARM_ID = 2

    /** Android's own, hidden: `Notification.FLAG_AUTOGROUP_SUMMARY` and `GroupHelper.AUTOGROUP_KEY`. */
    private const val FLAG_AUTOGROUP_SUMMARY = 0x400
    private const val AUTOGROUP_KEY = "ranker_group"

    /** Android 16 names its groups after the section: `g:Aggregate_AlertingSection` and the like. */
    private const val AGGREGATE_KEY = "Aggregate_"

    /** Only Android sets this flag; a notification of the app with the tag alone is not excused. */
    private fun isAndroidsSummary(shown: StatusBarNotification): Boolean =
        shown.notification.flags and FLAG_AUTOGROUP_SUMMARY != 0

    fun isTheAlarm(shown: StatusBarNotification): Boolean =
        shown.id == ALARM_ID && shown.notification.channelId == NotificationChannels.ALARM

    /**
     * Every notification of the app stands in a group of the app, except the alarm, which stands in
     * none. A summary Android made itself is left to [autoGrouped].
     */
    fun assertOnlyTheAlarmUngrouped(notifications: NotificationManager) {
        val active = notifications.activeNotifications
        val ungrouped = active.filter { !isTheAlarm(it) && !isAndroidsSummary(it) && it.notification.group == null }
        assertTrue("every notification but the alarm stands in a group of the app:\n${shown(notifications)}", ungrouped.isEmpty())
        val alarmInGroup = active.filter { isTheAlarm(it) && it.notification.group != null }
        assertTrue("the alarm notification stands in no group:\n${shown(notifications)}", alarmInGroup.isEmpty())
    }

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
    fun shown(notifications: NotificationManager): String = notifications.activeNotifications.joinToString("\n") {
        "id ${it.id} tag ${it.tag} channel ${it.notification.channelId} flags 0x${Integer.toHexString(it.notification.flags)} " +
            "group ${it.notification.group} groupKey ${it.groupKey} isGroup ${it.isGroup}"
    }
}
