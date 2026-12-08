package io.github.dl4p1n.waypoint.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Material's colour slots, filled from the palette so plain Material parts look like the PC: the main button is the
 * accent with black text, cards and menus are the flat surface, and nothing gets a tinted shadow.
 */
private fun waypointColorScheme(colors: WaypointColors) =
  darkColorScheme(
    primary = colors.accent,
    onPrimary = colors.onAccent,
    primaryContainer = colors.accent,
    onPrimaryContainer = colors.onAccent,
    secondary = colors.secondaryText,
    onSecondary = colors.onAccent,
    secondaryContainer = colors.surface,
    onSecondaryContainer = colors.text,
    tertiary = colors.accent,
    onTertiary = colors.onAccent,
    tertiaryContainer = colors.surface,
    onTertiaryContainer = colors.text,
    background = colors.background,
    onBackground = colors.text,
    surface = colors.background,
    onSurface = colors.text,
    surfaceVariant = colors.surface,
    onSurfaceVariant = colors.secondaryText,
    surfaceTint = Color.Transparent,
    surfaceBright = colors.surfaceHover,
    surfaceDim = colors.background,
    surfaceContainerLowest = colors.background,
    surfaceContainerLow = colors.background,
    surfaceContainer = colors.surface,
    surfaceContainerHigh = colors.surface,
    surfaceContainerHighest = colors.surfaceHover,
    // The Undo bar is the surface with white words, as on the PC, not Material's light bar.
    inverseSurface = colors.surface,
    inverseOnSurface = colors.text,
    inversePrimary = colors.accent,
    outline = colors.text,
    outlineVariant = colors.rule,
    // The PC never shows mistakes in red: red means due today. Form problems use secondary text instead.
    error = colors.secondaryText,
    onError = colors.onAccent,
    errorContainer = colors.surface,
    onErrorContainer = colors.text,
    scrim = colors.scrim,
  )

private val Square = RoundedCornerShape(0.dp)

/** Square everywhere, as on the PC. The only rounding, 4 dp, is drawn by hand where the PC has it (the ⋯ press fill). */
val WaypointShapes =
  Shapes(
    extraSmall = Square,
    small = Square,
    medium = Square,
    large = Square,
    extraLarge = Square,
  )

/** The PC's one rounded corner: the ⋯ button's press fill and a selected row's fill. */
val PressShape = RoundedCornerShape(4.dp)

/**
 * Dark only, like the PC: there's no light theme and no wallpaper colours. [accent] is the PC's accent theme, picked
 * in Settings, Look; changing it recolours everything at once. Gray is the default.
 */
@Composable
fun WaypointTheme(accent: AccentTheme = AccentTheme.Default, content: @Composable () -> Unit) {
  val colors = remember(accent) { accent.colors() }
  val scheme = remember(colors) { waypointColorScheme(colors) }
  CompositionLocalProvider(LocalWaypointColors provides colors) {
    MaterialTheme(colorScheme = scheme, typography = Typography, shapes = WaypointShapes, content = content)
  }
}

/** The theme's own tokens, beside Material's: `WaypointTheme.colors.urgent`, `.soon`, `.money` and so on. */
object WaypointTheme {
  val colors: WaypointColors
    @Composable @ReadOnlyComposable get() = LocalWaypointColors.current
}
