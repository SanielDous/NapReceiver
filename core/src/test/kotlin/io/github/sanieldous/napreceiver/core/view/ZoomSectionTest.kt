package io.github.sanieldous.napreceiver.core.view

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** F11a, issue #241: the section of the app's picture, cut from a frame for the notification. */
class ZoomSectionTest {

    private val width = 1600f
    private val height = 900f

    @Test
    fun `an unzoomed picture is the whole frame`() {
        val section = Zoom().section(width, height)
        assertEquals(ZoomSection(), section)
        assertTrue(section.isWhole)
        assertEquals(Crop(0, 0, 640, 360), section.cropOf(640, 360))
        assertEquals(Crop(0, 0, 2304, 1296), section.cropOf(2304, 1296))
    }

    @Test
    fun `a zoom on the middle cuts the middle`() {
        val section = Zoom().changedBy(2f, 0f, 0f, width, height).section(width, height)
        assertEquals(ZoomSection(2f, 0.5f, 0.5f), section)
        assertEquals(Crop(480, 270, 960, 540), section.cropOf(1920, 1080))
    }

    @Test
    fun `the section is the same for any size of the area`() {
        val big = Zoom().changedBy(2f, 0f, 0f, width, height).changedBy(1f, 5000f, 5000f, width, height)
        val small = big.resizedTo(width, height, 800f, 450f)
        assertEquals(big.section(width, height), small.section(800f, 450f))
    }

    @Test
    fun `the corners of the frame are reached and never passed`() {
        val zoomed = Zoom().changedBy(2f, 0f, 0f, width, height)
        // Moved fully to the right and down: the view shows the top left.
        val topLeft = zoomed.changedBy(1f, 5000f, 5000f, width, height).section(width, height)
        assertEquals(0.25f, topLeft.centerX)
        assertEquals(0.25f, topLeft.centerY)
        assertEquals(Crop(0, 0, 960, 540), topLeft.cropOf(1920, 1080))
        val bottomRight = zoomed.changedBy(1f, -5000f, -5000f, width, height).section(width, height)
        assertEquals(Crop(960, 540, 960, 540), bottomRight.cropOf(1920, 1080))
        // Values from elsewhere, far outside: still within the frame.
        assertEquals(Crop(0, 0, 960, 540), ZoomSection(2f, -7f, -7f).cropOf(1920, 1080))
        assertEquals(Crop(960, 540, 960, 540), ZoomSection(2f, 9f, 9f).cropOf(1920, 1080))
    }

    @Test
    fun `the section is what the app shows, by the same transform`() {
        // A point of the view, through the app's transform (scale about the middle, then move),
        // lands on the point of the picture that the crop has at the same place.
        val zoom = Zoom().changedBy(3f, 0f, 0f, width, height).changedBy(1f, 400f, -300f, width, height)
        val crop = zoom.section(width, height).cropOf(1600, 900)
        // The left edge of the view shows the picture at x = (-800 - offset) / scale from its middle.
        val leftInPicture = 800f + (-800f - zoom.offsetX) / zoom.scale
        val topInPicture = 450f + (-450f - zoom.offsetY) / zoom.scale
        assertEquals(leftInPicture, crop.left.toFloat(), 1f)
        assertEquals(topInPicture, crop.top.toFloat(), 1f)
        assertEquals(1600f / 3f, crop.width.toFloat(), 1f)
    }

    @Test
    fun `the crop keeps the shape of the frame`() {
        val section = ZoomSection(2.5f, 0.4f, 0.6f)
        for ((w, h) in listOf(1920 to 1080, 1280 to 960, 1080 to 1920, 4000 to 500, 500 to 4000)) {
            val crop = section.cropOf(w, h)
            val shape = crop.width.toDouble() / crop.height
            assertEquals(w.toDouble() / h, shape, shape * 0.02, "shape of $crop in $w x $h")
            assertTrue(crop.left >= 0 && crop.top >= 0 && crop.left + crop.width <= w && crop.top + crop.height <= h, "$crop in $w x $h")
        }
    }

    @Test
    fun `a frame of another shape fits into the area as in the app`() {
        // 4:3 in the 16:9 area has bars at its sides; the middle of the area is the middle of the frame.
        assertEquals(Crop(320, 240, 640, 480), ZoomSection(2f, 0.5f, 0.5f).cropOf(1280, 960))
        // The left edge of the frame is at 1/8 of the area; a view on 0.25 of the area is 1/6 into the frame.
        val crop = ZoomSection(2f, 0.25f, 0.5f).cropOf(1280, 960)
        assertEquals(0, crop.left)
        // An upright frame, with wide bars: up and down are fully in the frame.
        assertEquals(Crop(270, 0, 540, 960), ZoomSection(2f, 0.5f, 0.25f).cropOf(1080, 1920))
        // A very wide frame, with bars above and below.
        assertEquals(Crop(1000, 125, 2000, 250), ZoomSection(2f, 0.5f, 0.5f).cropOf(4000, 500))
        // Off the middle and clamped on neither side: the bars stretch the way into the frame.
        // 4:3, 0.4 of the area: 0.5 - 0.1 / 0.75 = 0.3667 of the frame.
        assertEquals(Crop(149, 240, 640, 480), ZoomSection(2f, 0.4f, 0.5f).cropOf(1280, 960))
        // 8:1, 0.46 of the area's height: 0.5 - 0.04 / (16 / 9 / 8) = 0.32 of the frame.
        assertEquals(Crop(1000, 35, 2000, 250), ZoomSection(2f, 0.5f, 0.46f).cropOf(4000, 500))
    }

    @Test
    fun `off the middle on both axes, the crop is clamped on neither`() {
        assertEquals(Crop(96, 126, 320, 180), ZoomSection(2f, 0.4f, 0.6f).cropOf(640, 360))
        // The section of the end-to-end test against the test camera.
        assertEquals(Crop(20, 30, 320, 180), ZoomSection(2f, 0.28125f, 1f / 3f).cropOf(640, 360))
        assertEquals(Crop(1037, 486, 1152, 648), ZoomSection(2f, 0.7f, 0.625f).cropOf(2304, 1296))
    }

    @Test
    fun `the shape of the area is one number`() {
        assertEquals(Zoom.AREA_WIDTH.toFloat() / Zoom.AREA_HEIGHT, Zoom.AREA_ASPECT)
    }

    @Test
    fun `a small frame is not cut below the narrowest section`() {
        // 5x of a 640 wide background stream would be 128 pixels: it stays 240 wide.
        val crop = ZoomSection(5f, 0.5f, 0.5f).cropOf(640, 360)
        assertEquals(Crop(200, 113, 240, 135), crop)
        // A frame narrower than that is shown whole.
        assertEquals(Crop(0, 0, 200, 100), ZoomSection(5f, 0.1f, 0.1f).cropOf(200, 100))
        // The narrowest section still follows the middle, within the frame.
        assertEquals(Crop(400, 225, 240, 135), ZoomSection(5f, 0.9f, 0.9f).cropOf(640, 360))
    }

    @Test
    fun `odd sizes and values never throw`() {
        assertEquals(Crop(0, 0, 0, 0), ZoomSection(2f).cropOf(0, 0))
        assertEquals(Crop(0, 0, 0, 0), ZoomSection(2f).cropOf(-5, -1))
        assertEquals(Crop(0, 0, 1, 1), ZoomSection(5f).cropOf(1, 1))
        assertEquals(Crop(0, 0, 1, 360), ZoomSection(5f).cropOf(1, 360))
        assertEquals(Crop(400, 0, 240, 1), ZoomSection(5f, 0.9f, 0.9f).cropOf(640, 1))
        assertEquals(Crop(0, 0, 640, 360), ZoomSection(Float.NaN).cropOf(640, 360))
        assertEquals(Crop(0, 0, 640, 360), ZoomSection(Float.POSITIVE_INFINITY).cropOf(640, 360))
        assertEquals(Crop(0, 0, 640, 360), ZoomSection(0.2f).cropOf(640, 360))
        // A scale above the limit counts as the limit; a centre that is no number as the middle.
        assertEquals(ZoomSection(5f).cropOf(1920, 1080), ZoomSection(50f).cropOf(1920, 1080))
        assertEquals(ZoomSection(2f).cropOf(1920, 1080), ZoomSection(2f, Float.NaN, Float.NEGATIVE_INFINITY).cropOf(1920, 1080))
        assertEquals(ZoomSection(2f).cropOf(1920, 1080), ZoomSection(2f).cropOf(1920, 1080, areaAspect = Float.NaN))
        assertEquals(ZoomSection(), Zoom().changedBy(2f, 0f, 0f, width, height).section(0f, 0f))
        assertEquals(ZoomSection(), Zoom().changedBy(2f, 0f, 0f, width, height).section(Float.NaN, height))
    }

    @Test
    fun `the saved section holds for its camera and the shape it was made for`() {
        val saved = SavedZoom("cam-1", ZoomSection(2f, 0.5f, 0.5f), videoWidth = 2304, videoHeight = 1296)
        assertEquals(Crop(160, 90, 320, 180), saved.cropFor("cam-1", 640, 360))
        assertEquals(Crop(576, 324, 1152, 648), saved.cropFor("cam-1", 2304, 1296))
        // Encoders round sizes a little: 1920 x 1088 is still 16:9.
        assertEquals(Crop(480, 272, 960, 544), saved.cropFor("cam-1", 1920, 1088))
        assertNull(saved.cropFor("cam-2", 640, 360), "another camera")
        assertNull(saved.cropFor("cam-1", 640, 480), "a stream of another shape")
        assertNull(saved.copy(videoWidth = 0, videoHeight = 0).cropFor("cam-1", 640, 360), "shape not known")
        assertNull(saved.copy(section = ZoomSection()).cropFor("cam-1", 640, 360), "nothing zoomed")
        assertNull(saved.cropFor("cam-1", 0, 0), "no frame")
        assertNull(saved.copy(section = ZoomSection(5f)).cropFor("cam-1", 200, 112), "a frame too small to cut")
    }
}
