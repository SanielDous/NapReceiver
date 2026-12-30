package io.github.sanieldous.napreceiver.playback

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import io.github.sanieldous.napreceiver.core.resume.PlaybackWedge
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState

/**
 * Issue #316, review of PR #367 (S1): playback wedged in this process while monitoring is off,
 * after a start that failed (F22a, no alarm) or a stop of the user. Nothing in the process brings
 * the playback back, so every later start in it would fail as well. The process ends, so that the
 * next start runs in a new one. Nothing is monitored then: nothing is lost, nothing is resumed (the
 * marker says that nothing runs), and no alarm sounds.
 *
 * Never in front of the user: the process ends once the app was left ([PlaybackWedge.mayEndWhileOff]
 * on two checks in a row, so not while an activity is being made anew), and not while it was left
 * on a page that takes input ([inputPageOpen]): the camera's address and password typed there are
 * not kept by Android. A start tapped before that fails again and says to leave the app for a
 * moment (F22a). What the failed start said stays in its notification, which outlives the
 * process; the line on the home screen goes with the process.
 *
 * Main thread only.
 */
internal object WedgedProcess {

    private const val LOG_TAG = "Monitor"
    private const val CHECK_MS = 1_000L

    /** The app was left at this many checks in a row before the process ends. */
    private const val CHECKS_LEFT = 2

    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null

    /** The playback of this process is wedged. */
    var seen: Boolean = false
        private set

    /** The app shows a page other than its home screen: what was typed there would be lost. */
    var inputPageOpen: Boolean = false

    /** Called once at the first check that knows of the wedge while monitoring is off: a failed start adds what to do. */
    var onSeen: (() -> Unit)? = null

    /** The stop that waits, or waited until the wedge was seen. */
    private var watched: PlaybackWedge? = null
    private var checksLeft = 0

    private val check = object : Runnable {
        override fun run() {
            val context = appContext ?: return
            val wedge = watched ?: return
            if (!wedge.waits()) {
                // The playback thread got past it: no wedge, or none any more.
                forget()
                return
            }
            if (!seen) {
                // While monitoring runs the service counts the ticks itself.
                if (MonitorMode.state == WatchdogState.OFF) wedge.tick()
                if (wedge.wedged()) {
                    seen = true
                    DiagnosticLog.add(LOG_TAG, "playback wedged while monitoring is off: a stop of the player not carried out")
                }
            }
            if (seen && MonitorMode.state == WatchdogState.OFF) {
                onSeen?.invoke()
                onSeen = null
            }
            val mayEnd = seen && PlaybackWedge.mayEndWhileOff(
                state = MonitorMode.state,
                sounding = MonitorMode.alarmSounding || MonitorMode.testAlarmSounding,
                startedActivities = StartedActivities.count,
                inputPageOpen = inputPageOpen,
            )
            checksLeft = if (mayEnd) checksLeft + 1 else 0
            if (checksLeft >= CHECKS_LEFT) end(context) else main.postDelayed(this, CHECK_MS)
        }
    }

    /**
     * A stop of the player waits for the playback thread: the service saw the wedge, or monitoring
     * ended before the wait was long enough to be one. It is watched on until it is carried out.
     */
    fun watch(context: Context, wedge: PlaybackWedge) {
        if (!wedge.waits() || (seen && wedge !== watched)) return
        appContext = context.applicationContext
        watched = wedge
        if (wedge.wedged()) seen = true
        main.removeCallbacks(check)
        main.postDelayed(check, CHECK_MS)
    }

    private fun end(context: Context) {
        DiagnosticLog.add(LOG_TAG, "the app ends its process while nothing is monitored, so that the next start works (playback wedged)")
        forget()
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val forTests = if (debuggable) MonitorService.processEndForTests else null
        if (forTests != null) forTests() else Process.killProcess(Process.myPid())
    }

    /** Nothing is watched any more: the thread works, or (in tests) the process counts as a new one. */
    fun forget() {
        main.removeCallbacks(check)
        watched = null
        onSeen = null
        seen = false
        checksLeft = 0
    }
}

/**
 * How many activities of the app are started now, for [WedgedProcess]. Each activity registers
 * this in its `onCreate`, before its own start; registering again changes nothing.
 */
internal object StartedActivities : Application.ActivityLifecycleCallbacks {

    var count: Int = 0
        private set

    /** The app's own activities; the tests start others in the same process. */
    private val own = mutableSetOf<Class<out Activity>>()

    fun register(activity: Activity) {
        if (own.isEmpty()) activity.application.registerActivityLifecycleCallbacks(this)
        own += activity.javaClass
    }

    override fun onActivityStarted(activity: Activity) {
        if (activity.javaClass in own) count++
    }

    override fun onActivityStopped(activity: Activity) {
        if (activity.javaClass in own && count > 0) count--
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
