package io.github.sanieldous.napreceiver.playback

import android.app.Notification

/**
 * Every notification of the app but the alarm stands in a group of its own, without a summary, so
 * that Android 13 to 15 do not group the app's notifications themselves. The alarm (id 2: the
 * alarm, the test alarm and the alarm of F41 in front) stands in no group, exactly as before.
 *
 * Android groups an app's notifications under a summary of its own as soon as two of them are in no
 * group (`config_autoGroupAtCount` is 2 in Android 13 to 16). That summary takes the channel of the
 * notification that made the count reach two on Android 14 and 15 (by Android's source; seen on 15):
 * the alarm, posted while the notification of monitoring stands. When the alarm is acknowledged and
 * its notification goes, the summary stays for as long as one notification is left in the group,
 * i.e. for the whole run: a header on the alarm channel, ongoing and not dismissable, over the
 * notification of monitoring (big run 51774862828, API 35). Android 13 gives it the channel of the
 * first notification of the group, here "Überwachung" (by the source). With the alarm the app's
 * only notification in no group, the count never reaches two.
 *
 * The alarm stays out of every group because SystemUI holds back every post of a member of a group
 * for 200 ms before it shows it (`GroupCoalescer`, Android 13 to 16): in a group, the alarm's screen
 * and its heads-up came about 0.2 s later (535 ms instead of 277 to 356 ms from the alarm to its
 * screen, API 36). Its sound and vibration come from the service and never waited. The notice
 * "Überwachung beendet" (Interruption, id 7) is in a group: where it rings by itself with its full
 * screen intent, its screen comes those 0.2 s later, its ring (played by Android, not SystemUI)
 * does not.
 *
 * Android 16 groups differently, by its source: per section (alerting, silent), never the
 * notification of monitoring (a media notification), and it treats a member of a group without a
 * summary as ungrouped 3 s after its post (`DELAY_FORCE_REGROUP_TIME`). So the alarm beside another
 * notification of the app that alerts (the battery warning, "Bitte nicht stören", "camera moved")
 * is still bundled there under Android's summary; the groups here do not prevent that. Seen on API
 * 36 (CI 51789519009): the alarm beside the battery warning was bundled within 5 s of its post, and
 * Android marked both bundled notifications silent (`Notification.FLAG_SILENT`, 0x20000), the
 * ringing alarm included. By SystemUI's source such a notification gets no full screen intent and
 * no heads-up. The first alarm had opened its screen by then; whether a later alarm does while
 * Android's summary stands is tested in `AlarmBesideBundleE2eTest` (#363).
 *
 * A group without a summary is shown like a single notification. Every group here has exactly one
 * id, so no two notifications of the app ever share one. [Notification.GROUP_ALERT_ALL] is
 * Android's default and is set explicitly: with it, being in a group never silences a notification,
 * nor its heads-up or its full screen intent (Android mutes, and SystemUI suppresses, only a child
 * of a group that lets its summary alert, or a summary that lets its children alert).
 */
internal object NotificationGroups {
    const val MONITORING = "napreceiver.monitoring"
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
