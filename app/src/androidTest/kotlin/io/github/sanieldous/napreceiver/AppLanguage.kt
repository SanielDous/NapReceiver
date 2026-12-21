package io.github.sanieldous.napreceiver

import android.app.LocaleManager
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale

/**
 * Issue #230: the language chosen for the app alone, as under Settings -> Apps -> App languages,
 * for the tests. Every setter waits until the app's own resources speak the language, so that no
 * later step, and no later test of the shard, reads the one before.
 */
internal object AppLanguage {

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager: LocaleManager get() = context.getSystemService(LocaleManager::class.java)

    /** The tags of [BuildConfig.APP_LANGUAGES], such as "de" and "en". */
    val all: List<String> get() = BuildConfig.APP_LANGUAGES.split(',')

    /** The phone's own language. Resources.getSystem() of this process follows the app's choice. */
    val system: Locale get() = manager.systemLocales[0]

    /** The languages of the app that are not the phone's. */
    fun others(): List<Locale> = all.map(Locale::forLanguageTag).filter { it.language != system.language }

    /** Chooses [locale] for the app alone and waits until the app speaks it. */
    fun use(locale: Locale) = set(LocaleList(locale), locale.language)

    /** Takes the choice back: the app speaks the phone's language again, once this returns. */
    fun reset() = set(LocaleList.getEmptyLocaleList(), system.language)

    /** The texts of the app in [locale], whatever the app speaks now. */
    fun words(locale: Locale): Resources {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(configuration).resources
    }

    /** The name Android shows for a channel of the app, in its own settings. */
    fun channelName(id: String): String =
        context.getSystemService(NotificationManager::class.java).getNotificationChannel(id)?.name?.toString().orEmpty()

    /** The language the app speaks now. */
    fun spoken(): String = context.resources.configuration.locales[0].language

    private fun set(locales: LocaleList, language: String) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { manager.applicationLocales = locales }
        val deadline = SystemClock.elapsedRealtime() + LANGUAGE_MS
        while (spoken() != language) {
            if (SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("Timed out after $LANGUAGE_MS ms waiting until the app speaks $language; it speaks ${spoken()}")
            }
            SystemClock.sleep(POLL_MS)
        }
    }

    private const val LANGUAGE_MS = 10_000L
    private const val POLL_MS = 50L
}
