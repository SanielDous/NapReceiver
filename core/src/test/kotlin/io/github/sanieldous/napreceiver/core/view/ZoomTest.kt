package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

    @Test
    fun `a zoom nobody can see counts as none`() {
        val barely = Zoom(scale = 1.2f).changedBy(0.85f, 0f, 0f, width, height)
        assertEquals(Zoom(), barely)
        assertTrue(Zoom().changedBy(1.02f, 0f, 0f, width, height).isZoomed)
    }

    @Test
    fun `the point under the fingers stays where it is`() {
        // A point 400 to the right of the middle: after doubling it would sit at 800, so the
        // picture moves 400 to the left.
        val zoomed = Zoom().changedBy(2f, 0f, 0f, width, height, focusX = 400f, focusY = 0f)
        assertEquals(Zoom(scale = 2f, offsetX = -400f, offsetY = 0f), zoomed)
    }

    @Test
    fun `a double tap zooms in on the tapped point and the next one shows all`() {
        val zoomed = Zoom().toggled(200f, -100f, width, height)
        assertEquals(Zoom(scale = Zoom.DOUBLE_TAP_SCALE, offsetX = -300f, offsetY = 150f), zoomed)
        assertEquals(Zoom(), zoomed.toggled(0f, 0f, width, height))
    }

    @Test
    fun `a double tap in a corner still fills the area`() {
        val zoomed = Zoom().toggled(800f, 450f, width, height)
        assertEquals(-1200f, zoomed.offsetX)
        assertEquals(-675f, zoomed.offsetY)
    }

    @Test
    fun `a new size of the area keeps the same part of the picture`() {
        val landscape = Zoom(scale = 2f, offsetX = 800f, offsetY = -225f)
        val portrait = landscape.resizedTo(width, height, 800f, 450f)
        assertEquals(Zoom(scale = 2f, offsetX = 400f, offsetY = -112.5f), portrait)
        assertEquals(landscape, portrait.resizedTo(800f, 450f, width, height))
        assertEquals(landscape, landscape.resizedTo(0f, 0f, width, height))
    }

    @Test
    fun `a drag moves the picture only while it can still move that way`() {
        assertFalse(Zoom().canMoveBy(10f, 0f, width, height))
        val atRightEdge = Zoom(scale = 2f, offsetX = 800f, offsetY = 0f)
        assertFalse(atRightEdge.canMoveBy(10f, 0f, width, height))
        assertTrue(atRightEdge.canMoveBy(-10f, 0f, width, height))
        assertTrue(atRightEdge.canMoveBy(2f, 10f, width, height))
    }

    @Test
    fun `a zoom outside its limits cannot exist`() {
        assertFailsWith<IllegalArgumentException> { Zoom(scale = 0f) }
        assertFailsWith<IllegalArgumentException> { Zoom(scale = 6f) }
        assertFailsWith<IllegalArgumentException> { Zoom(offsetX = Float.NaN) }
    }

    /** Issue #250, F6: a stored section comes back as the same zoom, in any size of the area. */
    @Test
    fun aSectionComesBackAsTheSameZoom() {
        val zoom = Zoom().changedBy(2.5f, 120f, -40f, 1600f, 900f)
        val section = zoom.section(1600f, 900f)
        val back = Zoom.fromSection(section, 1600f, 900f)
        assertEquals(zoom.scale, back.scale, 0.001f)
        assertEquals(zoom.offsetX, back.offsetX, 0.5f)
        assertEquals(zoom.offsetY, back.offsetY, 0.5f)
        // Another size of the area shows the same part.
        val smaller = Zoom.fromSection(section, 800f, 450f)
        assertEquals(section.centerX, smaller.section(800f, 450f).centerX, 0.001f)
        assertEquals(section.centerY, smaller.section(800f, 450f).centerY, 0.001f)
    }

    @Test
    fun aWholeOrBrokenSectionIsTheWholePicture() {
        assertEquals(Zoom(), Zoom.fromSection(ZoomSection(), 1600f, 900f))
        assertEquals(Zoom(), Zoom.fromSection(ZoomSection(2f, 0.3f, 0.3f), 0f, 900f))
        val far = Zoom.fromSection(ZoomSection(99f, Float.NaN, 7f), 1600f, 900f)
        assertEquals(Zoom.MAX_SCALE, far.scale)
        assertEquals(0f, far.offsetX)
        assertTrue(far.offsetY < 0f, "kept within the picture")
    }
}