package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.resume.ResumePolicy
import io.github.sanieldous.napreceiver.core.resume.RunRecord
import io.github.sanieldous.napreceiver.core.settings.AppSettings

/**
 * Section 14.3: after a restart of the phone the app may not start monitoring by itself. It can
 * only offer the start in a notification, and a tap on it goes the way of the start button.
 */
public object RestartOffer {

    /**
     * Whether the notification is due once Android says the phone has started. [record] is the
     * stored run: [RunRecord.running] says that monitoring was switched on and nobody switched it
     * off before the phone went down.
     *
     * Since Android 15 an app that leaves the stopped state (after "Force stop") gets the same
     * broadcast, although the phone did not restart. A run of this start of the phone is therefore
     * no reason for the notification (F41: the count of the starts, else the clock since the start);
     * see [phoneRestarted]. A flag without run data counts as a run of an earlier start.
     */
    public fun dueAfterBoot(
        record: RunRecord,
        currentBootCount: Int?,
        nowMs: Long,
        settings: AppSettings,
        cameraStored: Boolean,
    ): Boolean =
        record.running && phoneRestarted(record, currentBootCount, nowMs) && settings.startAfterBoot && cameraStored

    /** Whether the phone has started since the stored run, rather than the app only leaving the stopped state. */
    public fun phoneRestarted(record: RunRecord, currentBootCount: Int?, nowMs: Long): Boolean =
        !ResumePolicy.sameBoot(record, currentBootCount, nowMs)

    /** What a tap on the notification leads to. */
    public enum class Tap {
        /** Monitoring starts, through the checks before a start. */
        START,

        /** The app opens and shows what is: monitoring already runs, or there is no camera to start. */
        OPEN_ONLY,
    }

    /** [cameraReady]: a camera is stored and the start button would be offered for it. */
    public fun onTap(monitoring: Boolean, cameraReady: Boolean): Tap =
        if (!monitoring && cameraReady) Tap.START else Tap.OPEN_ONLY
}
