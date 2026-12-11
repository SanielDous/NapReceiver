package io.github.sanieldous.napreceiver.core.alarm

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AlarmSoundTest {

    @Test
    fun `the sounds of the phone are played`() {
        assertTrue(AlarmSound.isPlayable("content://media/internal/audio/media/123"))
        assertTrue(AlarmSound.isPlayable("content://media/internal/audio/media/123?title=Argon&canonical=1"))
        assertTrue(AlarmSound.isPlayable("content://0@media/external/audio/media/45"))
        assertTrue(AlarmSound.isPlayable("content://settings/system/alarm_alert"))
    }

    @Test
    fun `nothing else is played`() {
        assertFalse(AlarmSound.isPlayable(""))
        assertFalse(AlarmSound.isPlayable("http://example.org/alarm.mp3"))
        assertFalse(AlarmSound.isPlayable("file:///sdcard/alarm.mp3"))
        assertFalse(AlarmSound.isPlayable("content://com.example.files/alarm.mp3"))
        assertFalse(AlarmSound.isPlayable("content://media.example.org/alarm"))
        assertFalse(AlarmSound.isPlayable("content://evil@media/alarm"))
        assertFalse(AlarmSound.isPlayable("content://media"))
        assertFalse(AlarmSound.isPlayable("content://media/a b"))
    }
}
