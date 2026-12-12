package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals

class ElapsedTimeTest {

    @Test
    fun `below a minute only seconds are shown`() {
        assertEquals(ElapsedTime.Seconds(0), ElapsedTime.of(0))
        assertEquals(ElapsedTime.Seconds(45), ElapsedTime.of(45))
        assertEquals(ElapsedTime.Seconds(59), ElapsedTime.of(59))
    }

    @Test
    fun `below an hour minutes and seconds are shown`() {
        assertEquals(ElapsedTime.Minutes(1, 0), ElapsedTime.of(60))
        assertEquals(ElapsedTime.Minutes(12, 34), ElapsedTime.of(754))
        assertEquals(ElapsedTime.Minutes(59, 59), ElapsedTime.of(3_599))
    }

    @Test
    fun `from an hour on hours and minutes are shown`() {
        assertEquals(ElapsedTime.Hours(1, 0), ElapsedTime.of(3_600))
        assertEquals(ElapsedTime.Hours(1, 0), ElapsedTime.of(3_659))
        assertEquals(ElapsedTime.Hours(2, 5), ElapsedTime.of(2 * 3_600 + 5 * 60 + 30))
        assertEquals(ElapsedTime.Hours(30, 0), ElapsedTime.of(30 * 3_600))
    }

    @Test
    fun `a negative count is no time at all`() {
        assertEquals(ElapsedTime.Seconds(0), ElapsedTime.of(-5))
    }
}
