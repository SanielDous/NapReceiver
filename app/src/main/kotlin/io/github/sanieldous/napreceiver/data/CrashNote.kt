package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import io.github.sanieldous.napreceiver.core.resume.CrashLine
import kotlin.system.exitProcess

/**
 * F43: the diagnostic log lives in memory and dies with the process. What a crash leaves behind
 * is one line in a small file of the app: the class of the exception and the first frame of the
 * app's own code, never the message, which could hold an address or credentials. A service that
 * Android starts again reads it, puts it into the log and says "after an error in the app".
 *
 * Nothing leaves the phone (N4). The handler of Android that ends the process stays in the chain.
 */
object CrashNote {

    /** The line, when it was written on the clock since the start of the phone, and that start. */
    data class Note(val line: String, val atMs: Long, val bootCount: Int?)

    private const val PREFERENCES = "crash"
    private const val KEY_LINE = "line"
    private const val KEY_AT = "atMs"
    private const val KEY_BOOT_COUNT = "bootCount"
    private const val KEY_TOLD = "told"
    private const val UNKNOWN = -1
    private const val APP_PACKAGE = "io.github.sanieldous.napreceiver"
    private const val EXIT_CRASH = 10

    @Volatile
    private var installed = false

    /**
     * Puts the note in front of the handler that is set; once per process. The file and the boot
     * count are fetched here, so that the dying thread only writes: no question to Android and no
     * second file.
     */
    @Synchronized
    fun install(context: Context) {
        if (installed) return
        installed = true
        val preferences = preferences(context)
        val bootCount = MonitoringMarker(context).bootCount() ?: UNKNOWN
        Thread.setDefaultUncaughtExceptionHandler(
            handler(Thread.getDefaultUncaughtExceptionHandler()) { error ->
                // commit, not apply: the process ends right after this.
                preferences.edit()
                    .putString(KEY_LINE, CrashLine.of(error, APP_PACKAGE))
                    .putLong(KEY_AT, SystemClock.elapsedRealtime())
                    .putInt(KEY_BOOT_COUNT, bootCount)
                    .putBoolean(KEY_TOLD, false)
                    .commit()
            },
        )
    }

    /** Writes the note and then hands the crash on, also when writing fails. */
    @VisibleForTesting
    fun handler(previous: Thread.UncaughtExceptionHandler?, write: (Throwable) -> Unit) =
        Thread.UncaughtExceptionHandler { thread, error ->
            try {
                write(error)
            } catch (ignored: Throwable) {
                // The note is a help; ending the process the way Android does is a must.
            } finally {
                if (previous != null) {
                    previous.uncaughtException(thread, error)
                } else {
                    Process.killProcess(Process.myPid())
                    exitProcess(EXIT_CRASH)
                }
            }
        }

    /**
     * Issue #316: the app ends its own process because its playback is wedged in the process. That
     * is noted like a crash, with the fixed [line] the app gives (no address, no name, no message
     * of an exception), so that the service Android starts again says "after an error in the app"
     * and counts it as a crash towards the loop of F41. commit: the process ends right after this.
     */
    fun noteEndOfProcess(context: Context, line: String, atMs: Long) {
        preferences(context).edit()
            .putString(KEY_LINE, line)
            .putLong(KEY_AT, atMs)
            .putInt(KEY_BOOT_COUNT, MonitoringMarker(context).bootCount() ?: UNKNOWN)
            .putBoolean(KEY_TOLD, false)
            .commit()
    }

    /**
     * The line of a crash not yet told to the log, for the app when it starts: a crash that no
     * restart followed is told as well. The note stays for a service that Android starts later,
     * which needs its time.
     */
    fun untold(context: Context): String? {
        val preferences = preferences(context)
        if (preferences.getBoolean(KEY_TOLD, false)) return null
        val line = preferences.getString(KEY_LINE, null) ?: return null
        preferences.edit().putBoolean(KEY_TOLD, true).apply()
        return line
    }

    /** Reads the note and removes it, so that it is told once. */
    fun take(context: Context): Note? {
        val preferences = preferences(context)
        val line = preferences.getString(KEY_LINE, null) ?: return null
        val note = Note(
            line = line,
            atMs = preferences.getLong(KEY_AT, 0),
            bootCount = preferences.getInt(KEY_BOOT_COUNT, UNKNOWN).takeIf { it != UNKNOWN },
        )
        preferences.edit().clear().apply()
        return note
    }

    private fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}
