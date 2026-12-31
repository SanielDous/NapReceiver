package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import io.github.sanieldous.napreceiver.core.resume.RunRecord
import io.github.sanieldous.napreceiver.core.watchdog.EarlierOutage
import io.github.sanieldous.napreceiver.core.watchdog.OutageCause

/**
 * Section 14.3: remembers that monitoring was switched on and nobody switched it off. The service
 * sets it at a start and takes it away when the user stops monitoring or a start fails for good.
 * Whatever ends monitoring without that, a restart of the phone above all, leaves it standing.
 *
 * F41: for a run that is going on it also keeps the start of the phone it belongs to, the camera,
 * a sign of life the service writes every few seconds, when the process that monitors started,
 * how often in a row the run died soon after a start, and an outage that is going on. That tells a process that starts later whether, when and for how long
 * monitoring stopped without anybody stopping it.
 *
 * It is no setting: it has a file of its own and is not part of a settings file (S7). It holds no
 * address and no credentials, only the id of the stored camera.
 */
class MonitoringMarker(context: Context) {

    private val appContext = context.applicationContext
    private val preferences: SharedPreferences =
        appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /**
     * Setting it writes the flag alone and forgets the rest of the run; a flag without run data
     * counts as one from an earlier start of the phone. The service starts a run with [startRun].
     */
    var wasMonitoring: Boolean
        get() = preferences.getBoolean(KEY_MONITORING, false)
        set(value) {
            if (value == wasMonitoring && !preferences.contains(KEY_HEARTBEAT)) return
            preferences.edit().clear().putBoolean(KEY_MONITORING, value).apply()
        }

    /** The stored camera of the run, empty for a start without one (tests). */
    val cameraId: String
        get() = preferences.getString(KEY_CAMERA, "").orEmpty()

    /** A start of monitoring: a new run, with its first sign of life. */
    fun startRun(cameraId: String, nowMs: Long) {
        preferences.edit()
            .clear()
            .putBoolean(KEY_MONITORING, true)
            .putString(KEY_CAMERA, cameraId)
            .putInt(KEY_BOOT_COUNT, bootCount() ?: UNKNOWN)
            .putLong(KEY_HEARTBEAT, nowMs)
            .putLong(KEY_STARTED, nowMs)
            .apply()
    }

    /**
     * F41: the decision after a death is taken. Its counts are on the disk before anything else is
     * tried, so that a process that dies again while resuming still counts towards the loop; see
     * [RunRecord.counted]. The last sign of life stays as it is. commit, not apply: the next thing
     * may be the end of the process.
     */
    fun counted(deathsInRow: Int, crashesInRow: Int, nowMs: Long) {
        preferences.edit()
            .putInt(KEY_DEATHS, deathsInRow)
            .putInt(KEY_CRASHES, crashesInRow)
            .putLong(KEY_STARTED, nowMs)
            .commit()
    }

    /** The run goes on after the death of its process: monitoring runs again from [nowMs]. */
    fun resumed(nowMs: Long) {
        preferences.edit()
            .putLong(KEY_HEARTBEAT, nowMs)
            .putLong(KEY_STARTED, nowMs)
            .apply()
    }

    /**
     * F41: the alarm of an interruption sounds and nobody acknowledged it yet. A death meanwhile
     * does not end it, also when the stream was back. Rare, so it is written right away.
     */
    var interruptionAlarm: Boolean
        get() = preferences.getBoolean(KEY_INTERRUPTION_ALARM, false)
        set(value) {
            preferences.edit().putBoolean(KEY_INTERRUPTION_ALARM, value).commit()
        }

    /**
     * F41, F42: the alarm that said monitoring ended was acknowledged. A command handed over again
     * later (a second tap, a redelivery) then finds nothing to do.
     */
    var endedAcknowledged: Boolean
        get() = preferences.getBoolean(KEY_ENDED_ACKNOWLEDGED, false)
        set(value) {
            preferences.edit().putBoolean(KEY_ENDED_ACKNOWLEDGED, value).commit()
        }

    /**
     * F41: an outage began or changed its cause (rare), or it is over (null). A process that dies
     * during it lets the next one keep its clock. commit, so that it is there when the process dies.
     */
    fun outage(outage: EarlierOutage?) {
        if (outage == null) {
            if (!preferences.contains(KEY_OUTAGE_SINCE)) return
            preferences.edit().remove(KEY_OUTAGE_SINCE).remove(KEY_OUTAGE_DETECTED).remove(KEY_OUTAGE_CAUSE).commit()
        } else {
            preferences.edit()
                .putLong(KEY_OUTAGE_SINCE, outage.outageSinceMs)
                .putLong(KEY_OUTAGE_DETECTED, outage.interruptedSinceMs)
                .putString(KEY_OUTAGE_CAUSE, outage.cause.name)
                .commit()
        }
    }

    /**
     * The sign of life of the running service, every 5 seconds (N7). SharedPreferences writes the
     * whole small file (well under 1 KB) on a background thread and syncs it: about 720 writes an
     * hour, next to a stream that keeps processor and network awake anyway.
     */
    fun heartbeat(nowMs: Long) {
        preferences.edit().putLong(KEY_HEARTBEAT, nowMs).apply()
    }

    /**
     * Issue #316: the last sign of life before the app ends its own process, so that the gap
     * counts from now and not from up to 11 seconds earlier. commit: the process ends next.
     */
    fun lastHeartbeat(nowMs: Long) {
        preferences.edit().putLong(KEY_HEARTBEAT, nowMs).commit()
    }

    fun record(): RunRecord = RunRecord(
        running = wasMonitoring,
        bootCount = preferences.getInt(KEY_BOOT_COUNT, UNKNOWN).takeIf { it != UNKNOWN },
        heartbeatMs = preferences.getLong(KEY_HEARTBEAT, 0),
        startedMs = preferences.getLong(KEY_STARTED, 0),
        deathsInRow = preferences.getInt(KEY_DEATHS, 0),
        crashesInRow = preferences.getInt(KEY_CRASHES, 0),
        outage = storedOutage(),
    )

    private fun storedOutage(): EarlierOutage? {
        if (!preferences.contains(KEY_OUTAGE_SINCE)) return null
        val cause = preferences.getString(KEY_OUTAGE_CAUSE, null)
            ?.let { name -> OutageCause.entries.firstOrNull { it.name == name } }
            ?: OutageCause.CONNECT_TIMEOUT
        return EarlierOutage(
            outageSinceMs = preferences.getLong(KEY_OUTAGE_SINCE, 0),
            interruptedSinceMs = preferences.getLong(KEY_OUTAGE_DETECTED, 0),
            cause = cause,
        )
    }

    /** How often the phone has started, as Android counts it; null where it does not tell. */
    fun bootCount(): Int? =
        Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, UNKNOWN).takeIf { it != UNKNOWN }

    private companion object {
        const val PREFERENCES = "monitoring"
        const val KEY_MONITORING = "wasMonitoring"
        const val KEY_CAMERA = "cameraId"
        const val KEY_BOOT_COUNT = "bootCount"
        const val KEY_HEARTBEAT = "heartbeatMs"
        const val KEY_STARTED = "startedMs"
        const val KEY_DEATHS = "deathsInRow"
        const val KEY_CRASHES = "crashesInRow"
        const val KEY_OUTAGE_SINCE = "outageSinceMs"
        const val KEY_OUTAGE_DETECTED = "outageDetectedMs"
        const val KEY_OUTAGE_CAUSE = "outageCause"
        const val KEY_INTERRUPTION_ALARM = "interruptionAlarm"
        const val KEY_ENDED_ACKNOWLEDGED = "endedAcknowledged"
        const val UNKNOWN = -1
    }
}
