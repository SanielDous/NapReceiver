package io.github.sanieldous.napreceiver

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.runner.lifecycle.Stage
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.data.PictureZoomStore
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService

/** What the tests of a monitoring run leave behind is taken away before the next test. */
internal object Cleanup {

    /**
     * Stops monitoring, if it runs, and waits until the state says so. Issue #179: first writes the
     * log's lines on how long each new session took to play into logcat, for the pipeline.
     */
    fun stopMonitoring(context: Context) {
        DiagnosticLog.text().lineSequence()
            .filter { " plays: " in it || "first connection: " in it }
            .forEach { Log.i(SESSION_TIMES, it) }
        if (MonitorMode.state == WatchdogState.OFF) return
        context.startService(MonitorService.stopIntent(context))
        waitFor("monitoring is off") { MonitorMode.state == WatchdogState.OFF }
    }

    /**
     * Waits until the service is destroyed. Call it after every media controller of the test and
     * the activity are released: a bound controller keeps the service alive.
     */
    // getRunningServices is deprecated for the services of other apps; an app still gets its own.
    @Suppress("DEPRECATION")
    fun waitUntilServiceIsGone(context: Context) {
        val activities = context.getSystemService(ActivityManager::class.java)
        waitFor("the service is gone") {
            activities.getRunningServices(Int.MAX_VALUE).none { it.service.className == MonitorService::class.java.name }
        }
    }

    /**
     * Finishes the alarm screen and every main screen (also one that "Open app" opened beside the
     * scenario's), then closes [scenario]. Without the alarm screen the main screen under it comes
     * back, and [ActivityScenario.close] throws if it looks in the few milliseconds between its
     * restart and its start, a stage it knows no state for ("Current state was null unexpectedly.
     * Last stage = RESTARTED", CI run 52993885712). So the main screen is gone before it looks.
     */
    fun closeScreens(scenario: ActivityScenario<*>?) {
        Phone.finishAll(AlarmActivity::class.java)
        Phone.finishAll(MainActivity::class.java)
        waitFor("the main screen is gone") {
            Stage.values().filter { it != Stage.DESTROYED }.none { stage -> Phone.activitiesIn(stage).any { it is MainActivity } }
        }
        scenario?.close()
    }

    /**
     * Clears the stored settings and cameras, and the mark of a running monitoring (F41), so that
     * nothing of an earlier test looks like a run to resume.
     */
    fun clearStores(context: Context) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().clear().commit()
        MonitoringMarker(context).wasMonitoring = false
        PictureZoomStore(context).clear()
        // Issue #261: the permissions asked for, and the ticket of a notification's tap.
        context.getSharedPreferences("permissions_asked", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("start_ticket", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /**
     * Call it after `cancelAll()` where a test posts right away. Android carries the removal out a
     * little later and then also takes what was posted meanwhile (big run 52805801021, API 36: asked,
     * the alarm notification posted 2 ms later and removed after 5 ms more). An empty list does not
     * show that the removal is through, so a short calm follows.
     */
    fun waitUntilRemovalsEnd(context: Context) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        // Something posted late by the test before stands for good: the message names it.
        waitFor(
            "no notification of the app stands",
            detail = {
                notifications.activeNotifications.joinToString(prefix = ". Standing: ") {
                    "id ${it.id} on ${it.notification.channelId} \"${it.notification.extras.getCharSequence(Notification.EXTRA_TITLE)}\", " +
                        "posted ${System.currentTimeMillis() - it.postTime} ms ago"
                }
            },
        ) { notifications.activeNotifications.isEmpty() }
        SystemClock.sleep(REMOVAL_ENDS_MS)
    }

    private fun waitFor(what: String, detail: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        throw AssertionError("Timed out after $TIMEOUT_MS ms waiting until $what. State ${MonitorMode.state}${detail()}")
    }

    private const val TIMEOUT_MS = 20_000L
    private const val SESSION_TIMES = "SessionTimes"
    private const val POLL_MS = 100L
    private const val REMOVAL_ENDS_MS = 500L
}
