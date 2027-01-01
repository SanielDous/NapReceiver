package io.github.sanieldous.napreceiver.core.alarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AlarmToneNoteTest {

    @Test
    fun `a tone that plays needs no sentence, whatever the volume says`() {
        assertNull(AlarmToneNote.of(toneMissing = false, volumeZero = false, silencedByMode = false))
        // The volume alone says nothing while no check found the tone missing.
        assertNull(AlarmToneNote.of(toneMissing = false, volumeZero = true, silencedByMode = false))
    }

    @Test
    fun `a missing tone is said, with the volume as its reason where it is at zero`() {
        assertEquals(AlarmToneNote.NOT_PLAYING, AlarmToneNote.of(toneMissing = true, volumeZero = false, silencedByMode = false))
        assertEquals(AlarmToneNote.VOLUME_ZERO, AlarmToneNote.of(toneMissing = true, volumeZero = true, silencedByMode = false))
    }

    @Test
    fun `a mode that silences alarms comes first, also before a check found the tone missing`() {
        for (missing in listOf(false, true)) {
            for (volumeZero in listOf(false, true)) {
                assertEquals(
                    AlarmToneNote.SILENCED_BY_MODE,
                    AlarmToneNote.of(toneMissing = missing, volumeZero = volumeZero, silencedByMode = true),
                    "missing=$missing, volumeZero=$volumeZero",
                )
            }
        }
    }
}
