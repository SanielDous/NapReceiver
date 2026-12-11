package io.github.sanieldous.napreceiver.core.resume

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
    /** When the run was resumed after its process had died, the oldest first. */
    val resumesMs: List<Long> = emptyList(),
)

/** What a service that Android started again after the death of its process does (F41). */
public sealed interface ResumeDecision {

    /** Nothing was running: the service was started again for nothing and ends. */
    public data object NotRunning : ResumeDecision

    /**
     * The record belongs to an earlier start of the phone. That is the business of the notice
     * after a restart of the phone (14.3), not of this one.
     */
    public data object OtherBoot : ResumeDecision

    /** Monitoring resumes. Nothing listened from [outageSinceMs] on, [gapMs] long. */
    public data class Resume(val outageSinceMs: Long, val gapMs: Long) : ResumeDecision

    /**
     * The process died [deaths] times within [ResumePolicy.DEATH_WINDOW]: resuming again would
     * likely only loop. Monitoring stays off, and the user is told.
     */
    public data class GiveUp(val outageSinceMs: Long, val gapMs: Long, val deaths: Int) : ResumeDecision
}

/** F41: decides what happens after the death of the process, from what the run left behind. */
public object ResumePolicy {

    /** How many deaths within [DEATH_WINDOW] end the resuming. */
    public const val MAX_DEATHS: Int = 3

    /** The time within which [MAX_DEATHS] deaths count as a loop. */
    public val DEATH_WINDOW: Duration = 10.minutes

    /** How often the running service writes its sign of life. */
    public val HEARTBEAT_INTERVAL: Duration = 15.seconds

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
     * Whether the app finds monitoring ended without anybody ending it, with nothing running now:
     * the process died within this start of the phone and was not started again (F42).
     */
    public fun endedUnexpectedly(record: RunRecord, currentBootCount: Int?, nowMs: Long): Boolean =
        record.running && sameBoot(record, currentBootCount, nowMs)

    /**
     * What a service started again by Android does. [crashAtMs] is the time of the last crash the
     * app noted, if any; it tells the moment of death more exactly than the sign of life, but only
     * if it lies between the last sign of life and now.
     */
    public fun decide(record: RunRecord, currentBootCount: Int?, nowMs: Long, crashAtMs: Long? = null): ResumeDecision {
        if (!record.running) return ResumeDecision.NotRunning
        if (!sameBoot(record, currentBootCount, nowMs)) return ResumeDecision.OtherBoot
        val since = crashAtMs?.takeIf { it in record.heartbeatMs..nowMs } ?: record.heartbeatMs
        val gap = nowMs - since
        val deaths = recentResumes(record, nowMs).size + 1
        return if (deaths >= MAX_DEATHS) {
            ResumeDecision.GiveUp(since, gap, deaths)
        } else {
            ResumeDecision.Resume(since, gap)
        }
    }

    /** The resumes of the record that still count for a loop at [nowMs]. */
    public fun recentResumes(record: RunRecord, nowMs: Long): List<Long> =
        record.resumesMs.filter { it <= nowMs && nowMs - it < DEATH_WINDOW.inWholeMilliseconds }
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
 */
public object CrashLine {

    /** [appPackage] is the package of the app's code, for example `io.github.sanieldous.napreceiver`. */
    public fun of(error: Throwable, appPackage: String): String {
        val name = error.javaClass.simpleName.ifEmpty { error.javaClass.name.substringAfterLast('.') }
        val frame = generateSequence(error) { it.cause.takeIf { cause -> cause !== it } }
            .take(MAX_CAUSES)
            .flatMap { it.stackTrace.asSequence() }
            .firstOrNull { it.className.startsWith("$appPackage.") }
        return if (frame == null) name else "$name at ${frame.className.substringAfterLast('.')}.${frame.methodName}:${frame.lineNumber}"
    }

    private const val MAX_CAUSES = 10
}
