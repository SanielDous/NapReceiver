package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import io.github.sanieldous.napreceiver.core.resume.RunRecord

/**
 * Section 14.3: remembers that monitoring was switched on and nobody switched it off. The service
 * sets it at a start and takes it away when the user stops monitoring or a start fails for good.
 * Whatever ends monitoring without that, a restart of the phone above all, leaves it standing.
 *
 * F41: for a run that is going on it also keeps the start of the phone it belongs to, the camera,
 * a sign of life the service writes every few seconds, when the process that monitors started,
 * and how often in a row the run died soon after a start. That tells a process that starts later whether, when and for how long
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

    /** The stored camera of the run, empty for a start without one (debug screen, tests). */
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

    /** The run goes on after the death of its process, with the deaths in a row counted so far. */
    fun resumed(deathsInRow: Int, crashesInRow: Int, nowMs: Long) {
        preferences.edit()
            .putInt(KEY_DEATHS, deathsInRow)
            .putInt(KEY_CRASHES, crashesInRow)
            .putLong(KEY_HEARTBEAT, nowMs)
            .putLong(KEY_STARTED, nowMs)
            .apply()
    }

    /**
     * The sign of life of the running service, every 5 seconds (N7). SharedPreferences writes the
     * whole small file (well under 1 KB) on a background thread and syncs it: about 720 writes an
     * hour, next to a stream that keeps processor and network awake anyway.
     */
    fun heartbeat(nowMs: Long) {
        preferences.edit().putLong(KEY_HEARTBEAT, nowMs).apply()
    }

    fun record(): RunRecord = RunRecord(
        running = wasMonitoring,
        bootCount = preferences.getInt(KEY_BOOT_COUNT, UNKNOWN).takeIf { it != UNKNOWN },
        heartbeatMs = preferences.getLong(KEY_HEARTBEAT, 0),
        startedMs = preferences.getLong(KEY_STARTED, 0),
        deathsInRow = preferences.getInt(KEY_DEATHS, 0),
        crashesInRow = preferences.getInt(KEY_CRASHES, 0),
    )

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
        const val UNKNOWN = -1
    }
}
