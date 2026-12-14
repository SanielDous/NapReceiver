package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals

class StateWordsTest {

    @Test
    fun `a state without a cause is the same everywhere`() {
        val words = StateWords("Receiving sound")
        assertEquals("", words.cause)
        assertEquals("Receiving sound", words.text)
        assertEquals("Receiving sound", words.spoken)
    }

    @Test
    fun `the card gets state and cause apart, the other surfaces their one text`() {
        val words = StateWords("Interrupted", "No data from the camera", "Interrupted: No data from the camera")
        assertEquals("Interrupted", words.headline)
        assertEquals("No data from the camera", words.cause)
        assertEquals("Interrupted: No data from the camera", words.text)
    }

    @Test
    fun `TalkBack hears state and cause once, in one announcement`() {
        assertEquals("Alarm. No data from the camera", StateWords("Alarm", "No data from the camera", "Alarm: No data from the camera").spoken)
    }

    @Test
    fun `off has no words`() {
        assertEquals("", StateWords.NONE.headline)
        assertEquals("", StateWords.NONE.text)
        assertEquals("", StateWords.NONE.spoken)
    }
}
