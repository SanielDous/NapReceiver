package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Section 14.3: remembers that monitoring was switched on and nobody switched it off. The service
 * sets it at a start and takes it away when the user stops monitoring or a start fails for good.
 * Whatever ends monitoring without that, a restart of the phone above all, leaves it standing.
 *
 * It is no setting: it has a file of its own and is not part of a settings file (S7).
 */
class MonitoringMarker(context: Context) {

    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    var wasMonitoring: Boolean
        get() = preferences.getBoolean(KEY_MONITORING, false)
        set(value) {
            if (value != wasMonitoring) preferences.edit().putBoolean(KEY_MONITORING, value).apply()
        }

    private companion object {
        const val PREFERENCES = "monitoring"
        const val KEY_MONITORING = "wasMonitoring"
    }
}
