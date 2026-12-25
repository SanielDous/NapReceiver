package io.github.sanieldous.napreceiver

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import io.github.sanieldous.napreceiver.playback.NotificationChannels

/**
 * Issue #370: keeps the app's package at Android's limit for notifications, so that a test can
 * show what the app posts while Android drops updates.
 *
 * NotificationManagerService (Android 13 to 17, `checkDisqualifyingFeatures`) drops an update of a
 * notification that stands or is still queued while the package posts more than
 * `mMaxPackageEnqueueRate` (5) a second, and logs "Package enqueue rate is … Shedding <key>"
 * at most once in 5 s for the whole phone. A new notification is never dropped. The rate is a
 * moving average of the accepted posts of the package, whoever in it posts: the test runs in the
 * app's process, so its updates count for the app.
 *
 * The burst updates one notification of its own, with [ID], every [PERIOD_MS]. The check of the
 * run's logs (`e2e/shed-notifications.py`, list in `e2e/shed-ids.txt`) ignores a shed of that id;
 * every other shed of the app fails the run. Android logs one shed in 5 s for the whole phone, so
 * during the burst and 5 s after it a shed of another notification is not seen in the log; the test
 * that uses the burst asserts the effect itself.
 */
class UpdateBurst(private val context: Context) {

    @Volatile
    private var running = false
    private var thread: Thread? = null

    fun start() {
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.notify(ID, build(0))
        val listedBy = SystemClock.elapsedRealtime() + 5_000
        while (notifications.activeNotifications.none { it.id == ID }) {
            check(SystemClock.elapsedRealtime() < listedBy) { "the burst's notification is not listed" }
            SystemClock.sleep(20)
        }
        running = true
        thread = Thread({
            var count = 1
            while (running) {
                notifications.notify(ID, build(count++))
                SystemClock.sleep(PERIOD_MS)
            }
        }, "update-burst").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(5_000)
        thread = null
        context.getSystemService(NotificationManager::class.java).cancel(ID)
    }

    private fun build(count: Int): Notification =
        // The channel "Überwachung" is of low importance: no heads-up over the screen, and on
        // Android 16 the burst stands in the silent section. A member of a group without a summary
        // is counted by Android 16's own bundling 3 s after its post; in the silent section it is
        // never bundled with the ringing notice that monitoring ended (alerting section), which
        // would make that notice silent.
        Notification.Builder(context, NotificationChannels.MONITORING)
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setContentTitle("Update burst of the test")
            .setContentText("update $count")
            .setGroup("napreceiver.test.burst")
            .setOnlyAlertOnce(true)
            .build()

    companion object {
        /** Shed on purpose; listed as ignored in `e2e/shed-ids.txt`. */
        const val ID = 9001

        const val PERIOD_MS = 5L

        /** Enough accepted posts for the moving average to stand at the limit (α 0.7 to 0.8). */
        const val WARM_UP_MS = 1_500L
    }
}
