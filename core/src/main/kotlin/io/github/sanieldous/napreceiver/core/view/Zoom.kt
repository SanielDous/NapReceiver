package io.github.sanieldous.napreceiver.core.view

import kotlin.math.abs

/**
 * F6: digital zoom and pan of the picture. The offset is in pixels of the picture area and moves
 * the enlarged picture; it is limited so that the picture always fills the area.
 */
public data class Zoom(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    init {
        require(scale in 1f..MAX_SCALE) { "scale $scale is outside 1 to $MAX_SCALE" }
        require(offsetX.isFinite() && offsetY.isFinite()) { "the offset is no number" }
    }

    public val isZoomed: Boolean get() = scale > 1f

    /**
     * The zoom after a gesture that scales by [zoomBy] and moves by [panX], [panY]. The point at
     * [focusX], [focusY], counted from the middle of the area, stays where it is while scaling.
     */
    public fun changedBy(
        zoomBy: Float,
        panX: Float,
        panY: Float,
        width: Float,
        height: Float,
        focusX: Float = 0f,
        focusY: Float = 0f,
    ): Zoom {
        val factor = if (zoomBy.isFinite() && zoomBy > 0f) zoomBy else 1f
        var newScale = (scale * factor).coerceIn(1f, MAX_SCALE)
        // A zoom nobody can see would still count as zoomed.
        if (newScale < MIN_VISIBLE_SCALE && factor <= 1f) newScale = 1f
        val growth = newScale / scale
        val fx = finite(focusX)
        val fy = finite(focusY)
        return Zoom(
            scale = newScale,
            offsetX = limited((offsetX - fx) * growth + fx + finite(panX), finite(width), newScale),
            offsetY = limited((offsetY - fy) * growth + fy + finite(panY), finite(height), newScale),
        )
    }

    /** F8: one finger is enough. A double tap zooms in on the tapped point, the next one shows all. */
    public fun toggled(focusX: Float, focusY: Float, width: Float, height: Float): Zoom =
        if (isZoomed) Zoom() else changedBy(DOUBLE_TAP_SCALE, 0f, 0f, width, height, focusX, focusY)

    /** The same part of the picture after the area changed its size, for example by rotation. */
    public fun resizedTo(oldWidth: Float, oldHeight: Float, newWidth: Float, newHeight: Float): Zoom {
        val ratioX = if (oldWidth > 0f && newWidth.isFinite()) newWidth / oldWidth else 1f
        val ratioY = if (oldHeight > 0f && newHeight.isFinite()) newHeight / oldHeight else 1f
        return Zoom(
            scale = scale,
            offsetX = limited(offsetX * ratioX, finite(newWidth), scale),
            offsetY = limited(offsetY * ratioY, finite(newHeight), scale),
        )
    }

    /**
     * Whether a drag by [panX], [panY] can still move the picture in its main direction. At the
     * edge the drag is left to whatever lies below, for example the scrolling of the screen.
     */
    public fun canMoveBy(panX: Float, panY: Float, width: Float, height: Float): Boolean {
        if (!isZoomed) return false
        return if (abs(panX) >= abs(panY)) {
            limited(offsetX + finite(panX), finite(width), scale) != offsetX
        } else {
            limited(offsetY + finite(panY), finite(height), scale) != offsetY
        }
    }

    /**
     * F11a, issue #241: the part of an area of [width] x [height] in view, independent of the
     * area's size, for the picture in the notification. The picture is scaled about the middle of
     * the area and then moved by the offset, so the middle of the area shows the point at
     * -offset / scale from the middle of the picture.
     */
    public fun section(width: Float, height: Float): ZoomSection {
        if (!isZoomed || !(width > 0f) || !(height > 0f) || !width.isFinite() || !height.isFinite()) return ZoomSection()
        return ZoomSection(
            scale = scale,
            centerX = 0.5f - offsetX / (scale * width),
            centerY = 0.5f - offsetY / (scale * height),
        )
    }

    private fun limited(offset: Float, extent: Float, atScale: Float): Float {
        val max = (extent * (atScale - 1f) / 2f).coerceAtLeast(0f)
        // Adding zero turns a negative zero into a plain one, so that equal zooms compare equal.
        return offset.coerceIn(-max, max) + 0f
    }

    private fun finite(value: Float): Float = if (value.isFinite()) value else 0f

    public companion object {
        /**
         * Issue #250, F6: the zoom that shows [section] in an area of [width] x [height], the way
         * back from [section]. Out-of-range values are brought within the limits; an area without
         * a size gives the whole picture.
         */
        public fun fromSection(section: ZoomSection, width: Float, height: Float): Zoom {
            if (section.isWhole || !(width > 0f) || !(height > 0f) || !width.isFinite() || !height.isFinite()) return Zoom()
            val scale = section.scale.coerceIn(1f, MAX_SCALE)
            val centerX = if (section.centerX.isFinite()) section.centerX else 0.5f
            val centerY = if (section.centerY.isFinite()) section.centerY else 0.5f
            return Zoom(scale = scale).changedBy(
                zoomBy = 1f,
                panX = (0.5f - centerX) * scale * width,
                panY = (0.5f - centerY) * scale * height,
                width = width,
                height = height,
            )
        }

        public const val MAX_SCALE: Float = 5f
        public const val DOUBLE_TAP_SCALE: Float = 2.5f

        /** The shape of the area the picture is shown in, width to height; the picture fits inside. */
        public const val AREA_WIDTH: Int = 16
        public const val AREA_HEIGHT: Int = 9

        /** [AREA_WIDTH] to [AREA_HEIGHT] as one number (a test holds them together). */
        public const val AREA_ASPECT: Float = 16f / 9f
        private const val MIN_VISIBLE_SCALE = 1.05f
    }
}
