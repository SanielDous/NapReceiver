package io.github.sanieldous.napreceiver.core.settings

/**
 * The settings of the app as the device stores them (S8): the values of [SettingsCodec] and the
 * version of the store. The store writes every value at each save, so a value that is stored was
 * either chosen by the user or was the default when some other setting was saved; a key that is
 * missing takes the default of today.
 *
 * Version 2 (issue #267): picture-in-picture is on by default (F8a). A store of version 1 holds
 * "false" for it whenever anything was saved, chosen or not, and the two cannot be told apart; so
 * only an "on" stays, which only the user can have set, and everyone else gets the new default.
 * A store without a version is one of version 1, or empty.
 */
public object StoredSettings {

    /** The key of the version; not a setting, and never in the settings file (S7). */
    public const val VERSION_KEY: String = "storeVersion"

    public const val VERSION: Int = 2

    /** The settings of what is stored, after the changes of every newer version. */
    public fun read(stored: Map<String, String>): AppSettings = SettingsCodec.fromMap(migrated(stored))

    /** What to store for [settings]: every value, forced into its limits, and the version. */
    public fun write(settings: AppSettings): Map<String, String> =
        SettingsCodec.toMap(settings.coerced()) + (VERSION_KEY to VERSION.toString())

    internal fun migrated(stored: Map<String, String>): Map<String, String> {
        val version = stored[VERSION_KEY]?.trim()?.toIntOrNull() ?: 1
        var map = stored - VERSION_KEY
        if (version < 2 && map[PICTURE_IN_PICTURE]?.trim() != "true") map = map - PICTURE_IN_PICTURE
        return map
    }

    private const val PICTURE_IN_PICTURE = "pictureInPicture"
}
