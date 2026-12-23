package io.github.sanieldous.napreceiver.core.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StoredSettingsTest {

    /** What the store of version 1 held after any save with the defaults of then: every key, picture-in-picture off. */
    private val savedByVersion1 = SettingsCodec.toMap(AppSettings(gracePeriodSeconds = 45, pictureInPicture = false))

    @Test
    fun `a fresh install has picture-in-picture on`() {
        assertEquals(AppSettings(), StoredSettings.read(emptyMap()))
        assertTrue(StoredSettings.read(emptyMap()).pictureInPicture)
    }

    @Test
    fun `a store of version 1 gets the new default unless it holds on`() {
        // Issue #267: "false" was written at every save, chosen or not; it gives way to the new default.
        val read = StoredSettings.read(savedByVersion1)
        assertTrue(read.pictureInPicture)
        assertEquals(45, read.gracePeriodSeconds, "the other values stay")
        // Only the user can have switched it on: that stays.
        assertTrue(StoredSettings.read(savedByVersion1 + ("pictureInPicture" to "true")).pictureInPicture)
        // A store from before the setting existed has no key for it.
        assertTrue(StoredSettings.read(savedByVersion1 - "pictureInPicture").pictureInPicture)
    }

    @Test
    fun `a choice stored by version 2 stays, off as well as on`() {
        val off = AppSettings(pictureInPicture = false)
        assertEquals(off, StoredSettings.read(StoredSettings.write(off)))
        assertFalse(StoredSettings.read(StoredSettings.write(off)).pictureInPicture)
        val on = AppSettings(gracePeriodSeconds = 45)
        assertEquals(on, StoredSettings.read(StoredSettings.write(on)))
    }

    @Test
    fun `the store writes its version and every value`() {
        val written = StoredSettings.write(AppSettings())
        assertEquals("2", written[StoredSettings.VERSION_KEY])
        assertEquals(SettingsCodec.toMap(AppSettings()), written - StoredSettings.VERSION_KEY)
        assertEquals("true", written["pictureInPicture"])
    }

    @Test
    fun `the version is no setting and never goes into the settings file`() {
        val text = SettingsFile.write(SettingsFileContent(StoredSettings.read(StoredSettings.write(AppSettings())), emptyList()))
        assertFalse(StoredSettings.VERSION_KEY in text, text)
    }
}
