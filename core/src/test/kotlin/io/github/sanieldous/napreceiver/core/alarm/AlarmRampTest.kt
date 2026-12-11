package io.github.sanieldous.napreceiver.core.alarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AlarmRampTest {

    @Test
    fun `without a ramp the alarm is at full volume at once`() {
        assertEquals(1f, AlarmRamp.volumeAt(0, null))
        assertEquals(1f, AlarmRamp.volumeAt(0, 0))
    }

    @Test
    fun `the alarm is audible from the start and full when the ramp is over`() {
        assertEquals(AlarmRamp.START, AlarmRamp.volumeAt(0, 5))
        assertTrue(AlarmRamp.START >= 0.3f)
        assertEquals(1f, AlarmRamp.volumeAt(5_000, 5))
        assertEquals(1f, AlarmRamp.volumeAt(60_000, 5))
        assertEquals(AlarmRamp.START, AlarmRamp.volumeAt(-100, 5))
    }

    @Test
    fun `the volume only grows`() {
        val steps = (0..30_000L step 250).map { AlarmRamp.volumeAt(it, 30) }
        assertTrue(steps.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(0.65f, AlarmRamp.volumeAt(15_000, 30), 0.001f)
    }
}
