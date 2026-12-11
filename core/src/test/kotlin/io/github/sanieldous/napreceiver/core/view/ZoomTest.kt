package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ZoomTest {

    private val width = 1600f
    private val height = 900f

    @Test
    fun `the picture starts unzoomed`() {
        assertFalse(Zoom().isZoomed)
    }

    @Test
    fun `zooming is limited at both ends`() {
        assertEquals(1f, Zoom().changedBy(0.5f, 0f, 0f, width, height).scale)
        assertEquals(Zoom.MAX_SCALE, Zoom().changedBy(100f, 0f, 0f, width, height).scale)
        assertTrue(Zoom().changedBy(2f, 0f, 0f, width, height).isZoomed)
    }

    @Test
    fun `an unzoomed picture cannot be moved`() {
        assertEquals(Zoom(), Zoom().changedBy(1f, 300f, -200f, width, height))
    }

    @Test
    fun `a zoomed picture moves only as far as it still fills the area`() {
        val zoomed = Zoom().changedBy(2f, 0f, 0f, width, height)
        val moved = zoomed.changedBy(1f, 5000f, -5000f, width, height)
        assertEquals(800f, moved.offsetX)
        assertEquals(-450f, moved.offsetY)
        assertEquals(100f, zoomed.changedBy(1f, 100f, 0f, width, height).offsetX)
    }

    @Test
    fun `zooming out brings the picture back into the area`() {
        val moved = Zoom().changedBy(4f, 0f, 0f, width, height).changedBy(1f, 2400f, 1350f, width, height)
        val back = moved.changedBy(0.25f, 0f, 0f, width, height)
        assertEquals(Zoom(), back)
    }

    @Test
    fun `the offset grows with the picture`() {
        val start = Zoom(scale = 2f, offsetX = 100f, offsetY = -50f)
        val closer = start.changedBy(2f, 0f, 0f, width, height)
        assertEquals(Zoom(scale = 4f, offsetX = 200f, offsetY = -100f), closer)
    }

    @Test
    fun `values that are no numbers change nothing`() {
        val start = Zoom(scale = 2f, offsetX = 10f, offsetY = 10f)
        assertEquals(start, start.changedBy(Float.NaN, Float.NaN, Float.POSITIVE_INFINITY, width, height))
        assertEquals(start, start.changedBy(0f, 0f, 0f, width, height))
        assertEquals(start, start.changedBy(-1f, 0f, 0f, width, height))
    }
}
