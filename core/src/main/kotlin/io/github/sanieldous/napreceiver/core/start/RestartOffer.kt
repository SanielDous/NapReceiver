package io.github.sanieldous.napreceiver.core.start

import io.github.sanieldous.napreceiver.core.settings.AppSettings

/**
 * Section 14.3: after a restart of the phone the app may not start monitoring by itself. It can
 * only offer the start in a notification, and a tap on it goes the way of the start button.
 */
public object RestartOffer {

    /**
     * Whether the notification is due once the phone has started again. [wasMonitoring] says that
     * monitoring was switched on and nobody switched it off before the phone went down.
     */
    public fun dueAfterBoot(wasMonitoring: Boolean, settings: AppSettings, cameraStored: Boolean): Boolean =
        wasMonitoring && settings.startAfterBoot && cameraStored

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
