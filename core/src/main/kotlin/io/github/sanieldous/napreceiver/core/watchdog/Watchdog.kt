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
 * - Coming back needs sound as well (decision of 12.12.2026): after an outage the stream only
 *   counts as connected again when decoded audio arrived and the stream then stayed healthy for
 *   the stabilisation time. For a format that is not sent continuously, data may carry such a
 *   return on once sound began it, as data keeps a standing connection alive (F19a); it never
 *   begins one. A single packet now and then cannot keep postponing the alarm. A change of mode
 *   completes with the first decoded audio of the new session, also for such a format.
 * - Connected means heard (issue #179): nothing connects a stream, completes a change of mode or
 *   brings it back until the player began to play in the attempt; before that, data carries no
 *   return on either. Once it played, everything counts as before. Its sound may arrive before it
 *   plays (the player buffers): the stream connects when it begins to play.
 * - A stuck player is an outage for every format (issue #312, decision of 23.12.2026): while
 *   connected, a player that holds sound and gives none to the speaker for the detection time
 *   ([WatchdogEvent.PlayerHeld]) is "no sound", also where data alone keeps the connection (F19a).
 *   The hold is judged by the camera's sound packets that keep arriving ([HeldSound]), not by the
 *   player's renderer: a camera that sends no sound in a quiet room gives the player none to hold.
 *
 * Not thread-safe. Call from a single thread.
 */
public class Watchdog(private val config: WatchdogConfig = WatchdogConfig()) {

    public var snapshot: WatchdogSnapshot = WatchdogSnapshot()
        private set

    private var everConnected = false

    /** Data arrived since the start, but no sound yet: the camera answers (F22a). */
    private var dataBeforeFirstConnection = false

    /**
     * When the camera first answered in the current attempt, after the stream was last connected:
     * the first data of the attempt, or of the new session of a change of mode. Null if it has not.
     * Forgotten with every new attempt and every failure, so that only an answer of now counts.
     */
    private var answeredAtMs: Long? = null

    /** When the current attempt began ([WatchdogEvent.AttemptStarted]). */
    private var attemptSinceMs = 0L

    /** The cause "the camera sends no sound" was set by [tellSilentCamera], not by a failure. */
    private var toldSilent = false
    private var continuousAudio = false

    /**
     * F19 data flow: when data of the session last arrived from the network ([WatchdogEvent.DataReceived]).
     * The only clock of the outage "no data" (decision of 23.12.2026, issue #301); decoded sound never
     * sets it, so that the sound the player still holds after the link stopped does not postpone it.
     */
    private var lastDataAtMs = 0L

    /**
     * F19 audio progress: when decoded sound last reached the tap before the speaker. The clock of
     * the outage "no sound" for a format sent continuously ("data arrives, but no sound"), and of
     * every return; never of "no data".
     */
    private var lastAudioAtMs = 0L

    /**
     * Data of the current attempt, change of mode or renewal was counted. Until then [lastDataAtMs]
     * belongs to an earlier session; see [connected].
     */
    private var dataInAttempt = false

    /**
     * Review of PR #302: in how many ticks data arrived since the connection broke (at most 2 are
     * told apart). Until the first, the sound that keeps coming is what the player still holds of
     * the broken connection, and it brings nothing back; after one, a return needs data within the
     * longest healthy gap, after two within the detection time ([healthy]).
     */
    private var dataTicksSinceBreak = 2
    private var connectingSinceMs = 0L
    private var interruptedSinceMs = 0L
    private var acknowledgedAtMs = 0L
    private var recoverySinceMs: Long? = null
    private var lastRecoverySignalMs = 0L

    /**
     * Round 4 of the review of PR #302: when the last return after an outage completed, and the
     * clock of that outage (when it was seen, when it began). A return that breaks again by "no
     * data" within the detection time was none: the outage goes on with its clock ([broken]).
     */
    private var returnedAtMs: Long? = null
    private var returnedFromInterruptedSinceMs = 0L
    private var returnedFromOutageSinceMs: Long? = null

    /**
     * Issue #179: the player began to play in the current attempt (since [WatchdogEvent.AttemptStarted],
     * a change of mode or a renewal). Not forgotten with a failure: a session that goes on playing
     * reports no new beginning, and the next attempt forgets it anyway.
     */
    private var playedInAttempt = false

    /** Issue #179: when decoded sound of the current attempt first arrived, played or not; a failure forgets it. */
    private var soundInAttemptAtMs: Long? = null

    /** Issue #179: the cause that "playback does not start" replaced, given back when the player begins. */
    private var causeBeforeNotPlaying: OutageCause? = null

    /** Issue #312: since when the player holds sound it does not play ([WatchdogEvent.PlayerHeld]); null while it does not. */
    private var heldSinceMs: Long? = null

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
        answeredAtMs = null
        attemptSinceMs = nowMs
        toldSilent = false
        continuousAudio = false
        recoverySinceMs = null
        heldSinceMs = null
        newAttempt()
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
            connectedOnce = true,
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
                dataInAttempt = true
                if (dataTicksSinceBreak < 2) dataTicksSinceBreak++
                if (answeredAtMs == null) answeredAtMs = nowMs
                if (everConnected) {
                    // F19a: data keeps such a format alive; after an outage it only carries on a
                    // return that sound began (see healthy).
                    if (!continuousAudio) healthy(nowMs, effects, sound = false)
                } else {
                    // F22a: the camera answers, but that is no sound yet (issue #102). If it answers
                    // only after the attempt timed out, the failed start says so too.
                    dataBeforeFirstConnection = true
                    if (snapshot.cause == OutageCause.CONNECT_TIMEOUT) {
                        snapshot = snapshot.copy(cause = startCause(nowMs))
                    }
                }
            }
            WatchdogEvent.AudioDecoded -> {
                // Decision of 23.12.2026 (issue #301): sound the player still holds is no data from
                // the network. The data clock runs from the last packet that arrived, so that the
                // outage is not postponed by the length of the player's buffer.
                lastAudioAtMs = nowMs
                if (soundInAttemptAtMs == null) soundInAttemptAtMs = nowMs
                healthy(nowMs, effects, sound = true)
            }
            WatchdogEvent.PlaybackStarted -> {
                playedInAttempt = true
                // What it said is no longer true: the cause it replaced, as before issue #179.
                if (snapshot.cause == OutageCause.PLAYBACK_NOT_STARTED) {
                    snapshot = snapshot.copy(cause = causeBeforeNotPlaying ?: OutageCause.NO_AUDIO)
                }
                causeBeforeNotPlaying = null
                // The sound that came while the player buffered is heard from now on. A return is
                // not completed here but by its next sound (review of PR 181): a return whose
                // sound lapses meanwhile ends as it would have without the beginning.
                if ((snapshot.state == WatchdogState.CONNECTING || starting()) && soundInAttemptAtMs != null) connected(nowMs, nowMs, effects)
            }
            is WatchdogEvent.AudioFormatDetected -> {
                if (event.continuous && !continuousAudio) lastAudioAtMs = nowMs
                continuousAudio = event.continuous
            }
            is WatchdogEvent.PlayerHeld -> heldSinceMs = event.sinceMs
            WatchdogEvent.PlayerError -> failed(OutageCause.PLAYER_ERROR, nowMs)
            WatchdogEvent.NetworkLost -> failed(OutageCause.NETWORK_LOST, nowMs)
            WatchdogEvent.VpnBlocksHomeNetwork -> failed(OutageCause.VPN_BLOCKS_HOME_NETWORK, nowMs)
            WatchdogEvent.VpnWithoutNameServer -> failed(OutageCause.VPN_WITHOUT_NAME_SERVER, nowMs)
            WatchdogEvent.KeepaliveTimeout -> failed(OutageCause.KEEPALIVE_TIMEOUT, nowMs)
            WatchdogEvent.AttemptStarted -> {
                // F22a (interpretation): the attempt of a start that the camera answered without
                // sound is over; now it is said.
                if (starting() && snapshot.cause == null && dataBeforeFirstConnection) {
                    snapshot = snapshot.copy(cause = silentCause(nowMs))
                }
                answeredAtMs = null
                newAttempt()
                attemptSinceMs = nowMs
            }
            WatchdogEvent.AttemptUnanswered -> {
                answeredAtMs = null
                // The attempt whose sound did not play is over, and the camera does not answer.
                if (snapshot.cause == OutageCause.PLAYBACK_NOT_STARTED) {
                    snapshot = snapshot.copy(cause = OutageCause.CONNECT_TIMEOUT)
                }
                causeBeforeNotPlaying = null
                // Review of PR 110: an attempt that is cut short by the connect timeout is as much
                // an attempt without answer as one that lasts the detection time.
                if (toldSilent) noAnswer()
            }
            is WatchdogEvent.StreamRejected ->
                if (everConnected) {
                    failed(event.reason.cause, nowMs)
                } else {
                    effects += WatchdogEffect.ReportStartFailure(event.reason.cause)
                    stop(nowMs, effects)
                }
            WatchdogEvent.ModeSwitchStarted ->
                if (snapshot.state == WatchdogState.CONNECTED) {
                    connectingSinceMs = nowMs
                    answeredAtMs = null
                    newAttempt()
                    transition(WatchdogState.CONNECTING, nowMs)
                }
            WatchdogEvent.RenewalStarted ->
                if (snapshot.state == WatchdogState.CONNECTED) {
                    // The same signs of life the working connection was judged by.
                    val lastHealthy = if (continuousAudio) minOf(lastDataAtMs, lastAudioAtMs) else lastDataAtMs
                    connectingSinceMs = minOf(nowMs, lastHealthy)
                    answeredAtMs = null
                    newAttempt()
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
                    // F22a, F22c: a camera that answered but never sent sound is told as such, at
                    // the start and in the new session of a change of mode alike.
                    val answered = if (everConnected) answeredAtMs != null else dataBeforeFirstConnection
                    if (!answered) {
                        broken(OutageCause.CONNECT_TIMEOUT, nowMs)
                    } else if (everConnected) {
                        broken(silentCause(nowMs), nowMs)
                    } else {
                        brokenAtStart(startCause(nowMs), nowMs)
                    }
                }
            WatchdogState.CONNECTED ->
                if (nowMs - lastDataAtMs >= detectionMs) {
                    broken(OutageCause.NO_DATA, nowMs)
                } else if (continuousAudio && nowMs - lastAudioAtMs >= detectionMs) {
                    broken(OutageCause.NO_AUDIO, nowMs)
                } else {
                    // Issue #312: a player that holds sound and plays none, for every format.
                    val stuckFrom = heldSinceMs?.let { maxOf(it, lastAudioAtMs) }
                    if (stuckFrom != null && nowMs - stuckFrom >= detectionMs) {
                        broken(OutageCause.NO_AUDIO, nowMs, lastHealthyMs = stuckFrom)
                    }
                }
            WatchdogState.INTERRUPTED -> {
                tellNotPlayingAtStart(nowMs)
                tellSilentCamera(nowMs)
                if (nowMs - interruptedSinceMs >= graceMs && !holdsAlarm(nowMs)) {
                    if (everConnected) {
                        transition(WatchdogState.ALARM, nowMs)
                        // F41: the gap alone was too short for the alarm; this one is about now.
                        presentCause()
                        startAlarm(effects)
                    } else {
                        effects += WatchdogEffect.ReportStartFailure(
                            snapshot.cause ?: if (dataBeforeFirstConnection) silentCause(nowMs) else OutageCause.CONNECT_TIMEOUT,
                        )
                        stop(nowMs, effects)
                    }
                }
            }
            WatchdogState.ALARM -> {
                tellSilentCamera(nowMs)
                if (!snapshot.alarmSounding && nowMs - acknowledgedAtMs >= repeatMs) startAlarm(effects)
            }
            WatchdogState.OFF -> Unit
        }
    }

    /**
     * Review finding D4: a camera that is back after an outage and answers, but sends no sound (a
     * picture alone, or nothing after the answers), stays an outage. Once it has answered for the
     * detection time without sound, the cause says so, in place of the one of the outage: what is
     * said is what happens now. A stream without an audio track keeps its own, more telling cause.
     * Before the first connection the start already says it at once (F22a).
     */
    private fun tellSilentCamera(nowMs: Long) {
        if (!everConnected) return
        val answered = answeredAtMs
        if (answered == null) {
            // Review of PR 110: the camera that answered before does not answer this attempt. Said
            // so once the attempt has had the detection time, instead of "sends no sound".
            // An attempt that the connect timeout ends sooner says so itself (AttemptUnanswered).
            if (toldSilent && nowMs - attemptSinceMs >= detectionMs) noAnswer()
            return
        }
        if (isRecovering(nowMs)) return
        if (nowMs - answered < detectionMs || nowMs - lastAudioAtMs < detectionMs) return
        val cause = snapshot.cause
        val silent = silentCause(nowMs)
        if (cause == silent || cause == OutageCause.NO_AUDIO_TRACK) return
        causeBeforeNotPlaying = null
        toldSilent = true
        snapshot = snapshot.copy(cause = silent)
    }

    /**
     * What a camera that answers without sound is told as: "no sound", or, if its sound arrived in
     * this attempt but the player never began to play it, that (issue #179).
     */
    private fun silentCause(nowMs: Long): OutageCause {
        val sound = soundInAttemptAtMs
        return if (sound != null && !playedInAttempt && nowMs - sound >= maxHealthyGapMs) {
            OutageCause.PLAYBACK_NOT_STARTED
        } else {
            OutageCause.NO_AUDIO
        }
    }

    /**
     * F22a (decided by the owner on 23.12.2026): what a start says while its
     * attempt still runs. "The camera sends no sound" only once the attempt is over
     * ([WatchdogEvent.AttemptStarted] of the next one, or the end of the start); until then nothing,
     * as in its first seconds: a camera may need longer than the detection time for its first
     * sound. "Playback does not start" (issue #179) is said as before.
     */
    private fun startCause(nowMs: Long): OutageCause? = silentCause(nowMs).takeUnless { it == OutageCause.NO_AUDIO }

    /** F22a: the run never connected and its grace period counts already. */
    private fun starting(): Boolean = !everConnected && snapshot.state == WatchdogState.INTERRUPTED

    /**
     * As [broken] from [WatchdogState.CONNECTING] at a start, but the cause may still be unknown
     * ([startCause]). The grace period counts from the start, as before.
     */
    private fun brokenAtStart(cause: OutageCause?, nowMs: Long) {
        interruptedSinceMs = connectingSinceMs
        snapshot = snapshot.copy(
            state = WatchdogState.INTERRUPTED,
            cause = cause,
            outageSinceMs = connectingSinceMs,
            interruptedSinceMs = connectingSinceMs,
            lastTransitionAtMs = nowMs,
        )
    }

    /**
     * Issue #179: a start that already failed for the detection time ("no connection", "no sound"),
     * whose sound has arrived for the longest healthy gap without the player playing it, says so.
     * The player that begins gives the cause back ([WatchdogEvent.PlaybackStarted]).
     */
    private fun tellNotPlayingAtStart(nowMs: Long) {
        val cause = snapshot.cause
        if (everConnected || (cause != null && cause != OutageCause.CONNECT_TIMEOUT && cause != OutageCause.NO_AUDIO)) return
        if (silentCause(nowMs) != OutageCause.PLAYBACK_NOT_STARTED) return
        causeBeforeNotPlaying = cause
        snapshot = snapshot.copy(cause = OutageCause.PLAYBACK_NOT_STARTED)
    }

    /**
     * Whether a return under way holds up the alarm (F22b). One that stayed healthy for the
     * stabilisation time and waits only for the player to begin holds it no longer (issue #179):
     * brief sound of attempts that never play could keep it going without end. Round 3 of the
     * review of PR #302: only a return that began before the grace period ran out holds it, so
     * that returns that begin and lapse again and again (data in clumps, held sound) cannot hold
     * it without end. Such a return completes within the stabilisation time of its beginning or
     * lapses the longest healthy gap after its last sign, so the alarm comes at most the
     * stabilisation time plus the longest healthy gap (3 + 2 s) after the grace period, plus a tick.
     */
    private fun holdsAlarm(nowMs: Long): Boolean {
        val since = recoverySinceMs ?: return false
        if (since >= interruptedSinceMs + graceMs) return false
        return isRecovering(nowMs) && (playedInAttempt || nowMs - since < stabilisationMs)
    }

    /** A new attempt, change of mode or renewal: nothing of it was heard or played yet (issue #179). */
    private fun newAttempt() {
        playedInAttempt = false
        soundInAttemptAtMs = null
        dataInAttempt = false
    }

    private val OutageCause?.isSilent: Boolean
        get() = this == OutageCause.NO_AUDIO || this == OutageCause.PLAYBACK_NOT_STARTED

    /** The camera that was told silent does not answer any more: "no connection" (D4). */
    private fun noAnswer() {
        toldSilent = false
        if (snapshot.cause.isSilent &&
            (snapshot.state == WatchdogState.INTERRUPTED || snapshot.state == WatchdogState.ALARM)
        ) {
            snapshot = snapshot.copy(cause = OutageCause.CONNECT_TIMEOUT)
        }
    }

    /**
     * A failure: the attempt is over, and with it its answer. "The camera sends no sound" said
     * about that attempt gives way to the cause of the failure; otherwise as [broken].
     */
    private fun failed(cause: OutageCause, nowMs: Long) {
        answeredAtMs = null
        // The sound of the attempt is over with it (issue #179); whether it played, see playedInAttempt.
        soundInAttemptAtMs = null
        // The attempt whose sound did not play is over: what happens now is the failure.
        if (snapshot.cause == OutageCause.PLAYBACK_NOT_STARTED) snapshot = snapshot.copy(cause = cause)
        causeBeforeNotPlaying = null
        if (toldSilent) {
            toldSilent = false
            if (snapshot.cause.isSilent &&
                (snapshot.state == WatchdogState.INTERRUPTED || snapshot.state == WatchdogState.ALARM)
            ) {
                snapshot = snapshot.copy(cause = cause)
            }
        }
        broken(cause, nowMs)
    }

    private fun startAlarm(effects: MutableList<WatchdogEffect>) {
        if (snapshot.alarmSounding) return
        snapshot = snapshot.copy(alarmSounding = true)
        // Every way into an outage sets both; the fallbacks keep a broken invariant from costing
        // the alarm itself.
        effects += WatchdogEffect.StartAlarm(
            cause = snapshot.cause ?: OutageCause.CONNECT_TIMEOUT,
            outageSinceMs = snapshot.outageSinceMs ?: interruptedSinceMs,
        )
    }

    /**
     * A sign of life arrived: decoded audio ([sound]), or data on the connection of a format that
     * is not sent continuously, after the stream worked.
     */
    private fun healthy(nowMs: Long, effects: MutableList<WatchdogEffect>, sound: Boolean) {
        val previous = snapshot
        if (previous.state == WatchdogState.CONNECTED) return
        if (previous.state == WatchdogState.CONNECTING) {
            // F22a, F22c: the first connection and a change of mode complete with sound only, and
            // only once the player plays (issue #179; else PlaybackStarted completes them).
            if (sound && playedInAttempt) connected(nowMs, nowMs, effects)
            return
        }
        // F22a (decided by the owner on 23.12.2026): a start that never
        // connected is no return. Its first sound that is heard connects it at once, also after the
        // detection time, as before it; the stabilisation time is for coming back after an outage.
        if (starting()) {
            if (sound && playedInAttempt) {
                connected(nowMs, nowMs, effects)
            } else if (sound) {
                // Sound that the player does not play yet holds the end of the start while it keeps
                // coming, as before (holdsAlarm: sound younger than the longest healthy gap, for at
                // most the stabilisation time; round 5 of the review). PlaybackStarted then connects.
                val running = recoverySinceMs?.takeIf { nowMs - lastRecoverySignalMs < maxHealthyGapMs }
                recoverySinceMs = running ?: nowMs
                lastRecoverySignalMs = nowMs
            }
            return
        }
        // Review of PR #302 (decision of 23.12.2026, issue #301): sound the player still holds of a
        // connection that broke is no return. Sound of the same connection counts only once its
        // data arrives again: data in one tick since the break lets each sign of life that begins,
        // carries or completes the return count only while that data is younger than the longest
        // healthy gap (2 s), so that a single stray packet cannot let seconds of held sound bring
        // the stream back and start the grace period anew. Data in two ticks since the break is a
        // link that lives again, however it limps: then data younger than the detection time is
        // enough, the same gap a connected stream may have, so that a link whose data comes in
        // clumps while its sound plays without a gap can come back (round 3 of the review). Sound
        // of a new attempt, change of mode or renewal whose data was not counted yet counts as
        // before (see connected). The comparisons are strict, so that ticks exactly a second apart
        // (the unit tests) and ticks a little more apart (the device) decide alike.
        if (dataInAttempt) {
            val dataAgeMs = nowMs - lastDataAtMs
            val limitMs = if (dataTicksSinceBreak >= 2) maxOf(detectionMs, maxHealthyGapMs) else maxHealthyGapMs
            if (dataTicksSinceBreak == 0 || dataAgeMs >= limitMs) return
        }
        // Recovering from an outage: the stream has to stay healthy for a while first. A return
        // begins with sound; data can only carry one on that is under way, and only once the
        // player played in the attempt (issue #179).
        if (!sound && !playedInAttempt) return
        val running = recoverySinceMs?.takeIf { nowMs - lastRecoverySignalMs < maxHealthyGapMs }
        if (running == null && !sound) return
        val since = running ?: nowMs
        recoverySinceMs = since
        lastRecoverySignalMs = nowMs
        // Issue #179: complete only once the player plays; else PlaybackStarted completes it.
        if (nowMs - since < stabilisationMs || !playedInAttempt) return
        connected(nowMs, since, effects)
    }

    /** The stream counts as connected (again); [backSinceMs] is when it was back. */
    private fun connected(nowMs: Long, backSinceMs: Long, effects: MutableList<WatchdogEffect>) {
        val previous = snapshot
        recoverySinceMs = null
        causeBeforeNotPlaying = null
        // Round 5 of the review: the first connection of a start (a slow first sound, F22a) is no
        // return. An outage right after it gets its own clock, not the one the start counted.
        val wasConnected = everConnected
        everConnected = true
        if (wasConnected && (previous.state == WatchdogState.INTERRUPTED || previous.state == WatchdogState.ALARM)) {
            returnedAtMs = nowMs
            returnedFromInterruptedSinceMs = interruptedSinceMs
            returnedFromOutageSinceMs = previous.outageSinceMs
        } else {
            returnedAtMs = null
        }
        if (previous.state == WatchdogState.ALARM) {
            // F41: a stream that is back does not undo the time nobody listened. The alarm of the
            // interruption sounds until it is acknowledged, also through later outages, and the
            // service tells the gap itself when the stream is back.
            if (previous.alarmSounding && config.silenceAlarmOnReconnect && !previous.resumeAlarm) {
                effects += WatchdogEffect.StopAlarmSound
                snapshot = snapshot.copy(alarmSounding = false)
            }
            if (previous.cause != OutageCause.MONITORING_INTERRUPTED) {
                effects += WatchdogEffect.ShowOutageNotice(backSinceMs - (previous.outageSinceMs ?: backSinceMs))
            }
        }
        // A fresh connection gets a full detection window for audio, whatever arrived first.
        lastAudioAtMs = nowMs
        // Its sound proves that its data arrived. Should the service not have counted that data yet
        // (it counts once per tick, and only once the player knows the tracks), the data clock would
        // still stand at an earlier session and end the new connection at once. Data of this
        // attempt that was counted keeps its own time: the outage is never put off by the connection.
        if (!dataInAttempt) lastDataAtMs = nowMs
        answeredAtMs = null
        toldSilent = false
        snapshot = snapshot.copy(
            state = WatchdogState.CONNECTED,
            cause = null,
            outageSinceMs = null,
            interruptedSinceMs = null,
            lastTransitionAtMs = nowMs,
            connectedOnce = true,
        )
    }

    /** Healthy signals keep arriving after an outage, but the stabilisation time is not over. */
    private fun isRecovering(nowMs: Long): Boolean =
        recoverySinceMs != null && nowMs - lastRecoverySignalMs < maxHealthyGapMs

    /**
     * [lastHealthyMs]: the last moment the stream was healthy, where the rule that broke it knows
     * it better than the data and the sound (issue #312: when the player began to hold its sound).
     */
    private fun broken(cause: OutageCause, nowMs: Long, lastHealthyMs: Long? = null) {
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
                // Round 4 of the review of PR #302: a return whose data stops again within the
                // detection time of its completion was none (held sound and a few packets). The
                // outage goes on with the clock it had: its grace period does not start anew, and
                // it began where it began. A return that lasted longer starts a new clock.
                val returned = returnedAtMs
                val goesOn = cause == OutageCause.NO_DATA && returned != null && nowMs - returned < detectionMs
                returnedAtMs = null
                interruptedSinceMs = if (goesOn) returnedFromInterruptedSinceMs else nowMs
                recoverySinceMs = null
                dataTicksSinceBreak = 0
                // Data while connected was no answer to anything; what counts begins now.
                answeredAtMs = null
                // The last sign of life the outage was judged by (issue #301): for "no data" the last
                // packet, also while the player still played what it held; for "no sound" the last sound.
                val lastHealthy = lastHealthyMs ?: if (continuousAudio) minOf(lastDataAtMs, lastAudioAtMs) else lastDataAtMs
                snapshot = snapshot.copy(
                    state = WatchdogState.INTERRUPTED,
                    cause = cause,
                    outageSinceMs = if (goesOn) returnedFromOutageSinceMs ?: lastHealthy else lastHealthy,
                    interruptedSinceMs = interruptedSinceMs,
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
            OutageCause.VPN_BLOCKS_HOME_NETWORK,
            OutageCause.VPN_WITHOUT_NAME_SERVER,
            OutageCause.AUTHENTICATION_FAILED,
            OutageCause.NO_AUDIO_TRACK,
            OutageCause.LOCAL_NETWORK_PERMISSION_MISSING,
            OutageCause.CERTIFICATE_CHANGED,
            OutageCause.CERTIFICATE_NOT_CONFIRMED,
            OutageCause.TLS_FAILED -> true
            else -> false
        }
}
