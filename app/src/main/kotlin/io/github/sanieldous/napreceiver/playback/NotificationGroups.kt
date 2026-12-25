package io.github.sanieldous.napreceiver.playback

import android.app.Notification

/**
 * Each notification of the app stands in a group of its own, without a summary, so that Android
 * does not group the app's notifications itself.
 *
 * From two notifications of an app that are in no group, Android groups them under a summary of
 * its own (`config_autoGroupAtCount` is 2 in Android 13 to 16). On Android 14 and 15 that summary
 * takes the channel of the notification that made the count reach two: the alarm, posted while the
 * notification of monitoring stands. When the alarm is acknowledged and its notification goes, the
 * summary stays for as long as one notification is left in the group, i.e. for the whole run: a
 * header on the alarm channel, ongoing and not dismissable, over the notification of monitoring
 * (big run 51774862828, API 35). Android 13 takes the channel of the first notification for it.
 * Android 16 groups only within a section (alerting, silent), where the alarm and the notification
 * of monitoring are apart, and may group members of groups without a summary there as well; this
 * changes nothing there.
 *
 * A notification in a group of the app is left alone by that grouping on Android 13 to 15. A group
 * without a summary is shown like a single notification. Every group here has exactly one id, so
 * no two notifications of the app ever share one.
 *
 * [Notification.GROUP_ALERT_ALL] is Android's default and is set explicitly: with it, being in a
 * group never silences a notification, nor its heads-up or its full screen intent (Android mutes,
 * and SystemUI suppresses, only a child of a group that lets its summary alert, or a summary that
 * lets its children alert). The alarm must sound and open its screen exactly as before.
 */
internal object NotificationGroups {
    const val MONITORING = "napreceiver.monitoring"
    const val ALARM = "napreceiver.alarm"
    const val START_FAILURE = "napreceiver.start_failure"
    const val BATTERY = "napreceiver.battery"
    const val MOVED = "napreceiver.moved"
    const val BACK = "napreceiver.back"
    const val DND = "napreceiver.dnd"
    const val RESTART = "napreceiver.restart"
    const val INTERRUPTION = "napreceiver.interruption"
}

/** The notification is the only member of [group], which alerts as a single notification would. */
internal fun Notification.Builder.alone(group: String): Notification.Builder =
    setGroup(group).setGroupAlertBehavior(Notification.GROUP_ALERT_ALL)
