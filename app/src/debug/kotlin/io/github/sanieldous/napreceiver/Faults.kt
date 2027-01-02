package io.github.sanieldous.napreceiver

/**
 * The counter-proof of the big run (e2e/big-run/README.md): a debug build that is broken on purpose,
 * so that the run can show that its tests notice. `-PcounterProof=<fault>` sets [BuildConfig.FAULT];
 * every other build has none, and each switch below is false.
 *
 * Only debug builds have this file. The release build has its own [Faults] with the same switches
 * as constants that are always false, and no [BuildConfig.FAULT]; e2e/big-run/check-no-faults.sh
 * proves that no fault name reaches a release APK. A new fault needs a line here, the same constant
 * in src/release, its use in the app and a line in e2e/big-run/faults.txt.
 */
internal object Faults {
    private val fault: String = BuildConfig.FAULT

    /** The alarm says it sounds, but its tone never starts to play. */
    val alarmSilent: Boolean = fault == "counterproof:alarm-silent"

    /** After an outage no reconnect attempt is planned. */
    val noReconnect: Boolean = fault == "counterproof:no-reconnect"

    /** The watchdog is told every second that sound arrived, whether it did or not. */
    val noAudioWatchdog: Boolean = fault == "counterproof:no-audio-watchdog"

    /** Monitoring runs without its partial wake lock. */
    val noWakeLock: Boolean = fault == "counterproof:no-wake-lock"

    /** The grace period is zero: every outage that is seen is an alarm at once. */
    val noGracePeriod: Boolean = fault == "counterproof:no-grace-period"

    /** The service does not ask Android to restart it after the process died (no START_STICKY). */
    val notSticky: Boolean = fault == "counterproof:not-sticky"

    /** A reconnect for the sound's lag is told to the watchdog as a stop and a new start, not as a renewal. */
    val lagReconnectRestarts: Boolean = fault == "counterproof:lag-reconnect-restarts"

    /** The summary of the notices left by a process that died is not taken over but posted again. */
    val summaryPostedAgain: Boolean = fault == "counterproof:summary-posted-again"

    /** The acknowledgement posts the quiet notice over the ringing one, an update Android may drop. */
    val quietByUpdate: Boolean = fault == "counterproof:quiet-by-update"

    /** Sound the player holds and does not play, or a playback thread that stands still, is not told to the watchdog. */
    val noHeldSound: Boolean = fault == "counterproof:no-held-sound"

    /** Media3's own judgement of a stuck player is left on. */
    val libraryStuckDetector: Boolean = fault == "counterproof:library-stuck-detector"

    /** After a restart under an alarm the alarm sounds, but its notification is never posted, nor looked for. */
    val alarmNoticeLost: Boolean = fault == "counterproof:alarm-notice-lost"

    /** Nobody looks whether the notification of an alarm stands, and none that is missing comes back. */
    val alarmGuardOff: Boolean = fault == "counterproof:alarm-guard-off"

    /** A connect to the camera is not told to the watch for a wedged playback. */
    val connectNotReported: Boolean = fault == "counterproof:connect-not-reported"

    /** After a restart the notice "monitoring is restarting" (10) goes before the service has decided and said so. */
    val restartingNoticeFirst: Boolean = fault == "counterproof:restarting-notice-first"

    /** The alarm that says monitoring ended is posted under the id of monitoring's alarm, over one a dead process left. */
    val endedAlarmSameId: Boolean = fault == "counterproof:ended-alarm-same-id"

    /** A rewrite of the alarm notification that Android lost is not noticed, and never written again. */
    val alarmRewriteLost: Boolean = fault == "counterproof:alarm-rewrite-lost"

    /** The alarm screen does not wait for its first draw before it looks whether the alarm is over. */
    val alarmScreenClosesAtOnce: Boolean = fault == "counterproof:alarm-screen-closes-at-once"

    /** That the phone's own hotspot went is not told as the loss of the way to the camera. */
    val hotspotLossNotTold: Boolean = fault == "counterproof:hotspot-loss-not-told"

    /** The search and the questions for the streams leave the phone's own hotspot out. */
    val hotspotNotSearched: Boolean = fault == "counterproof:hotspot-not-searched"

    /** A camera whose address changed is looked for in the home network only, not in the phone's own hotspot. */
    val notFoundAgainInHotspot: Boolean = fault == "counterproof:not-found-again-in-hotspot"
}
