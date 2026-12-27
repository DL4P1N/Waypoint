package io.github.dl4p1n.waypoint.composeapp.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.runtime.Composable
import io.github.dl4p1n.waypoint.composeapp.ui.CalmPress
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import io.github.dl4p1n.waypoint.composeapp.ui.calmColor
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import io.github.dl4p1n.waypoint.look.Accent
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.look.Look
import io.github.dl4p1n.waypoint.look.TextSize
import kotlinx.coroutines.flow.MutableStateFlow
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
import androidx.compose.ui.platform.LocalDensity
import org.jetbrains.compose.resources.Font
import io.github.dl4p1n.waypoint.composeapp.resources.Res
import io.github.dl4p1n.waypoint.composeapp.resources.selawik_bold
import io.github.dl4p1n.waypoint.composeapp.resources.selawik_light
import io.github.dl4p1n.waypoint.composeapp.resources.selawik_regular
import io.github.dl4p1n.waypoint.composeapp.resources.selawik_semibold
import io.github.dl4p1n.waypoint.composeapp.resources.selawik_semilight

/**
 * The iPhone's colours, by what they mean: the Android app's WaypointColors, value for value, both made from the
 * shared palette (android/shared, look/Look.kt, checked against shared/look/themes.json). The defaults are the black
 * page with the gray accent; [of] gives any background and accent picked in Settings, Look.
 *
 * A [background] page with flat [surface] panels on it (lists, fields, sheets, menus, the Undo bar), split and framed
 * by 1 dp [rule] lines. Words are [text], [secondaryText] for headings and detail lines, and [quiet] for the least
 * important words, done rows and the done box's frame. A row's 3 dp bar is [urgent] (due today or overdue) or [soon]
 * (the words colour, an exam coming up); other rows have none. Fields have a 1 dp [inputBorder], and anything focused
 * gets a 2 dp [focus] outline.
 */
@Immutable
data class WaypointColors(
  val background: Color = Color(Black.background),
  val surface: Color = Color(Black.surface),
  val surfaceHover: Color = Color(Black.surfaceHover),
  val rule: Color = Color(Black.rule),
  val inputBorder: Color = Color(Black.inputBorder),
  val text: Color = Color(Black.primaryText),
  val secondaryText: Color = Color(Black.secondaryText),
  val accent: Color = Color(Black.accent(Accent.Gray)),
  val onAccent: Color = Color(Black.onAccent),
  val urgent: Color = Color(Black.urgent),
  val soon: Color = Color(Black.soon),
  val school: Color = Color(Black.accent(Accent.Gray)),
  val money: Color = Color(Black.money),
  val quiet: Color = Color(Black.quietText),
  val finished: Color = Color(Black.quietText),
  val boxFrame: Color = Color(Black.quietText),
  val focus: Color = Color(Black.focusOutline),
  val scrim: Color = Color(Black.scrim),
  /** A dark page, so the status bar gets light words. */
  val dark: Boolean = Black.dark,
) {
  companion object {
    /** Every colour of [look]: its background's surfaces and words, with its accent and marks. */
    fun of(look: Look): WaypointColors {
      val bg = look.background
      val accent = Color(look.accentColor)
      return WaypointColors(
        background = Color(bg.background),
        surface = Color(bg.surface),
        surfaceHover = Color(bg.surfaceHover),
        rule = Color(bg.rule),
        inputBorder = Color(bg.inputBorder),
        text = Color(bg.primaryText),
        secondaryText = Color(bg.secondaryText),
        accent = accent,
        onAccent = Color(bg.onAccent),
        urgent = Color(look.urgent),
        soon = Color(look.soon),
        school = accent,
        money = Color(look.money),
        quiet = Color(bg.quietText),
        finished = Color(bg.quietText),
        boxFrame = Color(bg.quietText),
        focus = Color(bg.focusOutline),
        scrim = Color(bg.scrim),
        dark = bg.dark,
      )
    }
  }
}

private val Black = Backgrounds.Black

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

/**
 * The look picked in Settings, Look ([look]'s background and accent), or the black page with gray when there's none.
 * Picking another fades every colour to the new look's. [look]'s text size multiplies the iPhone's own; sheets and
 * dialogs are drawn in the page, so they follow it too. A press on anything tappable fades a faint fill of the words
 * colour in and out ([CalmPress]).
 */
@Composable
fun WaypointTheme(look: LookChoice? = null, content: @Composable () -> Unit) {
  val background by (look?.background ?: remember { MutableStateFlow(Backgrounds.Default) }).collectAsState()
  val accent by (look?.accent ?: remember { MutableStateFlow(Accent.Default) }).collectAsState()
  val colors = calm(remember(background, accent) { WaypointColors.of(Look(background, accent)) })
  val textSize by (look?.textSize ?: remember { MutableStateFlow(TextSize.Normal) }).collectAsState()
  val phone = LocalDensity.current
  val density = remember(phone, textSize) { textSize.onPhone(phone.fontScale).let { by -> if (by == 1f) phone else TextSizedDensity(phone, by) } }
  CompositionLocalProvider(
    LocalDensity provides density,
    LocalWaypointColors provides colors,
    LocalWaypointType provides WaypointType().inFont(selawik()),
    LocalIndication provides CalmPress(colors.text.copy(alpha = PRESS_ALPHA)),
    content = content,
  )
}

/** How strong a press's fill is, of the words colour. */
private const val PRESS_ALPHA = 0.08f

/** [target], each colour fading from the look before. */
@Composable
private fun calm(target: WaypointColors): WaypointColors {
  @Composable fun fade(color: Color) = calmColor(color, Motion.MEDIUM)
  return target.copy(
    background = fade(target.background),
    surface = fade(target.surface),
    surfaceHover = fade(target.surfaceHover),
    rule = fade(target.rule),
    inputBorder = fade(target.inputBorder),
    text = fade(target.text),
    secondaryText = fade(target.secondaryText),
    accent = fade(target.accent),
    onAccent = fade(target.onAccent),
    urgent = fade(target.urgent),
    soon = fade(target.soon),
    school = fade(target.school),
    money = fade(target.money),
    quiet = fade(target.quiet),
    finished = fade(target.finished),
    boxFrame = fade(target.boxFrame),
    focus = fade(target.focus),
    scrim = fade(target.scrim),
  )
}

/** `WaypointTheme.colors.urgent`, `WaypointTheme.type.bodyLarge`, as on Android. */
object WaypointTheme {
  val colors: WaypointColors
    @Composable @ReadOnlyComposable get() = LocalWaypointColors.current

  val type: WaypointType
    @Composable @ReadOnlyComposable get() = LocalWaypointType.current
}
