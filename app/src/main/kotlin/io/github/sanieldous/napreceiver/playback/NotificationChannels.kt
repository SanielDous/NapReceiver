package io.github.sanieldous.napreceiver.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.media.AudioAttributes
import android.media.RingtoneManager
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.view.ChannelMove

/**
 * The notification channels of the app, in one place, each with a name and a sentence in Android's
 * settings that says what it is for (decision of 12.12.2026, issue #93).
 *
 * The alarm has a channel of its own: whoever switches off the notices that the connection is back
 * must not switch off the alarm screen with them. Android keeps the importance and the sound a
 * channel was made with, and what the user set for it, so the alarm got a new id when it was
 * separated from the notices; the channel they shared before is deleted. A notification that still
 * stands on it is posted again on the channel it belongs to first, so that none is lost.
 */
object NotificationChannels {

    /** The ongoing notification while monitoring runs. Quiet; the media card shows the same. */
    const val MONITORING = "monitoring"

    /**
     * The alarm and the test alarm: shown at the top of the screen and as the alarm screen over
     * the lock screen. The sound comes from the service on the alarm stream (F23), not from here.
     */
    const val ALARM = "connection_alarm"

    /**
     * What only informs: the connection is back, monitoring did not start (F22a), the camera has a
     * new address (F38). At the top of the screen, as the alarm channel showed them before, but
     * without a sound of its own.
     */
    const val NOTICES = "notices"

    /** F28: the warning of a low battery. The service plays its short tone itself. */
    const val WARNING = "warning"

    /** F41, issue #98: monitoring runs again after an interruption. Worth seeing, may be silenced. */
    const val RESUMED = "resumed"

    /** 14.3: the reminder after a restart of the phone. */
    const val RESTART = "restart"

    /**
     * F41: monitoring ended and could not be resumed. Rings like an alarm clock, also when no
     * process of the app is left to sound the alarm. A channel keeps the sound it was made with,
     * so this one has a new id; the one before it without that sound is deleted.
     */
    const val ENDED = "ended_alarm"

    /** Before the alarm had a channel of its own it shared this one with the notices. */
    private const val ALARM_AND_NOTICES_BEFORE = "alarm"
    private const val ENDED_BEFORE = "ended"
    private const val LOG_TAG = "Channels"

    /** Longer than the half second between the app's own updates of a notification (issue #275). */
    private const val MOVE_CHECK_MS = 1_000L

    /** The checks after a move of the old channel, by tag and id. */
    private val movement = ChannelMove<Pair<String?, Int>>()

    /** The languages the names and descriptions were last given in, by [ensure]. */
    @Volatile
    private var namedIn: LocaleList? = null

    /** Creates every channel, or updates its name and description, and moves what stood on an old one. */
    fun ensure(context: Context) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannels(
            listOf(
                channel(context, MONITORING, R.string.channel_monitoring, R.string.channel_monitoring_text, NotificationManager.IMPORTANCE_LOW),
                // The sound comes from the service on the alarm stream, not from the notification.
                channel(context, ALARM, R.string.channel_alarm, R.string.channel_alarm_text, NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                },
                // F22a: at the top of the screen, without a tone or a vibration of its own.
                channel(context, NOTICES, R.string.channel_notices, R.string.channel_notices_text, NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                    enableVibration(false)
                },
                // F28: the service plays the warning tone itself on the alarm stream.
                channel(context, WARNING, R.string.channel_warning, R.string.channel_warning_text, NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                },
                channel(context, RESUMED, R.string.channel_resumed, R.string.channel_resumed_text, NotificationManager.IMPORTANCE_DEFAULT),
                // A hint that matters for safety: it is shown on top and makes the sound of a notification.
                channel(context, RESTART, R.string.channel_restart, R.string.channel_restart_text, NotificationManager.IMPORTANCE_HIGH),
                // The sound of the channel is the alarm sound of the phone; the one chosen in the app
                // (F23) needs the service, which is not there when this has to ring.
                channel(context, ENDED, R.string.channel_ended, R.string.channel_ended_text, NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    enableVibration(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            ),
        )
        runCatching { notifications.deleteNotificationChannel(ENDED_BEFORE) }
        migrate(context, notifications)
        namedIn = context.resources.configuration.locales
    }

    /**
     * Issue #230: names the channels anew when the language of [context] is no longer the one they
     * were named in, as after a choice under Settings -> Apps -> App languages. Android shows the
     * names the app gave last, also in its own settings. Called on every change of configuration of
     * the screen and the service; does nothing when the language stayed.
     */
    fun followLanguage(context: Context) {
        if (context.resources.configuration.locales != namedIn) ensure(context)
    }

    /**
     * Whether the user switched off the alarm channel in Android's settings, or turned it below
     * high importance (silent, no pop-up): then the alarm screen does not appear. The sound comes
     * from the app and is not touched (the check before a start).
     */
    fun alarmBlocked(context: Context): Boolean =
        importance(context, ALARM)?.let { it < NotificationManager.IMPORTANCE_HIGH } ?: false

    /**
     * The channels of safety notices that are switched off: the notices, which carry "monitoring
     * did not start" (F22a), and the end of monitoring, which rings when the app cannot sound the
     * alarm (F41); that one counts as off once it no longer makes a sound.
     */
    fun blockedNoticeChannels(context: Context): List<String> = buildList {
        if (importance(context, NOTICES) == NotificationManager.IMPORTANCE_NONE) add(NOTICES)
        if (importance(context, ENDED)?.let { it < NotificationManager.IMPORTANCE_DEFAULT } == true) add(ENDED)
    }

    private fun importance(context: Context, id: String): Int? =
        context.getSystemService(NotificationManager::class.java).getNotificationChannel(id)?.importance

    /**
     * The channel the alarm shared with the notices goes. What stands on it is posted again first,
     * with the same id, on the channel it belongs to now, without alerting again: deleting a channel
     * takes its notifications away. A channel that still carries the notification of a running
     * service cannot be deleted; that is tried again next time.
     *
     * A move is an update, and Android drops an app's updates without a word while the app posts
     * more than five a second (issue #275). A dropped move would leave the notification on the old
     * channel, and deleting the channel would take it away. So the channel goes only once nothing
     * stands on it any more: what is still there after [MOVE_CHECK_MS] is moved once more, and
     * checked once more after that; what then still stands keeps the channel until the next start.
     */
    private fun migrate(context: Context, notifications: NotificationManager) {
        if (notifications.getNotificationChannel(ALARM_AND_NOTICES_BEFORE) == null) return
        // A chain of checks runs already (the screen and the service both start within a second):
        // it moves and deletes; a second one would move again.
        if (movement.pending) return
        val left = onOldChannel(notifications)
        if (left.isEmpty()) {
            deleteOldChannel(notifications)
            return
        }
        if (!movement.begin()) return
        move(context, notifications, left)
        checkMove(context, last = false)
    }

    /**
     * The app took the notification [id] away (and with [tag]). Every removal of a notification
     * of the app goes through here (the notices through [NotificationGroups.cancel], which calls it):
     * one taken away while a move is checked is never moved again. Only the summary of the notices
     * goes without it; it never stood on the old channel.
     */
    fun cancel(context: Context, id: Int, tag: String? = null) {
        movement.cancelled(tag to id)
        context.getSystemService(NotificationManager::class.java).cancel(tag, id)
    }

    /**
     * Posts [left], which stands on the old channel, on its new one. A notice joins the group of
     * the notices, behind its summary (see [NotificationGroups]); the alarm stays in no group.
     */
    private fun move(context: Context, notifications: NotificationManager, left: List<StatusBarNotification>) {
        left.forEach { shown ->
            val alarm = shown.notification.category == Notification.CATEGORY_ALARM
            runCatching {
                val moved = Notification.Builder.recoverBuilder(context, shown.notification)
                    .setChannelId(if (alarm) ALARM else NOTICES)
                    .setOnlyAlertOnce(true)
                if (alarm) {
                    notifications.notify(shown.tag, shown.id, moved.build())
                } else {
                    // No notice of the app ever had a tag.
                    NotificationGroups.post(context, shown.id, moved.setGroup(NotificationGroups.NOTICES).build())
                }
            }.onFailure { DiagnosticLog.add(LOG_TAG, "notification not moved: ${it.javaClass.simpleName}") }
        }
    }

    private fun checkMove(context: Context, last: Boolean) {
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            val notifications = app.getSystemService(NotificationManager::class.java)
            if (notifications.getNotificationChannel(ALARM_AND_NOTICES_BEFORE) == null) {
                movement.end()
                return@postDelayed
            }
            val left = onOldChannel(notifications)
            when (val step = movement.check(left.map { it.tag to it.id }, last)) {
                ChannelMove.Step.Delete -> deleteOldChannel(notifications)
                is ChannelMove.Step.MoveAgain<*> -> {
                    DiagnosticLog.add(LOG_TAG, "a notification is still on the old channel, moved again")
                    move(app, notifications, left.filter { (it.tag to it.id) in step.keys })
                    checkMove(app, last = true)
                }
                ChannelMove.Step.Keep -> DiagnosticLog.add(LOG_TAG, "a notification is still on the old channel, kept until the next start")
            }
        }, MOVE_CHECK_MS)
    }

    /**
     * What the app shows on the old channel. Not the summaries of groups: the app's own summary
     * (see [NotificationGroups]) never stood on that channel. The ones there are Android's own
     * (`AUTOGROUP_SUMMARY`, from Android 16 one per section, on the channel of a notification of
     * the group); Android keeps them in step by itself, and moving one would post
     * a copy (CI 51382583839).
     */
    private fun onOldChannel(notifications: NotificationManager) = notifications.activeNotifications.filter {
        it.notification.channelId == ALARM_AND_NOTICES_BEFORE && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
    }

    private fun deleteOldChannel(notifications: NotificationManager) {
        runCatching { notifications.deleteNotificationChannel(ALARM_AND_NOTICES_BEFORE) }
            .onSuccess { DiagnosticLog.add(LOG_TAG, "channel of alarm and notices separated") }
            .onFailure { DiagnosticLog.add(LOG_TAG, "old channel not deleted yet: ${it.javaClass.simpleName}") }
    }

    private fun channel(context: Context, id: String, name: Int, description: Int, importance: Int): NotificationChannel =
        NotificationChannel(id, context.getString(name), importance).apply { this.description = context.getString(description) }
}
