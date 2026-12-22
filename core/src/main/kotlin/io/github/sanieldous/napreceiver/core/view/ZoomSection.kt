package io.github.sanieldous.napreceiver.core.view

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * F11a, issue #241: the part of the picture area the app shows, independent of the area's size
 * (see [Zoom.section]): the zoom, and the middle of what is in view as parts of the area's width
 * and height (0.5 is the middle). Any values are accepted; [cropOf] makes sense of them.
 */
public data class ZoomSection(
    val scale: Float = 1f,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
) {
    /** Nothing is zoomed: the whole picture. */
    public val isWhole: Boolean get() = !(scale > 1f) || !scale.isFinite()

    /**
     * The rectangle of a frame of [frameWidth] x [frameHeight] pixels that shows this section, for
     * the picture in the notification. The frame fits inside the area of shape [areaAspect], as in
     * the app, with bars beside or above it where its shape differs. The rectangle keeps the shape
     * of the frame, so that the notification shows a picture of the usual shape: it is the frame
     * made smaller by the zoom, around the point in the middle of the app's view, and lies always
     * within the frame. It is never narrower than [MIN_WIDTH] pixels (or the frame, if that is
     * narrower): a stronger zoom shows that much around the same middle, because Android would
     * blow up a smaller picture into a blur. Never throws; an empty frame gives an empty rectangle.
     */
    public fun cropOf(frameWidth: Int, frameHeight: Int, areaAspect: Float = Zoom.AREA_ASPECT): Crop {
        if (frameWidth <= 0 || frameHeight <= 0) return Crop(0, 0, frameWidth.coerceAtLeast(0), frameHeight.coerceAtLeast(0))
        val whole = Crop(0, 0, frameWidth, frameHeight)
        if (isWhole) return whole
        val zoom = scale.coerceAtMost(Zoom.MAX_SCALE)
        val area = if (areaAspect > 0f && areaAspect.isFinite()) areaAspect else Zoom.AREA_ASPECT
        val frameAspect = frameWidth.toFloat() / frameHeight
        // The frame's width and height as parts of the area's.
        val partX = (frameAspect / area).coerceAtMost(1f)
        val partY = (area / frameAspect).coerceAtMost(1f)
        val middleX = 0.5f + (finiteOr(centerX) - 0.5f) / partX
        val middleY = 0.5f + (finiteOr(centerY) - 0.5f) / partY
        val minWidth = MIN_WIDTH.coerceAtMost(frameWidth).toFloat()
        val width = (frameWidth / zoom).coerceAtLeast(minWidth)
        val cropWidth = width.roundToInt().coerceIn(1, frameWidth)
        val cropHeight = (width * frameHeight / frameWidth).roundToInt().coerceIn(1, frameHeight)
        if (cropWidth == frameWidth && cropHeight == frameHeight) return whole
        val left = (middleX * frameWidth - cropWidth / 2f).roundToInt().coerceIn(0, frameWidth - cropWidth)
        val top = (middleY * frameHeight - cropHeight / 2f).roundToInt().coerceIn(0, frameHeight - cropHeight)
        return Crop(left, top, cropWidth, cropHeight)
    }

    private fun finiteOr(value: Float): Float = if (value.isFinite()) value else 0.5f

    public companion object {
        /** The narrowest part of a frame the notification shows, in pixels of the frame. */
        public const val MIN_WIDTH: Int = 240
    }
}

/** A rectangle within a frame, in its pixels. */
public data class Crop(val left: Int, val top: Int, val width: Int, val height: Int)

/**
 * F11a, issue #241: the section the app's picture last showed, as the app stored it for the
 * service: for the camera [cameraId], whose video then had [videoWidth] x [videoHeight] pixels
 * (0 if not known yet).
 */
public data class SavedZoom(
    val cameraId: String,
    val section: ZoomSection,
    val videoWidth: Int,
    val videoHeight: Int,
) {
    /**
     * The rectangle of a frame of [frameWidth] x [frameHeight] for the picture of the camera
     * [forCamera]; null for the whole frame. Another camera, or a frame of another shape than the
     * video the user zoomed in (a background stream of another shape, or the shape not known yet),
     * gets the whole frame: the section would show some other part.
     */
    public fun cropFor(forCamera: String, frameWidth: Int, frameHeight: Int): Crop? {
        if (section.isWhole || forCamera != cameraId) return null
        if (videoWidth <= 0 || videoHeight <= 0 || frameWidth <= 0 || frameHeight <= 0) return null
        val saw = videoWidth.toDouble() / videoHeight
        val now = frameWidth.toDouble() / frameHeight
        if (abs(now - saw) > saw * SAME_SHAPE) return null
        val crop = section.cropOf(frameWidth, frameHeight)
        return crop.takeUnless { it.width == frameWidth && it.height == frameHeight }
    }

    public companion object {
        /** Shapes that differ by at most this part count as the same (rounding of sizes by encoders). */
        public const val SAME_SHAPE: Double = 0.02
    }
}
