package io.github.sanieldous.napreceiver

/**
 * The release build has no fault of the counter-proof (see the debug build's Faults.kt): every
 * switch is a constant false, there is no way to turn one on, and no fault name is in the APK
 * (checked by e2e/big-run/check-no-faults.sh).
 */
internal object Faults {
    const val alarmSilent: Boolean = false
    const val noReconnect: Boolean = false
    const val noAudioWatchdog: Boolean = false
    const val noWakeLock: Boolean = false
    const val noGracePeriod: Boolean = false
    const val notSticky: Boolean = false
    const val lagReconnectRestarts: Boolean = false
    const val summaryPostedAgain: Boolean = false
    const val quietByUpdate: Boolean = false
    const val noHeldSound: Boolean = false
    const val libraryStuckDetector: Boolean = false
    const val alarmNoticeLost: Boolean = false
    const val alarmGuardOff: Boolean = false
    const val connectNotReported: Boolean = false
    const val restartingNoticeFirst: Boolean = false
    const val endedAlarmSameId: Boolean = false
    const val alarmRewriteLost: Boolean = false
    const val alarmScreenClosesAtOnce: Boolean = false
    const val hotspotLossNotTold: Boolean = false
    const val hotspotNotSearched: Boolean = false
    const val notFoundAgainInHotspot: Boolean = false
}
