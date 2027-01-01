package io.github.sanieldous.napreceiver

import android.os.SystemClock
import io.github.sanieldous.napreceiver.core.watchdog.WatchdogState
import io.github.sanieldous.napreceiver.playback.MonitorMode
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Watches the decoded sound and the watchdog's state while a network fault plays, and judges them
 * by the rules of the watchdog, whatever the fault made of the sound (block 4 of the big run):
 *
 * - **No outage without its reason (F19):** the state leaves "connected" only after the decoded
 *   sound was missing for the detection time ([detectionMs]), or the data: no byte reached the
 *   app for the detection time ([dataSilentForMs], issue #301: the outage "no data" counts from
 *   the last packet, also while the player still plays what it holds); with [sessionEndsAllowed],
 *   also at once (the end of the session, F19 "Ende der Sitzung", or the loss of the Wi-Fi, F21).
 * - **No outage missed (F19):** sound missing, or with [dataGapsOver] data missing, for longer
 *   than the detection time and [DETECTION_TOLERANCE_MS] while "connected" ends "connected" by then.
 * - **The alarm on time (F22, F22b):** once "interrupted", the alarm comes no sooner than the grace
 *   period ([graceMs]) and no later than the grace period, the [RECOVERY_MS] a running recovery may
 *   hold it (F22b) and [ALARM_TOLERANCE_MS], unless "connected" came back before.
 *
 * The sound is the level meter's count of decoded buffers (F19, "Audiofortschritt"), read every
 * [POLL_MS]; it counts before the speaker, as the watchdog does. The data is what the relay wrote
 * to the app's socket, where the relay is in the path; without it ([dataSilentForMs] null) only
 * the sound is judged. Times are [SystemClock.elapsedRealtime].
 */
class FaultWatch(
    private val detectionMs: Long,
    private val graceMs: Long,
    private val sessionEndsAllowed: Boolean,
    /** How long no byte had reached the app at a time ([LinkFaultRelay.dataSilentForMs]). */
    private val dataSilentForMs: ((Long) -> Long)? = null,
    /** The pauses in the bytes longer than a time that overlap a span ([LinkFaultRelay.dataGapsOver]). */
    private val dataGapsOver: ((Long, Long, Long) -> List<LongArray>)? = null,
) : AutoCloseable {

    /** A change of the state, and how long the sound had been missing then. */
    data class Change(val atMs: Long, val from: WatchdogState, val to: WatchdogState, val silentForMs: Long)

    /** A time without a new buffer of decoded sound, from the last buffer to the next one. */
    data class Gap(val fromMs: Long, val toMs: Long) {
        val ms: Long get() = toMs - fromMs
    }

    val changes = CopyOnWriteArrayList<Change>()
    private val gaps = CopyOnWriteArrayList<Gap>()
    val startedAtMs: Long = SystemClock.elapsedRealtime()

    @Volatile
    var lastSoundAtMs: Long = startedAtMs
        private set

    @Volatile
    private var running = true

    private val watcher = thread(name = "fault-watch", isDaemon = true) {
        var buffers = MonitorMode.levelMeter?.totalBuffers ?: 0
        var state = MonitorMode.state
        while (running) {
            val now = SystemClock.elapsedRealtime()
            val count = MonitorMode.levelMeter?.totalBuffers ?: buffers
            if (count != buffers) {
                if (now - lastSoundAtMs > MIN_GAP_MS) gaps += Gap(lastSoundAtMs, now)
                lastSoundAtMs = now
                buffers = count
            }
            val next = MonitorMode.state
            if (next != state) {
                changes += Change(now, state, next, now - lastSoundAtMs)
                state = next
            }
            SystemClock.sleep(POLL_MS)
        }
    }

    /** The changes from [fromMs] on. */
    fun changesSince(fromMs: Long): List<Change> = changes.filter { it.atMs >= fromMs }

    /** The first change away from "connected" from [fromMs] on, or null. */
    fun firstOutageSince(fromMs: Long): Change? =
        changesSince(fromMs).firstOrNull { it.from == WatchdogState.CONNECTED && it.to != WatchdogState.CONNECTED }

    /** The first change to the alarm from [fromMs] on, or null. */
    fun firstAlarmSince(fromMs: Long): Change? = changesSince(fromMs).firstOrNull { it.to == WatchdogState.ALARM }

    /** The longest time without decoded sound that overlaps [fromMs] to [toMs], the open one included. */
    fun longestGapMs(fromMs: Long, toMs: Long): Long {
        val open = Gap(lastSoundAtMs, SystemClock.elapsedRealtime())
        return (gaps + open).filter { it.toMs >= fromMs && it.fromMs <= toMs }.maxOfOrNull { it.ms } ?: 0
    }

    /** Waits until a buffer of decoded sound came after [afterMs]; returns when, or -1. */
    fun soundAfter(afterMs: Long, timeoutMs: Long): Long {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (lastSoundAtMs > afterMs) return lastSoundAtMs
            SystemClock.sleep(POLL_MS)
        }
        return if (lastSoundAtMs > afterMs) lastSoundAtMs else -1
    }

    /** The state at [atMs], from the changes seen. */
    private fun stateAt(atMs: Long, initial: WatchdogState): WatchdogState =
        changes.lastOrNull { it.atMs <= atMs }?.to ?: initial

    /**
     * Whether the sound or the data had been missing for the detection time and came back only just
     * before [atMs]: the app decides at its tick and publishes the state after it, so the first buffer
     * after a gap can arrive between the decision and the poll that sees it. In big run 52834706310
     * the app logged "no sound played for 3051 ms" and the sound came back in that same poll.
     */
    private fun missingUntilJustBefore(atMs: Long): Boolean {
        val longEnough = detectionMs - EARLY_TOLERANCE_MS
        val justBefore = atMs - EARLY_TOLERANCE_MS
        return gaps.any { it.ms >= longEnough && it.toMs in justBefore..atMs } ||
            dataGapsOver?.invoke(longEnough, justBefore, atMs).orEmpty().any { it[1] in justBefore..atMs }
    }

    /** What broke the rules of the class, up to now; empty when nothing did. */
    fun problems(initial: WatchdogState = WatchdogState.CONNECTED): List<String> {
        val now = SystemClock.elapsedRealtime()
        val found = mutableListOf<String>()
        val all = changes.toList()
        // No outage without its reason.
        for (change in all) {
            if (change.from != WatchdogState.CONNECTED || change.to == WatchdogState.CONNECTED) continue
            if (sessionEndsAllowed || change.silentForMs >= detectionMs - EARLY_TOLERANCE_MS) continue
            val noDataForMs = dataSilentForMs?.invoke(change.atMs)
            if (noDataForMs != null && noDataForMs >= detectionMs - EARLY_TOLERANCE_MS) continue
            if (missingUntilJustBefore(change.atMs)) continue
            found += "F19: ${change.from} -> ${change.to} after only ${change.silentForMs} ms without decoded sound " +
                (noDataForMs?.let { "and $it ms without data " } ?: "") +
                "(detection time $detectionMs ms), ${change.atMs - startedAtMs} ms into the watch"
        }
        // No outage missed by "no data" (issue #301): the data clock, even while the sound plays on.
        for (gap in dataGapsOver?.invoke(detectionMs + DETECTION_TOLERANCE_MS, startedAtMs, now).orEmpty()) {
            val (fromMs, toMs) = gap[0] to gap[1]
            if (fromMs < startedAtMs || stateAt(fromMs, initial) != WatchdogState.CONNECTED) continue
            val due = fromMs + detectionMs + DETECTION_TOLERANCE_MS
            val left = all.firstOrNull { it.atMs >= fromMs && it.to != WatchdogState.CONNECTED }
            if (left == null || left.atMs > due) {
                found += "F19: no data for ${toMs - fromMs} ms from ${fromMs - startedAtMs} ms into the watch, " +
                    "but still connected ${detectionMs + DETECTION_TOLERANCE_MS} ms after the last packet" +
                    (left?.let { " (left connected only after ${it.atMs - fromMs} ms)" } ?: "")
            }
        }
        // No outage missed.
        val open = Gap(lastSoundAtMs, now)
        for (gap in gaps + open) {
            if (gap.ms <= detectionMs + DETECTION_TOLERANCE_MS) continue
            if (stateAt(gap.fromMs, initial) != WatchdogState.CONNECTED) continue
            val due = gap.fromMs + detectionMs + DETECTION_TOLERANCE_MS
            val left = all.firstOrNull { it.atMs >= gap.fromMs && it.to != WatchdogState.CONNECTED }
            if (left == null || left.atMs > due) {
                found += "F19: no decoded sound for ${gap.ms} ms from ${gap.fromMs - startedAtMs} ms into the watch, " +
                    "but still connected ${detectionMs + DETECTION_TOLERANCE_MS} ms after the last sound" +
                    (left?.let { " (left connected only after ${it.atMs - gap.fromMs} ms)" } ?: "")
            }
        }
        // The alarm on time.
        for ((index, change) in all.withIndex()) {
            if (change.from != WatchdogState.CONNECTED || change.to != WatchdogState.INTERRUPTED) continue
            val after = all.drop(index + 1)
            val back = after.firstOrNull { it.to == WatchdogState.CONNECTED }
            val alarm = after.firstOrNull { it.to == WatchdogState.ALARM }
            val latest = graceMs + RECOVERY_MS + ALARM_TOLERANCE_MS
            if (alarm != null && (back == null || alarm.atMs < back.atMs)) {
                val afterMs = alarm.atMs - change.atMs
                if (afterMs < graceMs - EARLY_TOLERANCE_MS) found += "F22: the alarm came $afterMs ms after the outage, before the grace period of $graceMs ms"
                if (afterMs > latest) found += "F22: the alarm came $afterMs ms after the outage, later than $latest ms"
            } else if (back == null && now - change.atMs > latest) {
                found += "F22: no alarm ${now - change.atMs} ms after the outage, grace period $graceMs ms"
            }
        }
        return found
    }

    /** One line for the log of the test. */
    fun summary(): String =
        "changes " + changes.joinToString { "${it.from}->${it.to} at ${it.atMs - startedAtMs} ms (silent ${it.silentForMs} ms)" } +
            "; longest sound gaps " + (gaps.sortedByDescending { it.ms }.take(GAPS_SHOWN).joinToString { "${it.ms} ms at ${it.fromMs - startedAtMs}" })

    override fun close() {
        running = false
        watcher.join(POLL_MS * 10)
    }

    companion object {
        const val POLL_MS = 20L

        /** Shorter breaks are the rhythm of the decoder, not a gap. */
        const val MIN_GAP_MS = 100L

        /** The poll of this watch and the thread that publishes the state; also for what came back in between. */
        const val EARLY_TOLERANCE_MS = 300L

        /**
         * The watchdog counts the sound and the data at its tick once a second, so it sees the last up to
         * a second late, and decides at the next tick; with the publishing of the state.
         */
        const val DETECTION_TOLERANCE_MS = 2_000L

        /**
         * F22b: a recovery that began before the grace period ended is waited for: it completes
         * within the stabilisation time (3 s) or lapses the longest healthy gap (2 s) after its
         * last sign (round 3 of the review of PR #302).
         */
        const val RECOVERY_MS = 3_000L + 2_000L

        /** The alarm comes at a tick of the watchdog, and the state is published after it. */
        const val ALARM_TOLERANCE_MS = 2_000L
        private const val GAPS_SHOWN = 5
    }
}
