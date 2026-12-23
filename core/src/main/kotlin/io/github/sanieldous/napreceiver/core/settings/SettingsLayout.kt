package io.github.sanieldous.napreceiver.core.settings

import java.text.Normalizer
import java.util.Locale

/**
 * S3, issue #114 (settings A): the categories of the settings, in the order of their list. Each
 * opens its own page.
 */
public enum class SettingsCategory { ALARM, SOUND, WARNINGS, DISPLAY, CONNECTION, DIAGNOSTICS, FILE }

/**
 * S3, issue #114: every row of the settings, where it stands and what it changes. The one list the
 * category list, the pages and the search are built from, so that nothing can be missing from one
 * of them. Within a category the order is the order on its page; [advanced] rows stand under
 * "Advanced" at the end of the page. A row without a [category] stands on the list itself.
 *
 * [controls] names the fields of [AppSettings] the row changes; a row that only acts (the test
 * alarm, the rows of the log, the settings file) changes none.
 */
public enum class SettingsItem(
    public val category: SettingsCategory?,
    public val controls: Set<String> = emptySet(),
    public val advanced: Boolean = false,
) {
    GRACE(SettingsCategory.ALARM, setOf("gracePeriodSeconds")),
    ALARM_SOUND(SettingsCategory.ALARM, setOf("alarmSoundUri")),
    // O12: right under the sound, to hear what was chosen.
    TEST_ALARM(SettingsCategory.ALARM),
    VIBRATION(SettingsCategory.ALARM, setOf("alarmVibration")),
    ALARM_MAXIMUM(SettingsCategory.ALARM, setOf("alarmVolume")),
    DETECTION(SettingsCategory.ALARM, setOf("detectionTimeSeconds"), advanced = true),
    SILENCE_ON_RECONNECT(SettingsCategory.ALARM, setOf("silenceAlarmOnReconnect"), advanced = true),
    RAMP(SettingsCategory.ALARM, setOf("alarmRampSeconds"), advanced = true),
    REPEAT(SettingsCategory.ALARM, setOf("alarmRepeatMinutes"), advanced = true),
    RECONNECT_DELAY(SettingsCategory.ALARM, setOf("maxReconnectDelaySeconds"), advanced = true),

    CALL_QUIETER(SettingsCategory.SOUND, setOf("callBehavior")),
    NOISE_VIBRATION(SettingsCategory.SOUND, setOf("noiseVibration")),
    SILENCE_HINT(SettingsCategory.SOUND, setOf("silenceHintMinutes")),

    BATTERY_WARNING(SettingsCategory.WARNINGS, setOf("lowBatteryPercent")),
    ALARM_VOLUME_WARNING(SettingsCategory.WARNINGS, setOf("warnOnLowAlarmVolume")),
    VOLUME_WARNING(SettingsCategory.WARNINGS, setOf("lowMediaVolumePercent")),
    BLUETOOTH_WARNING(SettingsCategory.WARNINGS, setOf("warnOnBluetoothOutput")),

    THEME(SettingsCategory.DISPLAY, setOf("theme")),
    KEEP_SCREEN_ON(SettingsCategory.DISPLAY, setOf("keepScreenOnWithVideo")),
    // F8a, issue #242: right under "keep the screen on", the other setting of the picture on screen.
    PICTURE_IN_PICTURE(SettingsCategory.DISPLAY, setOf("pictureInPicture")),
    LEVEL_IN_NOTIFICATION(SettingsCategory.DISPLAY, setOf("levelInNotification")),
    NOTIFICATION_PICTURE(SettingsCategory.DISPLAY, setOf("notificationPicture")),
    PICTURE_LOCK_SCREEN(SettingsCategory.DISPLAY, setOf("pictureOnLockScreen")),
    PICTURE_ZOOM(SettingsCategory.DISPLAY, setOf("pictureFollowsZoom")),
    START_AFTER_RESTART(SettingsCategory.DISPLAY, setOf("startAfterBoot")),

    // N4a, issue #131: a page of its own, which nobody opens by chance; nothing else stands there,
    // so the row is not folded under "Advanced" as well. Switching it on asks first (S5).
    VPN_OVER_MOBILE_DATA(SettingsCategory.CONNECTION, setOf("vpnOverMobileData")),

    // Issue #142: see, share, save and clear the log here; the debug screen is gone.
    LOG_VIEW(SettingsCategory.DIAGNOSTICS),
    LOG_SHARE(SettingsCategory.DIAGNOSTICS),
    LOG_SAVE(SettingsCategory.DIAGNOSTICS),
    LOG_CLEAR(SettingsCategory.DIAGNOSTICS),
    // The newest part as text, to paste somewhere; the file holds all of it.
    SHARE_LOG(SettingsCategory.DIAGNOSTICS, advanced = true),
    DIAGNOSTIC_LOG(SettingsCategory.DIAGNOSTICS, setOf("diagnosticLog"), advanced = true),
    // F5a, issue #140: the kill switch of the RTP wrap guard. Not stored; on with each start of the app.
    RTP_WRAP_GUARD(SettingsCategory.DIAGNOSTICS, advanced = true),
    // F5b, issue #150: the kill switch of the renewal after 12 hours. Not stored; on with each start of the app.
    SESSION_RENEWAL(SettingsCategory.DIAGNOSTICS, advanced = true),

    EXPORT(SettingsCategory.FILE),
    IMPORT(SettingsCategory.FILE),
    RESET_ALL(SettingsCategory.FILE),

    SHOW_SETUP(null),
    SAFETY_NOTE(null),
    // G6: the pages of the project site, handed to the browser; the app itself never goes online (N4).
    PRIVACY_POLICY(null),
    LEGAL_NOTICE(null),
    // O2b, issue #262: the licences of the app and of its libraries, on a page in the app itself.
    LICENCES(null),
    ;

    public companion object {
        /** The rows of one category, in the order of its page. */
        public fun of(category: SettingsCategory): List<SettingsItem> = entries.filter { it.category == category }

        /**
         * Fields of [AppSettings] without a row: "Ton anderer Apps" (14.2) does nothing yet and
         * appears together with its function.
         */
        public val NOT_SHOWN: Set<String> = setOf("otherAudioBehavior")
    }
}

/**
 * Issue #114: the search over all settings. It looks at the words a row shows (its title and the
 * text under it) in the language of the app, so it finds what the user reads.
 */
public object SettingsSearch {

    /**
     * The rows whose words hold every word of [query], those found in their title first, each in
     * the order of the settings. Case, accents and umlauts do not count; an empty query finds nothing.
     */
    public fun find(query: String, words: (SettingsItem) -> SearchWords): List<SettingsItem> {
        val parts = normalized(query).split(' ').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()
        val found = SettingsItem.entries.mapNotNull { item ->
            val text = words(item)
            val title = normalized(text.title)
            val all = title + " " + normalized(text.more.joinToString(" "))
            when {
                parts.all { it in title } -> item to 0
                parts.all { it in all } -> item to 1
                else -> null
            }
        }
        return found.sortedBy { it.second }.map { it.first }
    }

    private fun normalized(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace("ß", "ss")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
}

/** What a row of the settings shows: its title, and the other texts that belong to it. */
public data class SearchWords(val title: String, val more: List<String> = emptyList())
