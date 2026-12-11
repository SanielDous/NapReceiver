package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.content.SharedPreferences

/**
 * O8: remembers that the guided first start was gone through to its end. Until then it opens by
 * itself as long as no camera is stored.
 *
 * It is no setting: it has a file of its own and is not part of a settings file (S7).
 */
class SetupMarker(context: Context) {

    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    var finished: Boolean
        get() = preferences.getBoolean(KEY_FINISHED, false)
        set(value) {
            preferences.edit().putBoolean(KEY_FINISHED, value).apply()
        }

    private companion object {
        const val PREFERENCES = "setup"
        const val KEY_FINISHED = "finished"
    }
}
