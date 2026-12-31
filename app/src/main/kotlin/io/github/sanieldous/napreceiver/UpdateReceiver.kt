package io.github.sanieldous.napreceiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import io.github.sanieldous.napreceiver.core.resume.ResumePolicy
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.data.MonitoringMarker
import io.github.sanieldous.napreceiver.playback.DiagnosticLog
import io.github.sanieldous.napreceiver.playback.Interruption
import io.github.sanieldous.napreceiver.playback.MonitorMode
import io.github.sanieldous.napreceiver.playback.MonitorService
import io.github.sanieldous.napreceiver.playback.NotificationChannels
import io.github.sanieldous.napreceiver.playback.RestartingNotice

/**
 * Issue #98 (decision of 12.12.2026): Android ends the app like a forced stop to replace it by an
 * update, and starts nothing again by itself; an update from a store can come at night. Android
 * then tells the new version, and if monitoring was running in this start of the phone and nobody
 * stopped it, this starts the service, which resumes it as after the death of the process (F41)
 * and says afterwards for how long it was interrupted.
 *
 * Android lets an app start a foreground service from this broadcast, although the app is in the
 * background (the documented exemption for `ACTION_MY_PACKAGE_REPLACED`); the restriction of
 * Android 15 for media playback names `BOOT_COMPLETED` only. Where a phone refuses all the same,
 * the notice that monitoring ended rings like an alarm clock, as when Android does not let a
 * restarted service go in front (F41).
 */
class UpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        resumeIfRunning(context)
    }

    companion object {
        private const val LOG_TAG = "Update"

        /** Tests let the start of the service be refused, as a phone may do. Debug builds only. */
        @Volatile
        @VisibleForTesting
        var refuseStartForTests: Boolean = false

        /** Resumes monitoring that was running when the app was replaced. Reads only what is stored. */
        fun resumeIfRunning(context: Context) {
            // The channels of this version, with the alarm apart from the notices (issue #93).
            NotificationChannels.ensure(context)
            // Issue #316: a restart the old version announced does not come; the new version
            // resumes below, or says that monitoring ended. Before a notice that may ring, unlike
            // in [MonitorService] after a death, which is harmless here: Android took the app's
            // notifications away with the old version, the summary too, so nothing is left to take
            // over. Did one stand after all, the notice would bring a new summary: one post more.
            RestartingNotice.cancel(context)
            // A new process of the new version: nothing runs, unless a start came first.
            if (MonitorMode.state != WatchdogState.OFF) return
            val marker = MonitoringMarker(context)
            val running = runCatching {
                !marker.endedAcknowledged &&
                    ResumePolicy.endedUnexpectedly(marker.record(), marker.bootCount(), SystemClock.elapsedRealtime())
            }.getOrElse {
                DiagnosticLog.add(LOG_TAG, "stored state not read: ${it.javaClass.simpleName}")
                false
            }
            DiagnosticLog.add(LOG_TAG, "app updated, monitoring was running=$running")
            if (!running) return
            val started = runCatching {
                val debuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
                if (debuggable && refuseStartForTests) throw IllegalStateException("refused for tests")
                context.startForegroundService(MonitorService.resumeAfterUpdateIntent(context))
            }
            started.exceptionOrNull()?.let {
                // The class alone, as everywhere in the log.
                DiagnosticLog.add(LOG_TAG, "not allowed to start monitoring again: ${it.javaClass.simpleName}")
                // A run silent for longer than an update takes had ended before it.
                val late = runCatching { ResumePolicy.endedBeforeUpdate(marker.record(), SystemClock.elapsedRealtime()) }
                    .getOrDefault(false)
                Interruption.notifyEnded(
                    context,
                    Interruption.Ended.NOT_RESUMED,
                    afterError = false,
                    ringing = true,
                    afterUpdate = true,
                    endedBeforeUpdate = late,
                )
            }
        }
    }
}
