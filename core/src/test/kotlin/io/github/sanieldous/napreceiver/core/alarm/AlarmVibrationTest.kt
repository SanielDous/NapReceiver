package io.github.sanieldous.napreceiver.core.alarm

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AlarmVibrationTest {

    private val vibration = AlarmVibration()

    @Test
    fun `with the setting on the vibration stays wanted while the tone plays, and no check starts it anew`() {
        assertTrue(vibration.started(settingOn = true, soundDoubtful = false))
        repeat(100) { assertFalse(vibration.toneChecked(playing = true), "the pattern is left alone") }
        assertTrue(vibration.wanted, "a mode that ends brings it back")
    }

    @Test
    fun `with the setting off and a tone that plays it is never wanted`() {
        assertFalse(vibration.started(settingOn = false, soundDoubtful = false))
        repeat(100) { assertFalse(vibration.toneChecked(playing = true)) }
        assertFalse(vibration.wanted)
    }

    @Test
    fun `a sound that may not be heard is wanted to vibrate also with the setting off`() {
        assertTrue(vibration.started(settingOn = false, soundDoubtful = true))
        assertFalse(vibration.toneChecked(playing = true))
        assertTrue(vibration.wanted)
    }

    @Test
    fun `a missing tone vibrates at every check, and stays wanted once the tone plays again`() {
        vibration.started(settingOn = false, soundDoubtful = false)
        assertTrue(vibration.toneChecked(playing = false))
        assertTrue(vibration.toneChecked(playing = false))
        assertFalse(vibration.toneChecked(playing = true))
        assertTrue(vibration.wanted)
    }

    @Test
    fun `nothing is wanted before an alarm and after its end, and the next alarm begins afresh`() {
        assertFalse(vibration.wanted)
        vibration.started(settingOn = true, soundDoubtful = false)
        vibration.ended()
        assertFalse(vibration.wanted)
        assertFalse(vibration.started(settingOn = false, soundDoubtful = false))
        assertFalse(vibration.wanted)
    }
}
