package io.github.dl4p1n.waypoint.ui.common

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * The app's motion: short and calm, with no bounce or overshoot. Things that arrive slow down into place (emphasized
 * decelerate); things that leave speed up and go (emphasized accelerate); anything that moves within the page uses
 * the standard curve. Compose follows the phone's animator duration scale, so "Remove animations" turns all of it off.
 */
object Motion {
  /** Small things: a dot, the bar's active mark, a row's fill. */
  const val SHORT = 150

  /** Most moves: switching pages, a row coming or going, a section opening. */
  const val MEDIUM = 220

  /** The largest move: a sheet rising, a screen pushed over another. */
  const val LONG = 250

  val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
  val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
  val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

  fun <T> standard(duration: Int = MEDIUM): FiniteAnimationSpec<T> = tween(duration, easing = Standard)

  fun <T> enter(duration: Int = MEDIUM, delay: Int = 0): FiniteAnimationSpec<T> = tween(duration, delay, EmphasizedDecelerate)

  fun <T> exit(duration: Int = SHORT): FiniteAnimationSpec<T> = tween(duration, easing = EmphasizedAccelerate)

  /** For LazyColumn rows' animateItem: rows fade in and out and slide to their new places. */
  val rowFade: FiniteAnimationSpec<Float> = tween(MEDIUM, easing = Standard)
  val rowPlace: FiniteAnimationSpec<IntOffset> = tween(MEDIUM, easing = Standard)

  /** For animateContentSize: a section opening or closing. */
  val resize: FiniteAnimationSpec<IntSize> = tween(MEDIUM, easing = Standard)
}

/**
 * True when the phone's animations are off (Settings > Accessibility > Remove animations, or an animator duration
 * scale of 0). Compose already skips its animations then; this is for what isn't an animation, such as the bottom
 * bar's label that would otherwise fade away after a while.
 */
@Composable
fun reducedMotion(): Boolean {
  val context = LocalContext.current
  return remember(context) {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
  }
}
