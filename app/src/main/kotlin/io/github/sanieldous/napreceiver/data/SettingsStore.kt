package io.github.sanieldous.napreceiver.data

import android.content.Context
import android.content.SharedPreferences
import io.github.sanieldous.napreceiver.core.settings.AppSettings
import io.github.sanieldous.napreceiver.core.settings.StoredSettings
import io.github.sanieldous.napreceiver.playback.AlarmToneCache

/**
 * The settings of the app (spec section 14), kept on the device. Reading never fails: whatever
 * cannot be read becomes the default, and numbers are forced into their limits (S2, S5). Each save
 * writes every value and the version of the store ([StoredSettings], issue #267).
 */
class SettingsStore(context: Context, preferencesName: String = DEFAULT_PREFERENCES) {

    private val appContext = context.applicationContext
    private val ofTheApp = preferencesName == DEFAULT_PREFERENCES
    private val preferences: SharedPreferences =
        appContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    fun load(): AppSettings =
        StoredSettings.read(preferences.all.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toMap())

    fun save(settings: AppSettings) {
        preferences.edit().apply {
            clear()
            StoredSettings.write(settings).forEach { (key, value) -> putString(key, value) }
        }.apply()
        // F23, issue #292: a newly chosen alarm sound is decoded now, in the background, so that the
        // next alarm and the test alarm (O12) play it on the app's own output. Nothing happens when
        // the sound stays the same.
        if (ofTheApp) AlarmToneCache.prepare(appContext, settings.alarmSoundUri)
    }

    /**
     * Calls [changed] on the main thread when settings are saved, possibly several times for one
     * save: Android reports the clearing a save begins with, and each key it counts as changed.
     * Callers that reload should coalesce the calls. Keep the result for [stopListening]: Android
     * holds it only weakly.
     */
    fun listen(changed: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> changed() }
            .also(preferences::registerOnSharedPreferenceChangeListener)

    fun stopListening(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private companion object {
        const val DEFAULT_PREFERENCES = "settings"
    }
}
