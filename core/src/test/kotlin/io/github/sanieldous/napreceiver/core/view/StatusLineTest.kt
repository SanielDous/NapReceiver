package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals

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
    fun `nothing to say gives an empty line`() {
        assertEquals("", StatusLine.join(StatusLine.parts("", "", "", "", "", "")))
    }
}
