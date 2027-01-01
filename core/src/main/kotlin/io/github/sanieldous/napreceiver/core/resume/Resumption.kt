package io.github.sanieldous.napreceiver.core.resume

import io.github.sanieldous.napreceiver.core.watchdog.EarlierOutage
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * F41: what the app keeps of a monitoring run, so that a process that starts later can tell
 * whether the run ended without anybody ending it. Times are on the clock that counts from the
 * start of the phone (elapsed realtime), which keeps running in deep sleep and starts again at
 * zero with every start of the phone.
 */
public data class RunRecord(
    /** Monitoring was switched on, and neither the user nor a failed start (F22a) ended it. */
    val running: Boolean,
    /** How often the phone had started when the run began, if Android tells; null if unknown. */
    val bootCount: Int? = null,
    /** The last sign of life of the process that monitored. Zero: the record has no run data. */
    val heartbeatMs: Long = 0,
    /** When the process that monitored last started monitoring, by the user or by a resume. */
    val startedMs: Long = 0,
    /** Deaths in a row of runs that lived only briefly; see [ResumePolicy.QUICK_LIFE]. */
    val deathsInRow: Int = 0,
    /** Of these, the ones after a crash the app noted. */
    val crashesInRow: Int = 0,
    /** An outage that was going on, as the service stored it; null while the stream was healthy. */
    val outage: EarlierOutage? = null,
) {
    /**
     * The record once a decision after a death is taken, before anything else is tried: the
     * counts of that decision, and a start of now with the last sign of life left as it was. A
     * process that dies again before its first sign of life thus counts as a quick death, and the
     * gap still counts from the run that last listened.
     */
    public fun counted(deathsInRow: Int, crashesInRow: Int, nowMs: Long): RunRecord =
        copy(deathsInRow = deathsInRow, crashesInRow = crashesInRow, startedMs = nowMs)
}

/** What a service that Android started again after the death of its process does (F41). */
public sealed interface ResumeDecision {

    /** The word for the diagnostic log, written out: R8 renames the classes of the release build. */
    public val logName: String
        get() = when (this) {
            NotRunning -> "NotRunning"
            OtherBoot -> "OtherBoot"
            is Resume -> "Resume"
            is GiveUp -> "GiveUp"
        }

    /** Nothing was running: the service was started again for nothing and ends. */
    public data object NotRunning : ResumeDecision

    /**
     * The record belongs to an earlier start of the phone. That is the business of the notice
     * after a restart of the phone (14.3), not of this one.
     */
    public data object OtherBoot : ResumeDecision

    /**
     * Monitoring resumes. Nothing listened from [outageSinceMs] on, [gapMs] long. The counts are
     * those of the record after this death; the resumed run keeps them.
     */
    public data class Resume(
        val outageSinceMs: Long,
        val gapMs: Long,
        val deathsInRow: Int,
        val crashesInRow: Int,
    ) : ResumeDecision

    /** The run died too often in a row shortly after it started: resuming again would only loop. */
    public data class GiveUp(
        val outageSinceMs: Long,
        val gapMs: Long,
        val deathsInRow: Int,
        val crashesInRow: Int,
    ) : ResumeDecision
}

/** F41: decides what happens after the death of the process, from what the run left behind. */
public object ResumePolicy {

    /**
     * A run that died before it had lived this long counts towards a loop, however long Android
     * waited before it started the service again: after repeated crashes that wait grows to half an
     * hour and more, so the time between deaths says nothing.
     */
    public val QUICK_LIFE: Duration = 3.minutes

    /** Crashes in a row, each soon after its start, after which the service stops resuming. */
    public const val MAX_CRASHES_IN_ROW: Int = 3

    /**
     * Deaths in a row of any kind after which the service stops resuming. Without a crash Android
     * ended the process, for example for memory; it waits longer each time by itself, and a
     * resumed run may well work, so these count less.
     */
    public const val MAX_DEATHS_IN_ROW: Int = 6

    /** How often the running service writes its sign of life, measured by time. */
    public val HEARTBEAT_INTERVAL: Duration = 5.seconds

    /** How late a sign of life may come: the service looks once per tick of one second. */
    public val HEARTBEAT_SLACK: Duration = 1.seconds

    /**
     * Whether a record with run data was written since the phone last started. A start of the
     * phone changes the boot count; where Android does not tell it, the clock that counts from
     * the start of the phone going backwards gives it away. A record without run data (written
     * before this check existed, or only the flag) counts as one from another start.
     */
    public fun sameBoot(record: RunRecord, currentBootCount: Int?, nowMs: Long): Boolean {
        if (record.heartbeatMs <= 0 || nowMs < record.heartbeatMs) return false
        val stored = record.bootCount
        return stored == null || currentBootCount == null || stored == currentBootCount
    }

    /**
     * Issue #98: longer than an update of the app plausibly takes, from the last sign of life of the
     * run to the start of the new version. A run that fell silent longer before had ended before the
     * update, for example stopped by "Active apps" or by the phone; the update did not end it.
     */
    public val UPDATE_TAKES_AT_MOST: Duration = 2.minutes

    /**
     * Whether a run found after an update had ended before it: its last sign of life is older than
     * an update takes ([UPDATE_TAKES_AT_MOST]). Monitoring is resumed all the same, but what is said
     * does not blame the update.
     */
    public fun endedBeforeUpdate(record: RunRecord, nowMs: Long): Boolean =
        nowMs - record.heartbeatMs > UPDATE_TAKES_AT_MOST.inWholeMilliseconds

    /**
     * Whether the app finds monitoring ended without anybody ending it in the app, with nothing
     * running now: the process ended within this start of the phone and was not started again (F42).
     */
    public fun endedUnexpectedly(record: RunRecord, currentBootCount: Int?, nowMs: Long): Boolean =
        record.running && sameBoot(record, currentBootCount, nowMs)

    /**
     * What a service started again by Android does. [crashAtMs] is the time of a crash the app
     * noted, if any; it counts only if it lies between the last sign of life and now.
     *
     * Without a crash the moment of death is only known to lie between the last sign of life and
     * the next one that did not come. The gap is taken from the latest possible moment, so that
     * no alarm comes for a gap that cannot have been longer than the time to the alarm. The gap is
     * said up to [HEARTBEAT_INTERVAL] plus [HEARTBEAT_SLACK] too short, and one interval more if
     * the last sign of life did not reach the disk before the process died: about 11 s at most.
     *
     * A start after the last sign of life (the process died while resuming, see [RunRecord.counted])
     * counts as a quick death.
     *
     * [afterUpdate]: Android ended the process to replace the app by a new version (issue #98). That
     * says nothing about a loop: it is not counted as a death, and a crash noted before it is not
     * taken for its cause. A quick death before it keeps its count, so that a loop is still seen.
     */
    public fun decide(
        record: RunRecord,
        currentBootCount: Int?,
        nowMs: Long,
        crashAtMs: Long? = null,
        afterUpdate: Boolean = false,
    ): ResumeDecision {
        if (!record.running) return ResumeDecision.NotRunning
        if (!sameBoot(record, currentBootCount, nowMs)) return ResumeDecision.OtherBoot
        val crashAt = crashAtMs?.takeIf { !afterUpdate && it in record.heartbeatMs..nowMs }
        val latestDeath = record.heartbeatMs + (HEARTBEAT_INTERVAL + HEARTBEAT_SLACK).inWholeMilliseconds
        // A process that died while resuming never listened: the gap goes on from the run that last
        // did, whenever that crash came. It still counts as a crash.
        val diedWhileResuming = record.startedMs > record.heartbeatMs
        val since = crashAt?.takeIf { !diedWhileResuming } ?: minOf(latestDeath, nowMs)
        val gap = nowMs - since
        val quick = record.heartbeatMs - record.startedMs < QUICK_LIFE.inWholeMilliseconds
        val crash = if (crashAt != null) 1 else 0
        val death = if (afterUpdate) 0 else 1
        val deaths = if (quick) record.deathsInRow + death else death
        val crashes = if (quick) record.crashesInRow + crash else crash
        return if (crashes >= MAX_CRASHES_IN_ROW || deaths >= MAX_DEATHS_IN_ROW) {
            ResumeDecision.GiveUp(since, gap, deaths, crashes)
        } else {
            ResumeDecision.Resume(since, gap, deaths, crashes)
        }
    }
}

/** F41: the length of a gap as the user is told it, "about 40 seconds" or "about 3 minutes". */
public data class GapLength(val amount: Int, val inMinutes: Boolean) {

    public companion object {
        private const val SECONDS_UP_TO = 119

        public fun of(gapMs: Long): GapLength {
            val seconds = (gapMs.coerceAtLeast(0) + 500) / 1000
            return if (seconds <= SECONDS_UP_TO) {
                GapLength(seconds.toInt().coerceAtLeast(1), inMinutes = false)
            } else {
                GapLength(((seconds + 30) / 60).toInt(), inMinutes = true)
            }
        }
    }
}

/**
 * F43: the one line the app keeps of a crash: the class of the exception and the first frame of
 * the app's own code. No message: it could hold an address or credentials.
 *
 * The frame keeps its package below the app's: R8 renames the classes of the release build package
 * by package, so that `a` alone could be several classes, and the mapping file could not tell which.
 */
public object CrashLine {

    /** [appPackage] is the package of the app's code, for example `io.github.sanieldous.napreceiver`. */
    public fun of(error: Throwable, appPackage: String): String {
        val name = error.javaClass.simpleName.ifEmpty { error.javaClass.name.substringAfterLast('.') }
        val frame = generateSequence(error) { it.cause.takeIf { cause -> cause !== it } }
            .take(MAX_CAUSES)
            .flatMap { it.stackTrace.asSequence() }
            .firstOrNull { it.className.startsWith("$appPackage.") }
        return if (frame == null) name else "$name at ${frame.className.removePrefix("$appPackage.")}.${frame.methodName}:${frame.lineNumber}"
    }

    private const val MAX_CAUSES = 10
}
