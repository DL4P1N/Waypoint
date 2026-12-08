package io.github.dl4p1n.waypoint.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.R

/** Selawik's Semilight, between Light and Regular, as Segoe UI Semilight is. */
val SemiLight = FontWeight(350)

/**
 * Selawik, Microsoft's open font made to match Segoe UI's widths, so lines break as they do on the PC. It's bundled
 * under the SIL Open Font License (assets/licenses/Selawik-OFL.txt), so nothing is downloaded.
 */
val Selawik =
  FontFamily(
    Font(R.font.selawik_light, FontWeight.Light),
    Font(R.font.selawik_semilight, SemiLight),
    Font(R.font.selawik_regular, FontWeight.Normal),
    Font(R.font.selawik_semibold, FontWeight.SemiBold),
    Font(R.font.selawik_bold, FontWeight.Bold),
  )

private fun style(size: TextUnit, line: TextUnit, weight: FontWeight = FontWeight.Normal) =
  TextStyle(fontFamily = Selawik, fontWeight = weight, fontSize = size, lineHeight = line, letterSpacing = 0.sp)

/**
 * The PC's sizes, about 1.15 times larger for a phone held close. Segoe has no extra letter spacing and the PC uses
 * Regular for buttons and labels, so both are kept here. Where each is used:
 * - headlineSmall: a page title, Light ("Up next", "History").
 * - titleLarge: the date at the top of the page list, SemiBold.
 * - titleMedium: a Settings section title ("Look"), SemiBold.
 * - titleSmall: a group heading ("Today"), Regular. Show it in secondary text: see SectionHeading.
 * - labelMedium: a sub-heading ("Scheduled") or a field label.
 * - bodyLarge: a row title or a field's text. bodyMedium: a row's detail line.
 * - labelLarge: buttons, chips and menu items.
 */
val Typography =
  Typography(
    displayLarge = style(48.sp, 56.sp, FontWeight.Light),
    displayMedium = style(40.sp, 48.sp, FontWeight.Light),
    displaySmall = style(32.sp, 40.sp, FontWeight.Light),
    headlineLarge = style(30.sp, 38.sp, FontWeight.Light),
    headlineMedium = style(26.sp, 34.sp, FontWeight.Light),
    headlineSmall = style(24.sp, 32.sp, FontWeight.Light),
    titleLarge = style(20.sp, 28.sp, FontWeight.SemiBold),
    titleMedium = style(17.sp, 24.sp, FontWeight.SemiBold),
    titleSmall = style(15.sp, 20.sp),
    bodyLarge = style(16.sp, 22.sp),
    bodyMedium = style(14.sp, 20.sp),
    bodySmall = style(13.sp, 18.sp),
    labelLarge = style(14.sp, 20.sp),
    labelMedium = style(13.sp, 18.sp),
    labelSmall = style(12.sp, 16.sp),
  )
