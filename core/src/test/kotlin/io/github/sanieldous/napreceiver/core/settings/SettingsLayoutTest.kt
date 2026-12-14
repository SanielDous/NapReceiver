package io.github.sanieldous.napreceiver.core.settings

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsLayoutTest {

    private val fields = AppSettings::class.java.declaredFields
        .filter { !Modifier.isStatic(it.modifiers) }
        .map { it.name }
        .toSet()

    /** Every setting of the model has exactly one row, and every row changes a real setting. */
    @Test
    fun `every setting stands in exactly one row`() {
        val controlled = SettingsItem.entries.flatMap { it.controls }
        assertEquals(controlled.size, controlled.toSet().size, "a setting in two rows: $controlled")
        assertEquals(fields - SettingsItem.NOT_SHOWN, controlled.toSet())
        assertTrue(SettingsItem.NOT_SHOWN.all { it in fields })
    }

    /** A setting stands in a category, never on the list itself; the pages stay short (Android's guidelines). */
    @Test
    fun `every setting stands in one category and the pages stay short`() {
        for (item in SettingsItem.entries.filter { it.controls.isNotEmpty() }) {
            assertTrue(item.category != null, "$item has no category")
        }
        for (category in SettingsCategory.entries) {
            val rows = SettingsItem.of(category)
            assertTrue(rows.isNotEmpty(), "$category is empty")
            assertTrue(rows.size <= 12, "$category has ${rows.size} rows")
            // "Advanced" is the end of the page.
            assertEquals(rows.sortedBy { it.advanced }, rows, "$category")
        }
    }

    /** The search index holds every row: each can be found by its own title, and nothing twice. */
    @Test
    fun `every row can be found by its title`() {
        val words = { item: SettingsItem -> SearchWords(item.name.replace('_', ' ') + " title", listOf("text of ${item.name}")) }
        for (item in SettingsItem.entries) {
            val found = SettingsSearch.find(item.name.replace('_', ' '), words)
            assertTrue(item in found, "$item")
            assertEquals(found.size, found.toSet().size)
        }
    }

    @Test
    fun `the search ignores case and accents and puts titles first`() {
        val words = { item: SettingsItem ->
            when (item) {
                SettingsItem.VOLUME_WARNING -> SearchWords("Warnen bei leiser Medienlautstärke", listOf("Vor dem Start."))
                SettingsItem.ALARM_MAXIMUM -> SearchWords("Alarm immer voll laut", listOf("Die Alarmlautstärke des Handys"))
                else -> SearchWords(item.name)
            }
        }
        assertEquals(
            listOf(SettingsItem.VOLUME_WARNING, SettingsItem.ALARM_MAXIMUM),
            SettingsSearch.find("LAUTSTARKE", words),
        )
        assertEquals(listOf(SettingsItem.VOLUME_WARNING), SettingsSearch.find("medien  start", words))
        assertEquals(emptyList(), SettingsSearch.find("  ", words))
        assertEquals(emptyList(), SettingsSearch.find("nothing like it", words))
    }
}
