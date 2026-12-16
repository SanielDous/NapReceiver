package io.github.sanieldous.napreceiver.ui

import android.app.Activity
import android.content.res.Configuration
import android.view.WindowInsetsController
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import io.github.sanieldous.napreceiver.core.theme.NapPalette
import io.github.sanieldous.napreceiver.core.theme.SchemeColors

/** Section 14.2, "Design": set from the settings as soon as they are read. */
object ThemeChoice {
    var followSystem by mutableStateOf(false)

    /** Whether the app is dark now: always, or with "follow the phone" while [phoneIsDark]. */
    fun appIsDark(phoneIsDark: Boolean): Boolean = !followSystem || phoneIsDark
}

/**
 * Issue #171: the style of the status and the navigation bar for `enableEdgeToEdge`, transparent
 * as before, with the symbols in the look of the app ([ThemeChoice]), not in that of the phone.
 * The style is asked again at every change of the configuration (a turn, the phone's dark mode),
 * which the activity handles itself: Android's own style would set the phone's look then, and
 * [NapTheme] does not set it back unless it is composed again.
 */
fun appBarStyle(): SystemBarStyle =
    SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { resources ->
        ThemeChoice.appIsDark(
            resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES,
        )
    }

/**
 * Issue #114: the colour of a warning, which is not an alarm: an outage, a camera the user does
 * not hear, a hint that a protection is off. Amber, so that red belongs to the alarm alone. The
 * four parts Material gives a colour of its own: [warning] for text and symbols on a surface,
 * [onWarning] on [warning], [warningContainer] for a surface that warns and [onWarningContainer]
 * on it. Read it as `NapTheme.extended`.
 */
@Immutable
class ExtendedColors(
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

/**
 * The colours of the app beyond those of Material. Without [NapTheme] (a test that draws one
 * screen on its own) those of the dark scheme, the one the app starts with.
 */
val LocalExtendedColors = staticCompositionLocalOf { extendedOf(NapPalette.dark) }

/** The scheme "Nachtindigo und Bernstein" in dark: the app, and the alarm screen always. */
val NapDarkColors: ColorScheme = colorSchemeOf(NapPalette.dark)

/** The same scheme in light, for "light while the phone is" (section 14.2, "Design"). */
val NapLightColors: ColorScheme = colorSchemeOf(NapPalette.light)

/** What the theme of the app has beyond [MaterialTheme]. */
object NapTheme {
    val extended: ExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalExtendedColors.current
}

/**
 * F8: the app is dark, the way a phone on a bedside table should be. With "follow the phone" it
 * is light while the phone is (section 14.2, "Design"). The alarm screen stays dark in any case.
 * Issue #114: in the fixed colours of the app, not in those Android derives from the wallpaper.
 */
@Composable
fun NapTheme(content: @Composable () -> Unit) {
    // One choice for every screen, so that no screen sets the status bar against another.
    val dark = ThemeChoice.appIsDark(isSystemInDarkTheme())
    val view = LocalView.current
    if (!view.isInEditMode) {
        // The symbols of the status bar must stay readable on a light background. This follows a
        // change of the choice; a change of the configuration is followed by appBarStyle.
        SideEffect {
            val appearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            (view.context as? Activity)?.window?.insetsController?.setSystemBarsAppearance(if (dark) 0 else appearance, appearance)
        }
    }
    NapColors(dark, content)
}

/**
 * The colours of the app, dark or light, without touching the system bars: the alarm screen, which
 * is always dark and sets its bars itself, and tests that show a screen in either look.
 */
@Composable
fun NapColors(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalExtendedColors provides if (dark) DarkExtended else LightExtended) {
        MaterialTheme(colorScheme = if (dark) NapDarkColors else NapLightColors, content = content)
    }
}

private val DarkExtended = extendedOf(NapPalette.dark)
private val LightExtended = extendedOf(NapPalette.light)

private fun extendedOf(s: SchemeColors) = ExtendedColors(
    warning = Color(s.warning),
    onWarning = Color(s.onWarning),
    warningContainer = Color(s.warningContainer),
    onWarningContainer = Color(s.onWarningContainer),
)

/**
 * The constructor without defaults: a role that a later version of Material adds is a compile
 * error here, not a silent colour of the baseline scheme.
 */
private fun colorSchemeOf(s: SchemeColors) = ColorScheme(
    primary = Color(s.primary),
    onPrimary = Color(s.onPrimary),
    primaryContainer = Color(s.primaryContainer),
    onPrimaryContainer = Color(s.onPrimaryContainer),
    inversePrimary = Color(s.inversePrimary),
    secondary = Color(s.secondary),
    onSecondary = Color(s.onSecondary),
    secondaryContainer = Color(s.secondaryContainer),
    onSecondaryContainer = Color(s.onSecondaryContainer),
    tertiary = Color(s.tertiary),
    onTertiary = Color(s.onTertiary),
    tertiaryContainer = Color(s.tertiaryContainer),
    onTertiaryContainer = Color(s.onTertiaryContainer),
    background = Color(s.background),
    onBackground = Color(s.onBackground),
    surface = Color(s.surface),
    onSurface = Color(s.onSurface),
    surfaceVariant = Color(s.surfaceVariant),
    onSurfaceVariant = Color(s.onSurfaceVariant),
    surfaceTint = Color(s.surfaceTint),
    inverseSurface = Color(s.inverseSurface),
    inverseOnSurface = Color(s.inverseOnSurface),
    error = Color(s.error),
    onError = Color(s.onError),
    errorContainer = Color(s.errorContainer),
    onErrorContainer = Color(s.onErrorContainer),
    outline = Color(s.outline),
    outlineVariant = Color(s.outlineVariant),
    scrim = Color(s.scrim),
    surfaceBright = Color(s.surfaceBright),
    surfaceContainer = Color(s.surfaceContainer),
    surfaceContainerHigh = Color(s.surfaceContainerHigh),
    surfaceContainerHighest = Color(s.surfaceContainerHighest),
    surfaceContainerLow = Color(s.surfaceContainerLow),
    surfaceContainerLowest = Color(s.surfaceContainerLowest),
    surfaceDim = Color(s.surfaceDim),
    primaryFixed = Color(s.primaryFixed),
    primaryFixedDim = Color(s.primaryFixedDim),
    onPrimaryFixed = Color(s.onPrimaryFixed),
    onPrimaryFixedVariant = Color(s.onPrimaryFixedVariant),
    secondaryFixed = Color(s.secondaryFixed),
    secondaryFixedDim = Color(s.secondaryFixedDim),
    onSecondaryFixed = Color(s.onSecondaryFixed),
    onSecondaryFixedVariant = Color(s.onSecondaryFixedVariant),
    tertiaryFixed = Color(s.tertiaryFixed),
    tertiaryFixedDim = Color(s.tertiaryFixedDim),
    onTertiaryFixed = Color(s.onTertiaryFixed),
    onTertiaryFixedVariant = Color(s.onTertiaryFixedVariant),
)
