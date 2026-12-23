package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.content.SharedPreferences

/**
 * O8, N5a, issue #261 (7): remembers which permissions the app has asked Android for on this
 * installation, for [io.github.sanieldous.napreceiver.core.start.PermissionAnswer]. Android itself
 * does not say whether a request is the first one.
 *
 * It is no setting: it has a file of its own and is not part of a settings file (S7).
 */
class PermissionMemory(context: Context) {

    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun askedBefore(permission: String): Boolean = preferences.getBoolean(permission, false)

    fun noteAsked(permission: String) {
        if (!askedBefore(permission)) preferences.edit().putBoolean(permission, true).apply()
    }

    private companion object {
        const val PREFERENCES = "permissions_asked"
    }
}
