package io.github.dl4p1n.waypoint.ui.theme

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.look.Background
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.ui.settings.LookStore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.lerp
import io.github.dl4p1n.waypoint.ui.common.Motion
import io.github.dl4p1n.waypoint.ui.common.ProvideReducedMotion
import io.github.dl4p1n.waypoint.ui.common.reducedMotion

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
    // The Undo bar is the surface with the page's words, as on the PC, not Material's inverted bar.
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
 * The look picked in Settings, Look: [background] sets every surface and words colour, and [accent] the accent and
 * marks, in that background's own shade. Changing either recolours everything at once. Black and gray are the
 * defaults. Every slot of Material's scheme is filled from the palette, so a light background needs no separate
 * light scheme.
 */
@Composable
fun WaypointTheme(
  accent: AccentTheme = AccentTheme.Default,
  background: Background = Backgrounds.Default,
  content: @Composable () -> Unit,
) {
  ProvideReducedMotion {
    val colors = calmColors(remember(accent, background) { accent.colors(background) })
    val scheme = remember(colors) { waypointColorScheme(colors) }
    CompositionLocalProvider(LocalWaypointColors provides colors) {
      MaterialTheme(colorScheme = scheme, typography = Typography, shapes = WaypointShapes, content = content)
    }
  }
}

/**
 * The colours, recoloured calmly: a new background or accent blends in over 240 ms rather than flashing, and lands
 * at once when the phone's animations are off.
 */
@Composable
private fun calmColors(target: WaypointColors): WaypointColors {
  val reduce = reducedMotion()
  val blend = remember { ColorBlend(target) }
  LaunchedEffect(target) {
    if (target == blend.to) return@LaunchedEffect
    blend.from = blend.at(blend.progress.value)
    blend.to = target
    if (reduce) {
      blend.progress.snapTo(1f)
    } else {
      blend.progress.snapTo(0f)
      blend.progress.animateTo(1f, tween(Motion.PAGE, easing = Motion.EaseOut))
    }
  }
  return blend.at(blend.progress.value)
}

private class ColorBlend(start: WaypointColors) {
  var from by mutableStateOf(start)
  var to by mutableStateOf(start)
  val progress = Animatable(1f)

  fun at(p: Float): WaypointColors {
    if (p >= 1f || from == to) return to
    val a = from
    val b = to
    fun mix(x: Color, y: Color) = lerp(x, y, p)
    return b.copy(
      background = mix(a.background, b.background),
      surface = mix(a.surface, b.surface),
      surfaceHover = mix(a.surfaceHover, b.surfaceHover),
      rule = mix(a.rule, b.rule),
      inputBorder = mix(a.inputBorder, b.inputBorder),
      text = mix(a.text, b.text),
      secondaryText = mix(a.secondaryText, b.secondaryText),
      accent = mix(a.accent, b.accent),
      onAccent = mix(a.onAccent, b.onAccent),
      urgent = mix(a.urgent, b.urgent),
      soon = mix(a.soon, b.soon),
      school = mix(a.school, b.school),
      money = mix(a.money, b.money),
      quiet = mix(a.quiet, b.quiet),
      finished = mix(a.finished, b.finished),
      boxFrame = mix(a.boxFrame, b.boxFrame),
      scrollThumb = mix(a.scrollThumb, b.scrollThumb),
      scrollThumbActive = mix(a.scrollThumbActive, b.scrollThumbActive),
      scrim = mix(a.scrim, b.scrim),
      focus = mix(a.focus, b.focus),
    )
  }
}

/**
 * The look saved in [look], kept live: picking another background or accent recolours this screen at once, another
 * text size resizes its words, and the
 * activity's system bars and window follow the background (dark icons on Light and Sepia).
 */
@Composable
fun WaypointTheme(look: LookStore, content: @Composable () -> Unit) {
  val accent by look.accent.collectAsStateWithLifecycle()
  val background by look.background.collectAsStateWithLifecycle()
  val activity = LocalActivity.current as? ComponentActivity
  LaunchedEffect(activity, background) { activity?.applyBackground(background) }
  val textSize by look.textSize.collectAsStateWithLifecycle()
  WaypointTheme(accent, background) { TextSized(textSize, content) }
}

/**
 * The system bars' icons and the window behind the app, for [background]: light icons on a dark page and dark ones on
 * a light page, and the window the page's own colour so nothing flashes black before the first frame. Call it in
 * onCreate before setContent with the saved background; [WaypointTheme] calls it again when the background changes.
 */
fun ComponentActivity.applyBackground(background: Background) {
  val bars = if (background.dark) SystemBarStyle.dark(AndroidColor.TRANSPARENT) else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
  enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
  window.setBackgroundDrawable(ColorDrawable(background.background.toInt()))
  StartingWindow.apply(this, background)
}

/** The theme's own tokens, beside Material's: `WaypointTheme.colors.urgent`, `.soon`, `.money` and so on. */
object WaypointTheme {
  val colors: WaypointColors
    @Composable @ReadOnlyComposable get() = LocalWaypointColors.current
}
