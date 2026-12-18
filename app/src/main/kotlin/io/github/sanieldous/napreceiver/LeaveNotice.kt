package io.github.sanieldous.napreceiver

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import io.github.sanieldous.napreceiver.core.view.LeaveHint
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService

/**
 * F9a, issue #195: when the user leaves the app while monitoring runs, a short text toast says
 * that it goes on, in words that are true right now ([LeaveHint]). Main thread only. It lives as
 * long as the process, so that the minute between two hints holds also when Android builds the
 * activity anew.
 */
internal object LeaveNotice {

    /** On the clock of SystemClock.elapsedRealtime(); null before the first hint of this process. */
    var lastShownMs: Long? = null

    /**
     * For tests: gets the hint in place of the toast, which a test cannot read reliably on recent
     * versions of Android (System UI draws text toasts). Null shows the toast. Debug builds only.
     */
    @VisibleForTesting
    @Volatile
    var forTests: ((LeaveHint) -> Unit)? = null

    /**
     * The activity went out of sight. [changingConfiguration]: it is built anew; [openedByApp]: the
     * app itself opened what came in front; [stopping]: the user asked to end monitoring.
     */
    fun left(context: Context, changingConfiguration: Boolean, openedByApp: Boolean, stopping: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        // The same check as for the picture in the notification (F11a), with its seam for tests.
        val lockedForTests = if (debuggable) MonitorService.screenLockedForTests else null
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val hint = LeaveHint.whenLeaving(
            changingConfiguration = changingConfiguration,
            openedByApp = openedByApp,
            screenOn = lockedForTests?.let { true } ?: (power?.isInteractive ?: false),
            locked = lockedForTests ?: (keyguard?.isKeyguardLocked ?: true),
            state = MonitorMode.state,
            connectedOnce = MonitorMode.connectedOnce,
            hearing = MonitorMode.hearing,
            alarm = MonitorMode.alarm || MonitorMode.alarmSounding || MonitorMode.testAlarmSounding,
            inCall = MonitorMode.inCall,
            stopping = stopping,
            nowMs = now,
            lastShownMs = lastShownMs,
        ) ?: return
        lastShownMs = now
        DiagnosticLog.add("App", "app left while monitoring runs, hint: $hint")
        val test = if (debuggable) forTests else null
        if (test != null) {
            test(hint)
            return
        }
        // A text toast: Android shows it also while the app goes to the background (custom views
        // only from the foreground), with the app's icon beside it, in at most two lines.
        Toast.makeText(context.applicationContext, text(hint), Toast.LENGTH_SHORT).show()
    }

    private fun text(hint: LeaveHint): Int = when (hint) {
        LeaveHint.SOUND_PLAYS -> R.string.leave_sound_plays
        LeaveHint.MUTED -> R.string.leave_muted
        LeaveHint.VOLUME_ZERO -> R.string.leave_volume_zero
        LeaveHint.MONITORING_CONTINUES -> R.string.leave_monitoring_continues
    }
}
