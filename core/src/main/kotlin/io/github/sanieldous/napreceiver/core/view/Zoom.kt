package io.github.sanieldous.napreceiver.core.view

/**
 * F6: digital zoom and pan of the picture. The offset is in pixels of the picture area and moves
 * the enlarged picture; it is limited so that the picture always fills the area.
 */
public data class Zoom(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    public val isZoomed: Boolean get() = scale > 1f

    /** The zoom after a gesture that scales by [zoomBy] and moves by [panX], [panY]. */
    public fun changedBy(zoomBy: Float, panX: Float, panY: Float, width: Float, height: Float): Zoom {
        val factor = if (zoomBy.isFinite() && zoomBy > 0f) zoomBy else 1f
        val newScale = (scale * factor).coerceIn(1f, MAX_SCALE)
        // The offset grows with the picture, so that the point in the middle stays in the middle.
        val growth = newScale / scale
        val maxX = (width * (newScale - 1f) / 2f).coerceAtLeast(0f)
        val maxY = (height * (newScale - 1f) / 2f).coerceAtLeast(0f)
        // Adding zero turns a negative zero into a plain one, so that equal zooms compare equal.
        return Zoom(
            scale = newScale,
            offsetX = (offsetX * growth + finite(panX)).coerceIn(-maxX, maxX) + 0f,
            offsetY = (offsetY * growth + finite(panY)).coerceIn(-maxY, maxY) + 0f,
        )
    }

    private fun finite(value: Float): Float = if (value.isFinite()) value else 0f

    public companion object {
        public const val MAX_SCALE: Float = 5f
    }
}
