package io.github.sanieldous.napreceiver.core.watchdog

/**
 * State machine of spec section 5.6, free of Android dependencies (O14).
 *
 * The caller feeds events together with a monotonic timestamp in milliseconds and executes the
 * returned effects. Timeouts are evaluated on [WatchdogEvent.Tick] only, so the caller must tick
 * regularly (about once per second) while the state is not [WatchdogState.OFF].
 *
 * Design rules that follow from the purpose of the app:
 * - A mode switch never resets a running grace period or alarm.
 * - As long as the stream never worked since the start, a failure is a failed setup, not an
 *   outage: monitoring ends without an alarm and the user is told clearly that it did not start.
 *   Problems retrying cannot fix (wrong password, no audio track, missing permission) end it at
 *   once, everything else after the grace period.
 * - The stream worked once decoded audio arrived, whatever the format. Before that, data on the
 *   connection is only the camera answering (the RTSP exchange, or a picture without sound), so
 *   the first connection of a run never counts from data alone (issue #102). A run resumed after
 *   the death of the process (F41) had a working stream already; it recovers like any outage.
 * - Once the stream worked, every failure is an outage that leads to the alarm.
 * - After an outage the stream only counts as connected again when it stayed healthy for the
 *   stabilisation time. A single packet now and then cannot keep postponing the alarm.
 *
 * Not thread-safe. Call from a single thread.
 */
public class Watchdog(private val config: WatchdogConfig = WatchdogConfig()) {

    public var snapshot: WatchdogSnapshot = WatchdogSnapshot()
        private set

    private var everConnected = false

    /** Data arrived since the start, but no sound yet: the camera answers (F22a). */
    private var dataBeforeFirstConnection = false
    private var continuousAudio = false
    private var lastDataAtMs = 0L
    private var lastAudioAtMs = 0L
    private var connectingSinceMs = 0L
    private var interruptedSinceMs = 0L
    private var acknowledgedAtMs = 0L
    private var recoverySinceMs: Long? = null
    private var lastRecoverySignalMs = 0L

    private val detectionMs = config.detectionTime.inWholeMilliseconds
    private val graceMs = config.gracePeriod.inWholeMilliseconds
    private val repeatMs = config.alarmRepeat.inWholeMilliseconds
    private val stabilisationMs = config.stabilisationTime.inWholeMilliseconds
    private val maxHealthyGapMs = config.maxHealthyGap.inWholeMilliseconds

    public fun handle(event: WatchdogEvent, nowMs: Long): List<WatchdogEffect> {
        val effects = mutableListOf<WatchdogEffect>()
        when (event) {
            WatchdogEvent.Start -> if (snapshot.state == WatchdogState.OFF) start(nowMs)
            is WatchdogEvent.Resume -> if (snapshot.state == WatchdogState.OFF) resume(event, nowMs, effects)
            WatchdogEvent.Stop -> stop(nowMs, effects)
            else -> if (snapshot.state != WatchdogState.OFF) handleWhileMonitoring(event, nowMs, effects)
        }
        return effects
    }

    private fun start(nowMs: Long) {
        everConnected = false
        dataBeforeFirstConnection = false
        continuousAudio = false
        recoverySinceMs = null
        connectingSinceMs = nowMs
        snapshot = WatchdogSnapshot(state = WatchdogState.CONNECTING, lastTransitionAtMs = nowMs)
    }

    /**
     * F41: the time without monitoring counts like an outage that was detected the usual
     * detection time after the moment of death. If that outage is already longer than the grace
     * period, the alarm of the interruption starts at once and needs acknowledging
     * ([WatchdogSnapshot.resumeAlarm]); otherwise an ordinary alarm comes when the grace period
     * ends, unless the stream is back by then.
     *
     * An outage that was going on when the process died keeps its clock: its grace period is not
     * extended, and an alarm that was due is due at once. Such an alarm is an ordinary one, with
     * the cause of that outage. The alarm of the interruption comes for a gap that was too long by
     * itself, for an interruption whose own outage is still going on (an earlier death with no
     * stream since), and for one whose alarm nobody acknowledged before this death.
     */
    private fun resume(event: WatchdogEvent.Resume, nowMs: Long, effects: MutableList<WatchdogEffect>) {
        start(nowMs)
        everConnected = true
        val death = minOf(event.outageSinceMs, nowMs)
        val gapDetectedMs = death + detectionMs
        val earlier = event.earlier
        interruptedSinceMs = minOf(earlier?.interruptedSinceMs ?: gapDetectedMs, gapDetectedMs)
        snapshot = snapshot.copy(
            state = WatchdogState.INTERRUPTED,
            cause = earlier?.cause ?: OutageCause.MONITORING_INTERRUPTED,
            outageSinceMs = minOf(earlier?.outageSinceMs ?: death, death),
            interruptedSinceMs = interruptedSinceMs,
        )
        val interruptionDue = event.interruptionAlarm || earlier?.cause == OutageCause.MONITORING_INTERRUPTED
        if (nowMs - interruptedSinceMs >= graceMs || event.interruptionAlarm) {
            transition(WatchdogState.ALARM, nowMs)
            if (nowMs - gapDetectedMs >= graceMs || interruptionDue) {
                snapshot = snapshot.copy(resumeAlarm = true, cause = OutageCause.MONITORING_INTERRUPTED)
            } else {
                presentCause()
            }
            startAlarm(effects)
        }
    }

    /**
     * F41: the interruption of monitoring is a cause for the time it lasted. Once the alarm of a
     * later outage is due or the user has acknowledged, what is said is what happens now.
     */
    private fun presentCause() {
        if (snapshot.cause == OutageCause.MONITORING_INTERRUPTED) {
            snapshot = snapshot.copy(cause = OutageCause.CONNECT_TIMEOUT)
        }
    }

    private fun stop(nowMs: Long, effects: MutableList<WatchdogEffect>) {
        if (snapshot.state == WatchdogState.OFF) return
        if (snapshot.alarmSounding) effects += WatchdogEffect.StopAlarmSound
        snapshot = WatchdogSnapshot(lastTransitionAtMs = nowMs)
    }

    private fun handleWhileMonitoring(
        event: WatchdogEvent,
        nowMs: Long,
        effects: MutableList<WatchdogEffect>,
    ) {
        when (event) {
            WatchdogEvent.DataReceived -> {
                lastDataAtMs = nowMs
                if (everConnected) {
                    if (!continuousAudio) healthy(nowMs, effects)
                } else {
                    // F22a: the camera answers, but that is no sound yet (issue #102). If it answers
                    // only after the attempt timed out, the failed start says so too.
                    dataBeforeFirstConnection = true
                    if (snapshot.cause == OutageCause.CONNECT_TIMEOUT) {
                        snapshot = snapshot.copy(cause = OutageCause.NO_AUDIO)
                    }
                }
            }
            WatchdogEvent.AudioDecoded -> {
                lastDataAtMs = nowMs
                lastAudioAtMs = nowMs
                healthy(nowMs, effects)
            }
            is WatchdogEvent.AudioFormatDetected -> {
                if (event.continuous && !continuousAudio) lastAudioAtMs = nowMs
                continuousAudio = event.continuous
            }
            WatchdogEvent.PlayerError -> broken(OutageCause.PLAYER_ERROR, nowMs)
            WatchdogEvent.NetworkLost -> broken(OutageCause.NETWORK_LOST, nowMs)
            WatchdogEvent.KeepaliveTimeout -> broken(OutageCause.KEEPALIVE_TIMEOUT, nowMs)
            is WatchdogEvent.StreamRejected ->
                if (everConnected) {
                    broken(event.reason.cause, nowMs)
                } else {
                    effects += WatchdogEffect.ReportStartFailure(event.reason.cause)
                    stop(nowMs, effects)
                }
            WatchdogEvent.ModeSwitchStarted ->
                if (snapshot.state == WatchdogState.CONNECTED) {
                    connectingSinceMs = nowMs
                    transition(WatchdogState.CONNECTING, nowMs)
                }
            WatchdogEvent.AlarmAcknowledged -> {
                if (snapshot.alarmSounding) {
                    effects += WatchdogEffect.StopAlarmSound
                    snapshot = snapshot.copy(alarmSounding = false)
                }
                snapshot = snapshot.copy(resumeAlarm = false)
                presentCause()
                acknowledgedAtMs = nowMs
            }
            WatchdogEvent.Tick -> tick(nowMs, effects)
            WatchdogEvent.Start, WatchdogEvent.Stop, is WatchdogEvent.Resume -> Unit
        }
    }

    private fun tick(nowMs: Long, effects: MutableList<WatchdogEffect>) {
        when (snapshot.state) {
            WatchdogState.CONNECTING ->
                if (nowMs - connectingSinceMs >= detectionMs) {
                    // F22a: a camera that answered but never sent sound is told as such.
                    val answered = !everConnected && dataBeforeFirstConnection
                    broken(if (answered) OutageCause.NO_AUDIO else OutageCause.CONNECT_TIMEOUT, nowMs)
                }
            WatchdogState.CONNECTED ->
                if (nowMs - lastDataAtMs >= detectionMs) {
                    broken(OutageCause.NO_DATA, nowMs)
                } else if (continuousAudio && nowMs - lastAudioAtMs >= detectionMs) {
                    broken(OutageCause.NO_AUDIO, nowMs)
                }
            WatchdogState.INTERRUPTED ->
                if (nowMs - interruptedSinceMs >= graceMs && !isRecovering(nowMs)) {
                    if (everConnected) {
                        transition(WatchdogState.ALARM, nowMs)
                        // F41: the gap alone was too short for the alarm; this one is about now.
                        presentCause()
                        startAlarm(effects)
                    } else {
                        effects += WatchdogEffect.ReportStartFailure(checkNotNull(snapshot.cause))
                        stop(nowMs, effects)
                    }
                }
            WatchdogState.ALARM ->
                if (!snapshot.alarmSounding && nowMs - acknowledgedAtMs >= repeatMs) startAlarm(effects)
            WatchdogState.OFF -> Unit
        }
    }

    private fun startAlarm(effects: MutableList<WatchdogEffect>) {
        if (snapshot.alarmSounding) return
        snapshot = snapshot.copy(alarmSounding = true)
        effects += WatchdogEffect.StartAlarm(
            cause = checkNotNull(snapshot.cause),
            outageSinceMs = checkNotNull(snapshot.outageSinceMs),
        )
    }

    /** A sign of life that satisfies the current format arrived. */
    private fun healthy(nowMs: Long, effects: MutableList<WatchdogEffect>) {
        val previous = snapshot
        if (previous.state == WatchdogState.CONNECTED) return
        var backSinceMs = nowMs
        if (previous.state != WatchdogState.CONNECTING) {
            // Recovering from an outage: the stream has to stay healthy for a while first.
            val since = recoverySinceMs?.takeIf { nowMs - lastRecoverySignalMs <= maxHealthyGapMs } ?: nowMs
            recoverySinceMs = since
            lastRecoverySignalMs = nowMs
            if (nowMs - since < stabilisationMs) return
            backSinceMs = since
        }
        recoverySinceMs = null
        everConnected = true
        if (previous.state == WatchdogState.ALARM) {
            // F41: a stream that is back does not undo the time nobody listened. The alarm of the
            // interruption sounds until it is acknowledged, also through later outages, and the
            // service tells the gap itself when the stream is back.
            if (previous.alarmSounding && config.silenceAlarmOnReconnect && !previous.resumeAlarm) {
                effects += WatchdogEffect.StopAlarmSound
                snapshot = snapshot.copy(alarmSounding = false)
            }
            if (previous.cause != OutageCause.MONITORING_INTERRUPTED) {
                effects += WatchdogEffect.ShowOutageNotice(backSinceMs - checkNotNull(previous.outageSinceMs))
            }
        }
        // A fresh connection gets a full detection window for audio, whatever arrived first.
        lastAudioAtMs = nowMs
        snapshot = snapshot.copy(
            state = WatchdogState.CONNECTED,
            cause = null,
            outageSinceMs = null,
            interruptedSinceMs = null,
            lastTransitionAtMs = nowMs,
        )
    }

    /** Healthy signals keep arriving after an outage, but the stabilisation time is not over. */
    private fun isRecovering(nowMs: Long): Boolean =
        recoverySinceMs != null && nowMs - lastRecoverySignalMs <= maxHealthyGapMs

    private fun broken(cause: OutageCause, nowMs: Long) {
        when (snapshot.state) {
            WatchdogState.CONNECTING -> {
                // The outage began when the attempt began, not when we gave up on it.
                interruptedSinceMs = connectingSinceMs
                snapshot = snapshot.copy(
                    state = WatchdogState.INTERRUPTED,
                    cause = cause,
                    outageSinceMs = connectingSinceMs,
                    interruptedSinceMs = connectingSinceMs,
                    lastTransitionAtMs = nowMs,
                )
            }
            WatchdogState.CONNECTED -> {
                interruptedSinceMs = nowMs
                recoverySinceMs = null
                val lastHealthy = if (continuousAudio) lastAudioAtMs else lastDataAtMs
                snapshot = snapshot.copy(
                    state = WatchdogState.INTERRUPTED,
                    cause = cause,
                    outageSinceMs = lastHealthy,
                    interruptedSinceMs = nowMs,
                    lastTransitionAtMs = nowMs,
                )
            }
            WatchdogState.INTERRUPTED, WatchdogState.ALARM -> {
                // Keep the clock running; only replace a generic cause by a more telling one. The
                // interruption of monitoring (F41) gives way to any cause of now.
                val current = snapshot.cause
                if (current == OutageCause.MONITORING_INTERRUPTED || (cause.isSpecific && current?.isSpecific != true)) {
                    snapshot = snapshot.copy(cause = cause)
                }
            }
            WatchdogState.OFF -> Unit
        }
    }

    private fun transition(state: WatchdogState, nowMs: Long) {
        snapshot = snapshot.copy(state = state, lastTransitionAtMs = nowMs)
    }

    private val OutageCause.isSpecific: Boolean
        get() = when (this) {
            OutageCause.NETWORK_LOST,
            OutageCause.AUTHENTICATION_FAILED,
            OutageCause.NO_AUDIO_TRACK,
            OutageCause.LOCAL_NETWORK_PERMISSION_MISSING -> true
            else -> false
        }
}
