package io.github.sanieldous.napreceiver.core.resume

import io.github.sanieldous.napreceiver.core.watchdog.WatchdogSnapshot
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState

/**
 * Issue #316 (decision of 23.12.2026): playback wedged inside the process. Android's decoder layer
 * (Codec2) can get stuck below the app: after a video decoder was released right after a switch of
 * its surface, no decoder of the process gets its buffers back, the next stop of the player hangs
 * in the flush of the sound decoder on the playback thread, and nothing in the process recovers it,
 * not a new player either (big run, runs 51382166548 and 51365071996). Only a new process does.
 *
 * The sign is the stop: a stop of the player that the app ordered ([stopOrdered]) and that the
 * playback thread has not carried out ([stopDone], told by a message behind the stop) for
 * [WEDGED_AFTER_MS], while no decoded sound arrived ([soundArrived]). Two things may keep that thread
 * long without a wedge, and neither counts:
 * - It connects to the camera (the socket connect of a new session runs on it; [connecting]). The
 *   time limit of the connect bounds that (F16), but a name looked up through a network without an
 *   answering DNS server may take longer. A stop that waits behind a connect counts only from the
 *   end of that connect. An absent camera or a dead network thus never looks like a wedge: their
 *   attempts end by their time, and the stops between them are carried out at once.
 * - Sound that arrives proves the thread works.
 *
 * The wait counts only in time the main thread lived (review of PR #367, S4): besides the wall
 * clock, [tick] counts the ticks it saw the same stop wait, and [wedged] asks for both. A process
 * that stood still as a whole (a debugger, a stop of the process) thus never looks wedged at its
 * first tick afterwards, before the playback thread had a chance to run.
 *
 * Thread use: [stopOrdered], [soundArrived], [tick], [waitingMs] and [wedged] on the main thread;
 * [stopDone] and [connecting] on the playback thread. [connecting] writes the end of a connect
 * before it clears the connect (review of PR #367, S3): a reader that sees no connect running then
 * sees its end too, never the end of an earlier one.
 */
public class PlaybackWedge(private val clock: () -> Long) {

    private var ordered = 0
    private var orderedAtMs = 0L
    private var lastSoundAtMs = 0L

    @Volatile
    private var done = 0

    @Volatile
    private var lastDoneAtMs = 0L

    @Volatile
    private var connectingSinceMs = 0L

    @Volatile
    private var lastConnectEndMs = 0L

    /** The ticks [tick] saw a stop wait, counted from [countedFromMs]. */
    private var waitingTicks = 0
    private var countedFromMs = 0L

    /** A stop of the player was handed to the playback thread. Gives its number for [stopDone]. */
    public fun stopOrdered(): Int {
        // One that waits already keeps its time: the thread has not got past it since.
        if (done == ordered) orderedAtMs = clock()
        ordered++
        return ordered
    }

    /** The playback thread got past stop [number] (a message it runs right behind the stop). */
    public fun stopDone(number: Int) {
        lastDoneAtMs = clock()
        done = number
    }

    /** The playback thread begins ([on]) or ends a connect to the camera. */
    public fun connecting(on: Boolean) {
        if (on) {
            connectingSinceMs = clock()
        } else {
            // In this order: see the class.
            lastConnectEndMs = clock()
            connectingSinceMs = 0
        }
    }

    /** Decoded sound arrived: the playback thread works. */
    public fun soundArrived() {
        lastSoundAtMs = clock()
    }

    /**
     * How long the last stop has waited for the playback thread, counted from the latest of the
     * first stop that still waits, the last stop carried out, the end of a connect and the last
     * sound; null while none waits or a connect runs.
     */
    public fun waitingMs(): Long? = waitingSinceMs()?.let { clock() - it }

    /** A stop was ordered and is not carried out yet, whatever holds it up. */
    public fun waits(): Boolean = done != ordered

    /**
     * How long the last stop has waited while a connect to the camera runs, which is no wedge; null
     * while none waits or no connect runs. For the log, and for the test that such a wait happened.
     */
    public fun behindConnectMs(): Long? = if (waits() && connectingSinceMs != 0L) clock() - countsFromMs() else null

    /** Since when the last stop waits (see [waitingMs]); null while none waits or a connect runs. */
    private fun waitingSinceMs(): Long? = if (!waits() || connectingSinceMs != 0L) null else countsFromMs()

    private fun countsFromMs(): Long = maxOf(orderedAtMs, lastDoneAtMs, lastConnectEndMs, lastSoundAtMs)

    /**
     * Once a tick of the main thread, about a second apart: counts the ticks that saw the same
     * wait; a new beginning of the wait (a stop carried out, the end of a connect, sound) counts anew.
     */
    public fun tick() {
        val since = waitingSinceMs()
        if (since == null || since != countedFromMs) {
            waitingTicks = 0
            countedFromMs = since ?: 0L
        }
        if (since != null) waitingTicks++
    }

    /**
     * The playback is wedged: a stop has waited [WEDGED_AFTER_MS] or longer, and the main thread
     * saw it wait on [WEDGED_AFTER_TICKS] ticks.
     */
    public fun wedged(): Boolean = (waitingMs() ?: return false) >= WEDGED_AFTER_MS && waitingTicks >= WEDGED_AFTER_TICKS

    public companion object {
        /**
         * A stop takes milliseconds; in the wedges seen it never came. 10 seconds is twice the time
         * limit of a connect (F16), and longer than any wait the app grants a decoder (issue #217).
         */
        public const val WEDGED_AFTER_MS: Long = 10_000L

        /** [WEDGED_AFTER_MS] in ticks of a second that the main thread lived. */
        public const val WEDGED_AFTER_TICKS: Int = 10

        /**
         * Whether the app may end its process for a wedge now (issue #316): only in
         * [WatchdogState.ALARM], once the alarm of the outage has sounded and was acknowledged.
         * The wedged process still sounds the alarm on time (it needs no player), so the alarm
         * never waits for Android to start the service again, and never fails to come where
         * Android does not (section 7). After the acknowledgement the new process resumes the run
         * (F41): the outage keeps its clock, so its alarm sounds again at once, and a camera that
         * is there comes back. Never while the alarm sounds, while connecting or connected (the
         * watchdog sees the outage within the detection time), in the grace period (a death then
         * could delay the alarm by Android's wait before the restart, or lose it). While monitoring
         * is off [mayEndWhileOff] decides.
         */
        public fun mayEndProcess(snapshot: WatchdogSnapshot): Boolean =
            snapshot.state == WatchdogState.ALARM && !snapshot.alarmSounding

        /**
         * Whether the app may end its process for a wedge while it monitors nothing (a start that
         * failed, F22a, or a stop of the user), so that the next start runs in a new process:
         * nothing is monitored ([state] is OFF), no alarm and no test alarm sounds ([sounding]), no
         * activity of the app is started ([startedActivities]), and the app was not left on a page
         * that takes input ([inputPageOpen]; what was typed there dies with the process).
         */
        public fun mayEndWhileOff(state: WatchdogState, sounding: Boolean, startedActivities: Int, inputPageOpen: Boolean): Boolean =
            state == WatchdogState.OFF && !sounding && startedActivities == 0 && !inputPageOpen
    }
}
