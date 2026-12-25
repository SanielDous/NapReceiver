package io.github.sanieldous.napreceiver.core.view

import io.github.sanieldous.napreceiver.core.audio.Hearing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StatusLineTest {

    @Test
    fun `while connected, what is heard comes first, then battery, silence hint and level`() {
        val parts = StatusLine.parts(
            cause = "",
            hearing = "volume zero",
            vibrates = "vibrates on a noise",
            battery = "Battery 12 %",
            silenceHint = "quiet for 30 min",
            level = "Sound ▮▯▯▯▯",
        )
        assertEquals(listOf("volume zero", "vibrates on a noise", "Battery 12 %", "quiet for 30 min", "Sound ▮▯▯▯▯"), parts)
        assertEquals("volume zero · vibrates on a noise · Battery 12 % · quiet for 30 min · Sound ▮▯▯▯▯", StatusLine.join(parts))
    }

    @Test
    fun `the silence hint stands in the line as it is given, the short one`() {
        val parts = StatusLine.parts(cause = "", hearing = "", vibrates = "", battery = "", silenceHint = "quiet for 30 min", level = "Sound ▮▯▯▯▯")
        assertEquals(listOf("quiet for 30 min", "Sound ▮▯▯▯▯"), parts)
    }

    @Test
    fun `the vibration is only said behind a reason why the monitor is not heard`() {
        val parts = StatusLine.parts(cause = "", hearing = "", vibrates = "vibrates on a noise", battery = "", silenceHint = "", level = "")
        assertEquals(emptyList(), parts)
    }

    @Test
    fun `during an outage the cause leads and the hint and the level are left out`() {
        val parts = StatusLine.parts(
            cause = "No data from the camera",
            hearing = "muted",
            vibrates = "",
            battery = "Battery 12 %",
            silenceHint = "quiet for 30 min",
            level = "Sound ▮▯▯▯▯",
        )
        assertEquals(listOf("No data from the camera", "muted", "Battery 12 %"), parts)
    }

    @Test
    fun `while connected, the state names every reason why the monitor is not heard`() {
        Hearing.entries.filter { it != Hearing.HEARD }.forEach { hearing ->
            assertTrue(StatusLine.hearingInTitle(connected = true, hearing = hearing), "$hearing")
        }
        assertFalse(StatusLine.hearingInTitle(connected = true, hearing = Hearing.HEARD))
    }

    @Test
    fun `outside a working connection the state names the connection and the hearing stays below`() {
        Hearing.entries.forEach { hearing ->
            assertFalse(StatusLine.hearingInTitle(connected = false, hearing = hearing), "$hearing")
        }
    }

    @Test
    fun `a reason in the state is not said again below it, but the vibration is`() {
        val parts = StatusLine.parts(
            cause = "",
            hearing = "muted",
            vibrates = "vibrates on a noise",
            battery = "Battery 12 %",
            silenceHint = "quiet for 30 min",
            level = "Sound ▮▯▯▯▯",
            hearingInTitle = true,
        )
        assertEquals(listOf("vibrates on a noise", "Battery 12 %", "quiet for 30 min", "Sound ▮▯▯▯▯"), parts)
    }

    @Test
    fun `a reason in the state without a vibration leaves the line to the rest`() {
        val parts = StatusLine.parts(
            cause = "",
            hearing = "volume zero",
            vibrates = "",
            battery = "",
            silenceHint = "",
            level = "Sound ▮▯▯▯▯",
            hearingInTitle = true,
        )
        assertEquals(listOf("Sound ▮▯▯▯▯"), parts)
    }

    @Test
    fun `the time of the picture stands last, and never beside an outage`() {
        val connected = StatusLine.parts(
            cause = "",
            hearing = "",
            vibrates = "",
            battery = "Battery 12 %",
            silenceHint = "",
            level = "Sound ▮▯▯▯▯",
            picture = "picture from 21:14",
        )
        assertEquals(listOf("Battery 12 %", "Sound ▮▯▯▯▯", "picture from 21:14"), connected)
        val outage = StatusLine.parts(
            cause = "No data from the camera",
            hearing = "",
            vibrates = "",
            battery = "",
            silenceHint = "",
            level = "",
            picture = "picture from 21:14",
        )
        assertEquals(listOf("No data from the camera"), outage)
    }

    @Test
    fun `the main stream in place of the background stream is said behind the silence hint, never beside an outage`() {
        val connected = StatusLine.parts(
            cause = "",
            hearing = "",
            vibrates = "",
            battery = "Battery 12 %",
            silenceHint = "quiet for 30 min",
            level = "Sound ▮▯▯▯▯",
            stream = "main stream in use",
        )
        assertEquals(listOf("Battery 12 %", "quiet for 30 min", "main stream in use", "Sound ▮▯▯▯▯"), connected)
        val outage = StatusLine.parts(
            cause = "No data from the camera",
            hearing = "",
            vibrates = "",
            battery = "",
            silenceHint = "",
            level = "",
            stream = "main stream in use",
        )
        assertEquals(listOf("No data from the camera"), outage)
        // Nor while the stream is not connected yet, as during a change of mode that waits for sound.
        val switching = StatusLine.parts(
            cause = "",
            hearing = "",
            vibrates = "",
            battery = "Battery 12 %",
            silenceHint = "",
            level = "",
            stream = "main stream in use",
            connected = false,
        )
        assertEquals(listOf("Battery 12 %"), switching)
    }

    /** N3, issue #348: the sound delay stands behind the stream, beside a working connection only. */
    @Test
    fun `the sound delay stands behind the stream, and not during an outage or a change`() {
        fun parts(cause: String = "", connected: Boolean = true) = StatusLine.parts(
            cause = cause,
            hearing = "",
            vibrates = "",
            battery = "Battery 12 %",
            silenceHint = "",
            level = "Sound ▮▯▯▯▯",
            stream = "main stream in use",
            connected = connected,
            delay = "sound a few seconds late",
        )
        assertEquals(listOf("Battery 12 %", "main stream in use", "sound a few seconds late", "Sound ▮▯▯▯▯"), parts())
        assertEquals(listOf("No data from the camera", "Battery 12 %"), parts(cause = "No data from the camera"))
        assertEquals(listOf("Battery 12 %", "Sound ▮▯▯▯▯"), parts(connected = false))
    }

    @Test
    fun `notes about the phone stand behind what is heard and before the battery, also during an outage`() {
        val notes = listOf("Do not disturb: alarm silent", "sound on Bluetooth")
        val connected = StatusLine.parts(
            cause = "",
            hearing = "",
            vibrates = "vibrates on a noise",
            battery = "Battery 12 %",
            silenceHint = "quiet for 30 min",
            level = "Sound ▮▯▯▯▯",
            notes = notes,
        )
        assertEquals(listOf("Do not disturb: alarm silent", "sound on Bluetooth", "Battery 12 %", "quiet for 30 min", "Sound ▮▯▯▯▯"), connected)
        // A mode that silences the alarm drops the noise vibration too, so the service promises none
        // beside this note (review of #284, M1).
        val zero = StatusLine.parts(
            cause = "",
            hearing = "volume zero",
            vibrates = "",
            battery = "",
            silenceHint = "",
            level = "",
            hearingInTitle = true,
            notes = notes.take(1),
        )
        assertEquals(listOf("Do not disturb: alarm silent"), zero)
        val outage = StatusLine.parts(
            cause = "No data from the camera",
            hearing = "muted",
            vibrates = "",
            battery = "Battery 12 %",
            silenceHint = "quiet for 30 min",
            level = "Sound ▮▯▯▯▯",
            notes = notes.take(1),
        )
        assertEquals(listOf("No data from the camera", "muted", "Do not disturb: alarm silent", "Battery 12 %"), outage)
    }

    @Test
    fun `nothing to say gives an empty line`() {
        assertEquals("", StatusLine.join(StatusLine.parts("", "", "", "", "", "")))
    }
}
