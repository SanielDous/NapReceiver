package io.github.sanieldous.napreceiver.playback

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.sanieldous.napreceiver.AlarmActivity
import io.github.sanieldous.napreceiver.Faults
import io.github.sanieldous.napreceiver.MainActivity
import io.github.sanieldous.napreceiver.R
import io.github.sanieldous.napreceiver.core.resume.GapLength
import io.github.sanieldous.napreceiver.core.resume.ResumePolicy
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.MonitoringMarker

/**
 * F41 to F43: what the user is told when the app's process died while monitoring was running.
 * Either monitoring runs again and the notice says how long it was interrupted, or it could not be
 * resumed and the notice says that nothing is monitored, with a tap that starts it again the way
 * of the start button. The home screen says that monitoring is not running any more when the app
 * is opened (F42).
 */
object Interruption {

    /** The service uses 1 to 5, the notice after a restart of the phone 6. */
    const val NOTIFICATION_ID = 7

    /** "Was interrupted and runs again": worth seeing, but the user may silence it. */
    private const val CHANNEL_RESUMED = NotificationChannels.RESUMED

    /** "Ended unexpectedly": nothing is monitored. Rings like an alarm clock; see [NotificationChannels.ENDED]. */
    private const val CHANNEL_ENDED = NotificationChannels.ENDED
    private const val LOG_TAG = "Interruption"

    /** 0 to 4 are taken by the service and the notice after a restart of the phone. */
    private const val REQUEST_TAP = 5
    private const val REQUEST_OPEN = 6
    private const val REQUEST_FULL_SCREEN = 7

    /** [keepQuietly]: how soon it looks whether a cancelled notice is gone. */
    private const val GONE_MS = 50L

    /** [keepQuietly]: when it looks at what stands after its post. */
    private const val STANDS_MS = 250L

    /**
     * [keepQuietly] ends after this many looks, about 1 s if Android lists the old notice all that
     * time. The last one cancels it once more and posts the quiet one without waiting any longer.
     */
    private const val MAX_LOOKS = 20

    private val main = Handler(Looper.getMainLooper())

    /** The next look of [keepQuietly], while one is due; the notice may be missing for that moment. */
    @Volatile
    private var quietLook: Runnable? = null

    /** Why monitoring could not be resumed. */
    enum class Ended {
        /** The process died again and again shortly after resuming (F41). */
        REPEATED,

        /** Android did not let the service go in front again, or no stored camera was there. */
        NOT_RESUMED,
    }

    /**
     * F41: monitoring runs again; said once the stream is back. Silent when the alarm sounds
     * anyway. Returns the text, for the app (F25: also when notifications are not allowed).
     *
     * Issue #98: after an update of the app it says so, and comes without a sound: the update was
     * no fault, and nothing is to be done. [endedBeforeUpdate]: the run had ended long before the
     * update (see [ResumePolicy.endedBeforeUpdate]); then the update is not named as the cause.
     */
    fun notifyResumed(
        context: Context,
        gapMs: Long,
        afterError: Boolean,
        alarm: Boolean,
        afterUpdate: Boolean = false,
        endedBeforeUpdate: Boolean = false,
    ): String {
        val gap = GapLength.of(gapMs)
        val reason = reason(afterError, afterUpdate, endedBeforeUpdate)
        val text = context.getString(
            if (gap.inMinutes) R.string.notice_resumed_minutes else R.string.notice_resumed_seconds,
            gap.amount,
        ) + (reason?.let { " " + context.getString(it) } ?: "")
        notify(
            context,
            builder(context, CHANNEL_RESUMED, context.getString(R.string.notice_resumed_title), text)
                .setContentIntent(openApp(context))
                .setCategory(Notification.CATEGORY_STATUS)
                .apply { if (alarm || afterUpdate) silent() },
        )
        return text
    }

    /**
     * F41, F42: monitoring is off and could not be resumed. A tap starts it the way of the start
     * button. [ringing]: it rings like an alarm clock until it is seen, with the alarm screen over
     * the lock screen as far as Android allows; that is for when the service cannot sound the
     * alarm itself. Otherwise it comes without sound, next to the alarm of the service.
     */
    fun notifyEnded(
        context: Context,
        ended: Ended,
        afterError: Boolean,
        ringing: Boolean,
        afterUpdate: Boolean = false,
        endedBeforeUpdate: Boolean = false,
    ) {
        forgetQuietLook()
        NotificationGroups.post(context, NOTIFICATION_ID, endedNotification(context, ended, afterError, ringing, afterUpdate, endedBeforeUpdate))
        DiagnosticLog.add(LOG_TAG, "notice: monitoring ended ($ended), ringing=$ringing")
    }

    /**
     * F41: the alarm that said monitoring ended is acknowledged. The notice stays, or comes back if
     * it was swiped away, and never rings on; see [keepQuietly]. Only a test passes [looksLeft], to
     * reach the last look at once.
     */
    fun endedAcknowledged(
        context: Context,
        ended: Ended,
        afterError: Boolean,
        afterUpdate: Boolean,
        endedBeforeUpdate: Boolean,
        looksLeft: Int = MAX_LOOKS,
    ) = keepQuietly(
        context,
        endedNotification(context, ended, afterError, ringing = false, afterUpdate, endedBeforeUpdate),
        looksLeft = looksLeft,
    )

    private fun endedNotification(
        context: Context,
        ended: Ended,
        afterError: Boolean,
        ringing: Boolean,
        afterUpdate: Boolean,
        endedBeforeUpdate: Boolean,
    ): Notification {
        val reason = reason(afterError, afterUpdate, endedBeforeUpdate)
        val text = context.getString(
            if (ended == Ended.REPEATED) R.string.notice_ended_repeated else R.string.notice_ended_text,
        ) + (reason?.let { " " + context.getString(it) } ?: "")
        val title = context.getString(R.string.notice_ended_title)
        val builder = builder(context, CHANNEL_ENDED, title, text)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    REQUEST_TAP,
                    RestartNotice.tapIntent(context),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .setCategory(Notification.CATEGORY_ALARM)
        if (ringing) {
            builder.setFullScreenIntent(
                PendingIntent.getActivity(
                    context,
                    REQUEST_FULL_SCREEN,
                    AlarmActivity.endedIntent(
                        context,
                        context.getString(R.string.alarm_title_ended),
                        // The screen has no tap that starts monitoring; it says what to do instead.
                        context.getString(
                            if (ended == Ended.REPEATED) R.string.cause_ended_repeated else R.string.cause_ended_not_resumed,
                        ),
                    ),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
                true,
            )
        } else {
            builder.silent()
        }
        val notification = builder.build()
        // Rings again and again until the user takes notice, like the alarm itself.
        if (ringing) notification.flags = notification.flags or Notification.FLAG_INSISTENT
        return notification
    }

    /**
     * Leaves [quiet] standing, the notice that monitoring ended without its ring, whatever Android
     * drops. A quiet post over a ringing notice is an update, and Android drops updates without a
     * word while the app posts more than about five a second (issue #370): the notice would ring on
     * after the acknowledgement until somebody saw it. So:
     * - the quiet notice stands already: nothing is posted;
     * - anything else stands under this number: it is cancelled, which Android never drops and which
     *   ends its sound at once. Only when Android no longer lists it the quiet one is posted, a new
     *   notification then, which Android never drops either;
     * - none stands (swiped away): the quiet one is posted;
     * - after a post one more look: a ring still on its way when this began is cancelled as well.
     *   If nothing stands then, the user took it away, and it does not come back.
     *
     * For about [GONE_MS] no notice stands; should the process die just then, the hint of the home
     * screen (F42) is what is left. Every caller and every look is on the main thread, where the
     * notice is posted and cancelled too, so nothing taken away meanwhile comes back.
     */
    private fun keepQuietly(context: Context, quiet: Notification, posted: Boolean = false, looksLeft: Int = MAX_LOOKS) {
        forgetQuietLook()
        val app = context.applicationContext
        val listed = runCatching {
            app.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.id == NOTIFICATION_ID }
        }.getOrNull()?.notification
        val postNow = listed == null
        when {
            listed == null && posted -> return
            listed == null -> {
                NotificationGroups.post(app, NOTIFICATION_ID, quiet)
                DiagnosticLog.add(LOG_TAG, "notice: posted without its ring")
            }
            listed.channelId == CHANNEL_ENDED && listed.flags and Notification.FLAG_INSISTENT == 0 -> return
            Faults.quietByUpdate -> {
                NotificationGroups.post(app, NOTIFICATION_ID, quiet)
                return
            }
            // Not through NotificationGroups: the notice comes back in a moment, and the summary
            // of the notices stays for it.
            else -> {
                NotificationChannels.cancel(app, NOTIFICATION_ID)
                // The last look: Android handles the cancel and then this post, in that order. It may
                // count the post as an update and drop it, but nothing rings either way.
                if (looksLeft == 0) NotificationGroups.post(app, NOTIFICATION_ID, quiet)
            }
        }
        if (looksLeft == 0) return
        val look = Runnable { keepQuietly(app, quiet, posted = postNow, looksLeft = looksLeft - 1) }
        quietLook = look
        main.postDelayed(look, if (postNow) STANDS_MS else GONE_MS)
    }

    private fun forgetQuietLook() {
        quietLook?.let(main::removeCallbacks)
        quietLook = null
    }

    /** The sentence after the notice that says why monitoring was interrupted, if one is known. */
    private fun reason(afterError: Boolean, afterUpdate: Boolean, endedBeforeUpdate: Boolean): Int? = when {
        afterUpdate && endedBeforeUpdate -> R.string.notice_after_update_late
        afterUpdate -> R.string.notice_after_update
        afterError -> R.string.notice_after_error
        else -> null
    }

    /**
     * The way of the support library to post without sound: a member of a group that only lets
     * its summary alert. It stays in the group of the notices, whose summary never alerts
     * (NotificationGroups), so nothing of the group makes a sound for it.
     */
    private fun Notification.Builder.silent(): Notification.Builder =
        setGroup(NotificationGroups.NOTICES).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)

    /**
     * F42: the app is in front with monitoring off. A run of this start of the phone that nobody
     * ended is said on the home screen; a marker of an earlier start of the phone has done its job
     * with the notice after the restart (14.3) and goes.
     */
    fun checkOnOpen(context: Context) {
        if (MonitorMode.state != WatchdogState.OFF) return
        val marker = MonitoringMarker(context)
        val ended = runCatching {
            ResumePolicy.endedUnexpectedly(marker.record(), marker.bootCount(), SystemClock.elapsedRealtime())
        }.getOrDefault(false)
        if (ended) {
            if (!MonitorMode.endedUnexpectedly) DiagnosticLog.add(LOG_TAG, "app opened: monitoring ended without a stop in the app")
            MonitorMode.endedUnexpectedly = true
            // The user is at the phone: a notice that rings goes quiet, but stays until the home
            // screen shows the hint (see hintShown); the app may open on another screen.
            quieten(context)
        } else {
            marker.wasMonitoring = false
        }
    }

    /**
     * F42: the home screen shows the hint. The notice that monitoring ended has done its job, unless
     * the service still sounds the alarm, whose notice stays until it is acknowledged.
     */
    fun hintShown(context: Context) {
        if (!MonitorMode.alarmSounding && endedShown(context)) cancel(context)
    }

    /** Whether the notice that monitoring ended is shown, or about to be again ([keepQuietly]). */
    fun endedShown(context: Context): Boolean = quietLook != null || endedNotice(context) != null

    /** The notice that monitoring ended, if it is shown. */
    private fun endedNotice(context: Context): Notification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.id == NOTIFICATION_ID && it.notification.channelId == CHANNEL_ENDED }
            ?.notification

    /** Puts a quiet notice in the place of a ringing one that monitoring ended, without the alarm screen. */
    private fun quieten(context: Context) {
        val notice = endedNotice(context) ?: return
        if (notice.flags and Notification.FLAG_INSISTENT == 0) return
        val quiet = Notification.Builder.recoverBuilder(context, notice)
            .setFullScreenIntent(null, false)
            .silent()
            .build()
        quiet.flags = quiet.flags and Notification.FLAG_INSISTENT.inv()
        keepQuietly(context, quiet)
    }

    /** F42: the user has seen the hint. Nothing more to say, also not after a restart of the phone. */
    fun seen(context: Context) {
        MonitorMode.endedUnexpectedly = false
        // Android may have resumed monitoring meanwhile; then the marker belongs to that run.
        if (MonitorMode.state == WatchdogState.OFF) MonitoringMarker(context).wasMonitoring = false
        cancel(context)
    }

    fun cancel(context: Context) {
        forgetQuietLook()
        NotificationGroups.cancel(context, NOTIFICATION_ID)
    }

    private fun builder(context: Context, channel: String, title: String, text: String): Notification.Builder {
        NotificationChannels.ensure(context)
        // In the group of the notices (NotificationGroups); silent() keeps it there without sound.
        return Notification.Builder(context, channel)
            .notice()
            .setSmallIcon(R.drawable.ic_stat_monitor)
            // Issue #114: the end of monitoring rings like the alarm and has its red.
            .setColor(context.getColor(if (channel == CHANNEL_ENDED) R.color.notification_alarm else R.color.notification_accent))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
    }

    private fun notify(context: Context, builder: Notification.Builder) {
        forgetQuietLook()
        NotificationGroups.post(context, NOTIFICATION_ID, builder.build())
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE,
    )
}
