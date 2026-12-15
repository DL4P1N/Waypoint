package io.github.dl4p1n.waypoint.composeapp.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.Font
import io.github.dl4p1n.waypoint.composeapp.resources.Res
import io.github.dl4p1n.waypoint.composeapp.resources.selawik_bold
import io.github.dl4p1n.waypoint.composeapp.resources.selawik_light
import io.github.dl4p1n.waypoint.composeapp.resources.selawik_regular
import io.github.dl4p1n.waypoint.composeapp.resources.selawik_semibold
import io.github.dl4p1n.waypoint.composeapp.resources.selawik_semilight

/**
 * The iPhone's colours: the Android app's WaypointPalette, value for value. Keep the two in step:
 * android/app/src/main/kotlin/io/github/dl4p1n/waypoint/ui/theme/WaypointColors.kt.
 *
 * A black page with flat [surface] panels on it (lists, fields, sheets, menus, the Undo bar), split and framed by
 * 1 dp [rule] lines. Text is white, [secondaryText] for headings and detail lines, and [quiet] for the least
 * important words, done rows and the done box's frame. A row's 3 dp bar is [urgent] (due today or overdue) or
 * [soon] (white, an exam coming up); other rows have none. Fields have a 1 dp [inputBorder], and anything focused
 * gets a 2 dp [focus] outline.
 */
@Immutable
data class WaypointColors(
  val background: Color = Color(0xFF000000),
  val surface: Color = Color(0xFF121212),
  val surfaceHover: Color = Color(0xFF1E1E1E),
  val rule: Color = Color(0xFF2A2A2A),
  val inputBorder: Color = Color(0xFF444444),
  val text: Color = Color(0xFFFFFFFF),
  val secondaryText: Color = Color(0xFFB8B8B8),
  val accent: Color = Color(0xFFD0D0D0),
  val onAccent: Color = Color(0xFF000000),
  val urgent: Color = Color(0xFFFF7A70),
  val soon: Color = Color(0xFFFFFFFF),
  val school: Color = Color(0xFFD0D0D0),
  val money: Color = Color(0xFF6FD08C),
  val quiet: Color = Color(0xFF9A9A9A),
  val finished: Color = Color(0xFF9A9A9A),
  val boxFrame: Color = Color(0xFF9A9A9A),
  val focus: Color = Color(0xFFFFFFFF),
  val scrim: Color = Color(0x99000000),
)

/**
 * The Android app's type sizes (its Typography, the PC's sizes made phone sized). Every style is set in Selawik, as on
 * Android and the PC; [WaypointType.inFont] puts the loaded family on them (the fonts are Compose Multiplatform
 * resources, so loading one needs a composition). Selawik is bundled under the SIL Open Font License
 * (composeResources/font/Selawik-OFL.txt).
 */
@Immutable
data class WaypointType(
  /** A page's big title, Light ("Up next", "Lists", a list's or note's name). */
  val pageTitle: TextStyle = style(32.sp, 38.sp, FontWeight.Light),
  /** A smaller Light title (a form's heading). */
  val headline: TextStyle = style(24.sp, 32.sp, FontWeight.Light),
  /** A big figure in the figures strip, Light with even-width digits ("4", "2:30"). */
  val figure: TextStyle = style(28.sp, 32.sp, FontWeight.Light).copy(fontFeatureSettings = "tnum"),
  /** The date at the top of the page, SemiBold. */
  val titleLarge: TextStyle = style(20.sp, 28.sp, FontWeight.SemiBold),
  /** A group heading ("Today"). */
  val titleSmall: TextStyle = style(15.sp, 20.sp),
  /** The line under a page title ("3 left of 4"). */
  val subLine: TextStyle = style(15.sp, 20.sp),
  /** A sub-heading ("Scheduled"), the top bar's date, a figure's label, small buttons. */
  val labelMedium: TextStyle = style(13.sp, 18.sp),
  /** Buttons and menu items. */
  val labelLarge: TextStyle = style(14.sp, 20.sp),
  /** A row's title, or a field's text. */
  val bodyLarge: TextStyle = style(16.sp, 22.sp),
  /** A row's detail line. */
  val bodyMedium: TextStyle = style(14.sp, 20.sp),
) {
  /** These styles in [family]. */
  fun inFont(family: FontFamily) =
    copy(
      pageTitle = pageTitle.copy(fontFamily = family),
      headline = headline.copy(fontFamily = family),
      figure = figure.copy(fontFamily = family),
      titleLarge = titleLarge.copy(fontFamily = family),
      titleSmall = titleSmall.copy(fontFamily = family),
      subLine = subLine.copy(fontFamily = family),
      labelMedium = labelMedium.copy(fontFamily = family),
      labelLarge = labelLarge.copy(fontFamily = family),
      bodyLarge = bodyLarge.copy(fontFamily = family),
      bodyMedium = bodyMedium.copy(fontFamily = family),
    )
}

/** Selawik's Semilight, between Light and Regular, as on Android. */
private val SemiLight = FontWeight(350)

/** Selawik, the same five weights as the Android app's Type.kt. */
@Composable
private fun selawik(): FontFamily =
  FontFamily(
    Font(Res.font.selawik_light, FontWeight.Light),
    Font(Res.font.selawik_semilight, SemiLight),
    Font(Res.font.selawik_regular, FontWeight.Normal),
    Font(Res.font.selawik_semibold, FontWeight.SemiBold),
    Font(Res.font.selawik_bold, FontWeight.Bold),
  )

private fun style(size: TextUnit, line: TextUnit, weight: FontWeight = FontWeight.Normal) =
  TextStyle(fontWeight = weight, fontSize = size, lineHeight = line, letterSpacing = 0.sp)

private val LocalWaypointColors = staticCompositionLocalOf { WaypointColors() }
private val LocalWaypointType = staticCompositionLocalOf { WaypointType() }

/** Dark only, like the PC and the Android app. */
@Composable
fun WaypointTheme(content: @Composable () -> Unit) {
  CompositionLocalProvider(LocalWaypointColors provides WaypointColors(), LocalWaypointType provides WaypointType().inFont(selawik()), content = content)
}

/** `WaypointTheme.colors.urgent`, `WaypointTheme.type.bodyLarge`, as on Android. */
object WaypointTheme {
  val colors: WaypointColors
    @Composable @ReadOnlyComposable get() = LocalWaypointColors.current

  val type: WaypointType
    @Composable @ReadOnlyComposable get() = LocalWaypointType.current
}
