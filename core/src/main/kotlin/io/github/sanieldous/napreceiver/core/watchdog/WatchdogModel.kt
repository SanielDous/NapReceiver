package io.github.sanieldous.napreceiver.core.watchdog

import io.github.sanieldous.napreceiver.core.stream.TlsProblem
import io.github.sanieldous.napreceiver.core.stream.tlsProblem

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The five states of spec section 5.6. */
public enum class WatchdogState { OFF, CONNECTING, CONNECTED, INTERRUPTED, ALARM }

/** Why the stream is currently considered broken. Shown to the user in the alarm (F24). */
public enum class OutageCause {
    CONNECT_TIMEOUT,
    NO_DATA,
    NO_AUDIO,

    /**
     * Issue #179: the camera answers and its sound arrives decoded, but the player never began to
     * play the attempt, so nothing is heard (a camera that offers a video track and sends no
     * picture keeps the player waiting). Told wherever [NO_AUDIO] would be.
     */
    PLAYBACK_NOT_STARTED,
    KEEPALIVE_TIMEOUT,
    PLAYER_ERROR,
    NETWORK_LOST,

    /** N4a: a VPN app refuses the way into the Wi-Fi and runs over mobile data. */
    VPN_BLOCKS_HOME_NETWORK,

    /**
     * N4a, issue #131: on the way through a VPN app over mobile data, the camera is stored by name
     * and the VPN names no DNS server, so the name is not looked up and the camera not tried.
     */
    VPN_WITHOUT_NAME_SERVER,
    AUTHENTICATION_FAILED,
    NO_AUDIO_TRACK,
    LOCAL_NETWORK_PERMISSION_MISSING,

    /** F4b: the camera (`rtsps://`) showed another certificate than the one remembered for it. */
    CERTIFICATE_CHANGED,

    /** F4b: no certificate is remembered for the camera, and Android does not trust the one it showed. */
    CERTIFICATE_NOT_CONFIRMED,

    /** F4b: the TLS of the camera failed: no TLS at its port, or a handshake that failed. */
    TLS_FAILED,

    /**
     * F41: not the camera, the app itself: its process died while monitoring was running, and
     * nothing listened until Android started the service again.
     */
    MONITORING_INTERRUPTED,
}

/** Reasons for which a stream cannot be monitored at all, as opposed to a transient failure. */
public enum class RejectReason(internal val cause: OutageCause) {
    AUTHENTICATION_FAILED(OutageCause.AUTHENTICATION_FAILED),
    NO_AUDIO_TRACK(OutageCause.NO_AUDIO_TRACK),
    LOCAL_NETWORK_PERMISSION_MISSING(OutageCause.LOCAL_NETWORK_PERMISSION_MISSING),
    CERTIFICATE_CHANGED(OutageCause.CERTIFICATE_CHANGED),
    CERTIFICATE_NOT_CONFIRMED(OutageCause.CERTIFICATE_NOT_CONFIRMED),
    TLS_FAILED(OutageCause.TLS_FAILED),
    ;

    public companion object {
        /**
         * F4b: the TLS problem in [error] as a reason retrying alone does not fix, or null. Each
         * attempt asks again: a camera whose remembered certificate comes back works again.
         */
        public fun ofTls(error: Throwable): RejectReason? = when (error.tlsProblem()) {
            TlsProblem.CHANGED -> CERTIFICATE_CHANGED
            TlsProblem.NOT_CONFIRMED -> CERTIFICATE_NOT_CONFIRMED
            TlsProblem.PLAIN_SERVER, TlsProblem.HANDSHAKE_FAILED -> TLS_FAILED
            null -> null
        }
    }
}

public data class WatchdogConfig(
    /**
     * F19: time without data from the network (counted from the last packet that arrived, not from
     * the sound the player still holds; decision of 23.12.2026, issue #301), or, for a format sent
     * continuously, without decoded audio, until the stream counts as interrupted.
     */
    val detectionTime: Duration = 5.seconds,
    /** F22: time in [WatchdogState.INTERRUPTED] until the alarm starts. */
    val gracePeriod: Duration = 30.seconds,
    /** F26: the alarm repeats this long after it was acknowledged while the outage persists. */
    val alarmRepeat: Duration = 5.minutes,
    /** F25 / E1: the alarm sound stops by itself when the connection returns. */
    val silenceAlarmOnReconnect: Boolean = true,
    /** After an outage the stream must stay healthy this long before it counts as connected. */
    val stabilisationTime: Duration = 3.seconds,
    /** Longest pause between two signs of life that still counts as "stayed healthy". */
    val maxHealthyGap: Duration = 2.seconds,
)

public sealed interface WatchdogEvent {
    /** The user switched monitoring on. */
    public data object Start : WatchdogEvent

    /**
     * F41: Android started the service again after the app's process died while monitoring was
     * running. Nothing listened since [outageSinceMs], the last moment the dead process was known
     * to be alive. It counts as an outage that began then, after a stream that worked. An outage
     * that was going on when the process died ([earlier]) keeps its clock. [interruptionAlarm]: the
     * alarm of an earlier interruption was sounding and nobody acknowledged it; it sounds again.
     */
    public data class Resume(
        val outageSinceMs: Long,
        val earlier: EarlierOutage? = null,
        val interruptionAlarm: Boolean = false,
    ) : WatchdogEvent

    /** The user switched monitoring off. */
    public data object Stop : WatchdogEvent

    /** Periodic clock signal. Timeouts are only evaluated on ticks. */
    public data object Tick : WatchdogEvent

    /**
     * Data of the camera arrived on the connection of the current session (any track, F19
     * "Datenfluss"). The RTSP exchange counts too, so without sound this only says that the
     * camera answers (F22a). For a format that is not sent continuously it keeps a standing
     * connection alive (F19a); it never connects one, nor brings one back.
     *
     * The outage "no data" counts from the last of these, for every format (decision of 23.12.2026,
     * issue #301): from the last packet that arrived from the network, not from the sound the
     * player still holds and plays after it ([AudioDecoded] does not reset that clock).
     */
    public data object DataReceived : WatchdogEvent

    /**
     * Decoded audio of the current session arrived, measured before noise gate and mute (F19
     * "Audiofortschritt", 14.4). For every format the only proof that the first connection of a
     * run stands (F22a), that a change of mode is complete (F22c), and the beginning of every
     * return after an outage (F22b). Counted whether the player plays it yet or not; a stream
     * only becomes connected once the player played in the attempt ([PlaybackStarted]).
     *
     * For a format sent continuously, its absence for the detection time is the outage "no sound"
     * while data still arrives. It is no data from the network: since issue #301 it no longer
     * postpones the outage "no data" ([DataReceived]).
     */
    public data object AudioDecoded : WatchdogEvent

    /**
     * Issue #179: the player began to play the current session (ready and asked to play; a muted
     * player plays too). Until it did once in an attempt, no sound connects a stream, completes a
     * change of mode or a renewal, or brings it back after an outage, and data carries no return
     * on: "connected" is only said once the sound can be heard. From then on everything counts as
     * before, also when the player waits again for a moment.
     */
    public data object PlaybackStarted : WatchdogEvent

    /**
     * The audio format is known. [continuous] is true for formats that count as sending during
     * silence (G.711 and AAC, [SoundFormats]). Only then missing audio alone counts as an outage.
     */
    public data class AudioFormatDetected(val continuous: Boolean) : WatchdogEvent

    /**
     * Issue #312 (decision of 23.12.2026): whether the player holds sound it does not play, and
     * since when ([sinceMs], null while it does not). It does while its sound renderer is ready
     * (it has sound in hand, from the camera's packets) or while its playback thread does not
     * answer; the service tells it before every [Tick]. A camera that sends no sound packets in a
     * quiet room (F19a) leaves the renderer without sound, so it holds none. While the stream is
     * connected, a player that holds sound and gives none to the speaker for the detection time is
     * an outage "no sound" for every format, counted from the later of [sinceMs] and the last
     * decoded sound ([AudioDecoded]). For a format sent continuously the rule "no sound" alone
     * comes as early, so nothing changes for G.711 and AAC.
     */
    public data class PlayerHeld(val sinceMs: Long?) : WatchdogEvent

    /** The player reported an error (F20). */
    public data object PlayerError : WatchdogEvent

    /** The WLAN connection is gone (F21). */
    public data object NetworkLost : WatchdogEvent

    /** N4a: a VPN on the phone refused the way into the home network; the camera was not tried. */
    public data object VpnBlocksHomeNetwork : WatchdogEvent

    /** N4a, issue #131: the VPN over mobile data names no DNS server for the camera's name; the camera was not tried. */
    public data object VpnWithoutNameServer : WatchdogEvent

    /**
     * The camera did not answer the periodic RTSP request (F19a). The service sends no such request
     * of its own yet; Media3 sends keep-alives without a time limit for the answer, see F19a.
     */
    public data object KeepaliveTimeout : WatchdogEvent

    /** The stream cannot be monitored for a reason retrying will not fix. */
    public data class StreamRejected(val reason: RejectReason) : WatchdogEvent

    /** Foreground/background switch begins; the connection is rebuilt on purpose (F14). */
    public data object ModeSwitchStarted : WatchdogEvent

    /**
     * F5b: the working connection is renewed on purpose, like a change of mode. An outage that
     * already began unseen before it (no data or sound since then, not yet for the detection time)
     * keeps its beginning: the renewal counts from the last sign of life, so that neither the
     * outage nor its alarm comes later than without the renewal, and the outage says how long
     * nothing came.
     */
    public data object RenewalStarted : WatchdogEvent

    /**
     * A new attempt to connect begins, a fresh session of the player. What an earlier attempt
     * received says nothing about this one (D4). Changes no state and no clock.
     */
    public data object AttemptStarted : WatchdogEvent

    /**
     * The attempt ended because the camera did not answer the connection in time (F16). "The camera
     * sends no sound", told about an earlier attempt, gives way to "no connection" (D4). Changes no
     * state and no clock: the outage itself is already going on, or comes from the missing data.
     */
    public data object AttemptUnanswered : WatchdogEvent

    /** The user acknowledged the alarm (F25, F26). */
    public data object AlarmAcknowledged : WatchdogEvent
}

public sealed interface WatchdogEffect {
    /** Start alarm sound, vibration and notification. [outageSinceMs] is the last healthy moment. */
    public data class StartAlarm(val cause: OutageCause, val outageSinceMs: Long) : WatchdogEffect

    /** Stop sound and vibration. The notification stays. */
    public data object StopAlarmSound : WatchdogEffect

    /** F25: the connection is back after an alarm; tell the user how long it was gone. */
    public data class ShowOutageNotice(val outageDurationMs: Long) : WatchdogEffect

    /**
     * Monitoring could not start because the stream never worked. Monitoring is off again. There
     * is no alarm, but the user must be told clearly, also when the app is not on screen.
     */
    public data class ReportStartFailure(val cause: OutageCause) : WatchdogEffect
}

/** Readable state for the UI, the notification and the tests (T1). */
/**
 * F41: an outage that was going on when the process died, as the dead process stored it: the last
 * healthy moment, the moment it was detected (the grace period counts from there) and its cause.
 */
public data class EarlierOutage(
    val outageSinceMs: Long,
    val interruptedSinceMs: Long,
    val cause: OutageCause,
)

public data class WatchdogSnapshot(
    val state: WatchdogState = WatchdogState.OFF,
    val cause: OutageCause? = null,
    /** Last moment the stream was healthy, while it is not. */
    val outageSinceMs: Long? = null,
    /** When the outage was detected, while there is one: the grace period counts from here. */
    val interruptedSinceMs: Long? = null,
    val alarmSounding: Boolean = false,
    /**
     * F41: the alarm sounds because nothing listened after the death of the process for longer
     * than detection time and grace period. It does not stop when the stream is back, only when
     * the user acknowledges it.
     */
    val resumeAlarm: Boolean = false,
    val lastTransitionAtMs: Long = 0,
    /**
     * The stream worked in this run: sound arrived since the start, or the run was resumed after
     * the death of the process (F41). Until then a run is still starting (F22a): an outage before
     * it is a failed start, not an alarm, and the app says "connecting" for it.
     */
    val connectedOnce: Boolean = false,
)
