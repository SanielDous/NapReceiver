package io.github.sanieldous.napreceiver.core.theme

import kotlin.math.pow

/**
 * The contrast of two colours after WCAG 2.1 (https://www.w3.org/TR/WCAG21/#dfn-contrast-ratio):
 * from 1 (the same lightness) to 21 (black on white). Text needs at least 4.5, symbols and
 * borders at least 3. Alpha is ignored; the colours are opaque.
 */
public object Contrast {

    /** The relative luminance of an ARGB colour, from 0 (black) to 1 (white). */
    public fun luminance(argb: Long): Double {
        val red = channel(argb shr 16)
        val green = channel(argb shr 8)
        val blue = channel(argb)
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue
    }

    /** The contrast ratio of [first] and [second], in either order. */
    public fun ratio(first: Long, second: Long): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun channel(shifted: Long): Double {
        val value = (shifted and 0xFF) / 255.0
        return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
    }
}
