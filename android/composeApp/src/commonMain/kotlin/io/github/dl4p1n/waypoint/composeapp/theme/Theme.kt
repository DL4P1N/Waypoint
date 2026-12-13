package io.github.dl4p1n.waypoint.composeapp.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * The iPhone's colours: the Android app's WaypointPalette (the PC's dark palette, gray theme), value for value. Keep
 * the two in step: android/app/src/main/kotlin/io/github/dl4p1n/waypoint/ui/theme/WaypointColors.kt.
 */
@Immutable
data class WaypointColors(
  val background: Color = Color(0xFF121212),
  val surface: Color = Color(0xFF1E1E1E),
  val surfaceHover: Color = Color(0xFF2A2A2A),
  val rule: Color = Color(0xFF333333),
  val text: Color = Color(0xFFFFFFFF),
  val secondaryText: Color = Color(0xFFB8B8B8),
  val accent: Color = Color(0xFFD0D0D0),
  val onAccent: Color = Color(0xFF000000),
  val urgent: Color = Color(0xFFFF7A70),
  val soon: Color = Color(0xFFFFC857),
  val school: Color = Color(0xFFD0D0D0),
  val money: Color = Color(0xFF6FD08C),
  val quiet: Color = Color(0xFF8A8A8A),
  val finished: Color = Color(0xFF9E9E9E),
  val boxFrame: Color = Color(0xFF8A8A8A),
  val scrim: Color = Color(0x99000000),
)

/**
 * The Android app's type sizes (its Typography, the PC's sizes made phone sized). The Android app bundles Selawik;
 * the iPhone uses its own system font for now, which has near enough the same widths.
 */
@Immutable
data class WaypointType(
  /** A page title, Light ("Up next"). */
  val headline: TextStyle = style(24.sp, 32.sp, FontWeight.Light),
  /** The date at the top of the page, SemiBold. */
  val titleLarge: TextStyle = style(20.sp, 28.sp, FontWeight.SemiBold),
  /** A group heading ("Today"). */
  val titleSmall: TextStyle = style(15.sp, 20.sp),
  /** A sub-heading ("Scheduled"). */
  val labelMedium: TextStyle = style(13.sp, 18.sp),
  /** Buttons and menu items. */
  val labelLarge: TextStyle = style(14.sp, 20.sp),
  /** A row's title, or a field's text. */
  val bodyLarge: TextStyle = style(16.sp, 22.sp),
  /** A row's detail line. */
  val bodyMedium: TextStyle = style(14.sp, 20.sp),
)

private fun style(size: TextUnit, line: TextUnit, weight: FontWeight = FontWeight.Normal) =
  TextStyle(fontWeight = weight, fontSize = size, lineHeight = line, letterSpacing = 0.sp)

private val LocalWaypointColors = staticCompositionLocalOf { WaypointColors() }
private val LocalWaypointType = staticCompositionLocalOf { WaypointType() }

/** Dark only, like the PC and the Android app. */
@Composable
fun WaypointTheme(content: @Composable () -> Unit) {
  CompositionLocalProvider(LocalWaypointColors provides WaypointColors(), LocalWaypointType provides WaypointType(), content = content)
}

/** `WaypointTheme.colors.urgent`, `WaypointTheme.type.bodyLarge`, as on Android. */
object WaypointTheme {
  val colors: WaypointColors
    @Composable @ReadOnlyComposable get() = LocalWaypointColors.current

  val type: WaypointType
    @Composable @ReadOnlyComposable get() = LocalWaypointType.current
}
