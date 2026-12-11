package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.os.Process
import android.os.SystemClock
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
    private const val UNKNOWN = -1
    private const val APP_PACKAGE = "io.github.sanieldous.napreceiver"

    @Volatile
    private var installed = false

    /** Puts the note in front of the handler that is set; once per process. */
    @Synchronized
    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Whatever happens here, the process must still end the way Android ends it.
            runCatching { write(appContext, CrashLine.of(error, APP_PACKAGE)) }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                Process.killProcess(Process.myPid())
                exitProcess(EXIT_CRASH)
            }
        }
    }

    /** Reads the note and removes it, so that it is told once. */
    fun take(context: Context): Note? {
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val line = preferences.getString(KEY_LINE, null) ?: return null
        val note = Note(
            line = line,
            atMs = preferences.getLong(KEY_AT, 0),
            bootCount = preferences.getInt(KEY_BOOT_COUNT, UNKNOWN).takeIf { it != UNKNOWN },
        )
        preferences.edit().clear().apply()
        return note
    }

    private fun write(context: Context, line: String) {
        // commit, not apply: the process ends right after this.
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
            .putString(KEY_LINE, line)
            .putLong(KEY_AT, SystemClock.elapsedRealtime())
            .putInt(KEY_BOOT_COUNT, MonitoringMarker(context).bootCount() ?: UNKNOWN)
            .commit()
    }

    private const val EXIT_CRASH = 10
}
