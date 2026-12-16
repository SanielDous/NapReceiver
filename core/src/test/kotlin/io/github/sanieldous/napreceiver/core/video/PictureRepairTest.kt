package io.github.sanieldous.napreceiver.core.video

import kotlin.test.Test
import kotlin.test.assertEquals

class PictureRepairTest {

    private val minute = 60_000L

    @Test
    fun `a picture that moves or is not shown needs nothing`() {
        val repair = PictureRepair()
        assertEquals(PictureRepairStep.NONE, repair.next(0, stoodMs = null, shownFrames = 10, allowed = true))
        assertEquals(PictureRepairStep.NONE, repair.next(1_000, stoodMs = 59_999, shownFrames = 10, allowed = true))
    }

    @Test
    fun `a picture that stood a minute gets a new connection`() {
        val repair = PictureRepair()
        assertEquals(PictureRepairStep.RECONNECT, repair.next(0, stoodMs = minute, shownFrames = 10, allowed = true))
    }

    @Test
    fun `never while a reconnect is not allowed, and then as soon as it is`() {
        val repair = PictureRepair()
        assertEquals(PictureRepairStep.NONE, repair.next(0, stoodMs = 5 * minute, shownFrames = 10, allowed = false))
        assertEquals(PictureRepairStep.RECONNECT, repair.next(1_000, stoodMs = 5 * minute, shownFrames = 10, allowed = true))
    }

    @Test
    fun `a reconnect that brought no frame is not repeated, and says so once`() {
        val repair = PictureRepair()
        assertEquals(PictureRepairStep.RECONNECT, repair.next(0, stoodMs = minute, shownFrames = 10, allowed = true))
        // The new session shows nothing either, for hours.
        assertEquals(PictureRepairStep.HELD, repair.next(70_000, stoodMs = minute, shownFrames = 10, allowed = true))
        var now = 71_000L
        while (now < 5 * 60 * minute) {
            assertEquals(PictureRepairStep.NONE, repair.next(now, stoodMs = now - 10_000, shownFrames = 10, allowed = true))
            now += 1_000
        }
    }

    @Test
    fun `once the picture moved again, the next stand may be reconnected, but not within ten minutes`() {
        val repair = PictureRepair()
        assertEquals(PictureRepairStep.RECONNECT, repair.next(0, stoodMs = minute, shownFrames = 10, allowed = true))
        // The reconnect brought frames; the picture stands again soon after.
        assertEquals(PictureRepairStep.NONE, repair.next(3 * minute, stoodMs = minute, shownFrames = 500, allowed = true))
        assertEquals(PictureRepairStep.NONE, repair.next(10 * minute - 1, stoodMs = 8 * minute, shownFrames = 500, allowed = true))
        assertEquals(PictureRepairStep.RECONNECT, repair.next(10 * minute, stoodMs = 8 * minute, shownFrames = 500, allowed = true))
    }

    @Test
    fun `a held repair is said again after the picture moved and stood once more`() {
        val repair = PictureRepair()
        repair.next(0, stoodMs = minute, shownFrames = 10, allowed = true)
        assertEquals(PictureRepairStep.HELD, repair.next(70_000, stoodMs = minute, shownFrames = 10, allowed = true))
        // Frames came, then a reconnect again after the gap, which brings nothing again.
        assertEquals(PictureRepairStep.RECONNECT, repair.next(20 * minute, stoodMs = minute, shownFrames = 20, allowed = true))
        assertEquals(PictureRepairStep.HELD, repair.next(22 * minute, stoodMs = minute, shownFrames = 20, allowed = true))
    }
}
