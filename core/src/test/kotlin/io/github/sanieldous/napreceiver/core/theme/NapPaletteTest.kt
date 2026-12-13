package io.github.sanieldous.napreceiver.core.theme

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * O11, issue #114: the contrasts of the colour scheme after WCAG 2.1, dark and light. Text on the
 * surface it belongs to at least 4.5:1, borders and symbols at least 3:1.
 */
class NapPaletteTest {

    private val schemes = mapOf("dark" to NapPalette.dark, "light" to NapPalette.light)

    @Test
    fun `the formula gives the known contrasts`() {
        assertEquals(21.0, Contrast.ratio(0xFF000000, 0xFFFFFFFF), 0.01)
        assertEquals(1.0, Contrast.ratio(0xFF777777, 0xFF777777), 0.0001)
        // The grey that WCAG examples give as just enough for text on white.
        assertEquals(4.54, Contrast.ratio(0xFF767676, 0xFFFFFFFF), 0.01)
        assertEquals(Contrast.ratio(0xFF1A237E, 0xFFFFD180), Contrast.ratio(0xFFFFD180, 0xFF1A237E))
    }

    @Test
    fun `text on its own colour is readable`() {
        schemes.forEach { (name, s) ->
            val pairs = listOf(
                "onPrimary" to s.onPrimary to s.primary,
                "onPrimaryContainer" to s.onPrimaryContainer to s.primaryContainer,
                "onSecondary" to s.onSecondary to s.secondary,
                "onSecondaryContainer" to s.onSecondaryContainer to s.secondaryContainer,
                "onTertiary" to s.onTertiary to s.tertiary,
                "onTertiaryContainer" to s.onTertiaryContainer to s.tertiaryContainer,
                "onError" to s.onError to s.error,
                "onErrorContainer" to s.onErrorContainer to s.errorContainer,
                "onWarning" to s.onWarning to s.warning,
                "onWarningContainer" to s.onWarningContainer to s.warningContainer,
                "onBackground" to s.onBackground to s.background,
                "onSurfaceVariant on surfaceVariant" to s.onSurfaceVariant to s.surfaceVariant,
                "inverseOnSurface" to s.inverseOnSurface to s.inverseSurface,
                "inversePrimary" to s.inversePrimary to s.inverseSurface,
                "onPrimaryFixed" to s.onPrimaryFixed to s.primaryFixed,
                "onPrimaryFixedVariant" to s.onPrimaryFixedVariant to s.primaryFixedDim,
                "onSecondaryFixed" to s.onSecondaryFixed to s.secondaryFixed,
                "onSecondaryFixedVariant" to s.onSecondaryFixedVariant to s.secondaryFixedDim,
                "onTertiaryFixed" to s.onTertiaryFixed to s.tertiaryFixed,
                "onTertiaryFixedVariant" to s.onTertiaryFixedVariant to s.tertiaryFixedDim,
            )
            pairs.forEach { (named, background) ->
                val (role, text) = named
                atLeast(TEXT, text, background, "$name: $role")
            }
        }
    }

    /**
     * Text in the colours of the surface, of the primary colour (text buttons), of an input error
     * and of the warning stands on every surface of the scheme: the screen, the cards, the dialogs.
     */
    @Test
    fun `text on every surface is readable`() {
        schemes.forEach { (name, s) ->
            val texts = mapOf(
                "onSurface" to s.onSurface,
                "onSurfaceVariant" to s.onSurfaceVariant,
                "primary" to s.primary,
                "error" to s.error,
                "warning" to s.warning,
            )
            surfaces(s).forEach { (surface, background) ->
                texts.forEach { (role, text) -> atLeast(TEXT, text, background, "$name: $role on $surface") }
            }
        }
    }

    /** Borders of chips and outlined buttons, and symbols, on every surface. */
    @Test
    fun `borders and symbols are visible on every surface`() {
        schemes.forEach { (name, s) ->
            surfaces(s).forEach { (surface, background) ->
                atLeast(NON_TEXT, s.outline, background, "$name: outline on $surface")
                atLeast(NON_TEXT, s.onSurfaceVariant, background, "$name: symbol on $surface")
            }
            // The 3 dp border of the alarm card and the circle of its bell stand against the screen
            // around it and against the card.
            atLeast(NON_TEXT, s.error, s.surface, "$name: alarm border on surface")
            atLeast(NON_TEXT, s.error, s.errorContainer, "$name: alarm border and bell on the alarm card")
        }
    }

    /**
     * The card of an outage (warning container) and that of an alarm (error container) differ in
     * lightness, not only in hue: amber and red are hard to tell apart with a red-green deficiency.
     * Dark 1.73:1, light 1.53:1. The alarm card is the stronger one: the lighter of the two in
     * dark, the darker in light.
     */
    @Test
    fun `an outage and an alarm differ in lightness`() {
        schemes.forEach { (name, s) ->
            atLeast(CARDS_APART, s.warningContainer, s.errorContainer, "$name: warning container against error container")
        }
        assertTrue(Contrast.luminance(NapPalette.dark.errorContainer) > Contrast.luminance(NapPalette.dark.warningContainer))
        assertTrue(Contrast.luminance(NapPalette.light.errorContainer) < Contrast.luminance(NapPalette.light.warningContainer))
    }

    @Test
    fun `the warning is its own colour, not the error`() {
        schemes.forEach { (name, s) ->
            assertTrue(s.warning != s.error && s.warningContainer != s.errorContainer, name)
        }
    }

    private fun surfaces(s: SchemeColors) = mapOf(
        "surface" to s.surface,
        "surfaceDim" to s.surfaceDim,
        "surfaceBright" to s.surfaceBright,
        "surfaceContainerLowest" to s.surfaceContainerLowest,
        "surfaceContainerLow" to s.surfaceContainerLow,
        "surfaceContainer" to s.surfaceContainer,
        "surfaceContainerHigh" to s.surfaceContainerHigh,
        "surfaceContainerHighest" to s.surfaceContainerHighest,
    )

    private fun atLeast(minimum: Double, first: Long, second: Long, what: String) {
        val ratio = Contrast.ratio(first, second)
        assertTrue(ratio >= minimum, "$what: %.2f:1, needs %.1f:1".format(ratio, minimum))
    }

    private companion object {
        const val TEXT = 4.5
        const val NON_TEXT = 3.0

        /**
         * Two surfaces that are never side by side have no WCAG minimum; 1.5:1 is a step of
         * lightness that is seen at once, also without the hue.
         */
        const val CARDS_APART = 1.5
    }
}
