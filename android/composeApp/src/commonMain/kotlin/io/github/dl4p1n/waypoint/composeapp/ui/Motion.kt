package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset

/**
 * How the iPhone app moves: calm and short, 150 to 250 ms, decelerating, never bouncing. Pages crossfade, a page
 * opened over another slides in from the right and back out again, rows fade and slide into place, and bars and
 * sheets fade and slide from the edge they belong to.
 */
object Motion {
  /** Fades out, and small things like a colour or a line. */
  const val SHORT = 150

  /** Crossfades, the bar's raise, sheets. */
  const val MEDIUM = 200

  /** Slides and rows moving into place. */
  const val LONG = 250

  /** Decelerate: starts quick and settles, with no overshoot. */
  val Easing = LinearOutSlowInEasing

  fun <T> calm(millis: Int = MEDIUM): FiniteAnimationSpec<T> = tween(millis, easing = Easing)
}

/**
 * True when the phone asks for less motion (Settings > Accessibility > Motion > Reduce Motion), set by the app's
 * screen. The bottom bar's underline and label then switch instead of gliding and fading.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * A lazy row that fades in when it's added, slides to its new place when rows around it change (checked off,
 * hidden, moved), and fades out when it goes. [placement] off keeps a held row under the finger while it's dragged.
 */
fun LazyItemScope.calmItem(placement: Boolean = true): Modifier =
  Modifier.animateItem(
    fadeInSpec = Motion.calm(Motion.MEDIUM),
    placementSpec = if (placement) Motion.calm(Motion.LONG) else null,
    fadeOutSpec = Motion.calm(Motion.SHORT),
  )

/**
 * A page opened over another ([forward]) slides in from the right while the one under it drifts a little left and
 * fades; back slides it out to the right over the page coming back.
 */
fun <S> AnimatedContentTransitionScope<S>.push(forward: Boolean): ContentTransform {
  val slide = Motion.calm<IntOffset>(Motion.LONG)
  return if (forward) {
    (slideInHorizontally(slide) { it } + fadeIn(Motion.calm(Motion.MEDIUM))) togetherWith
      (slideOutHorizontally(slide) { -it / 4 } + fadeOut(Motion.calm(Motion.MEDIUM)))
  } else {
    (slideInHorizontally(slide) { -it / 4 } + fadeIn(Motion.calm(Motion.MEDIUM))) togetherWith
      (slideOutHorizontally(slide) { it } + fadeOut(Motion.calm(Motion.MEDIUM)))
  }.apply { targetContentZIndex = if (forward) 1f else -1f }
}

/** Two states of the same depth, such as one note swapped for another: a plain crossfade. */
fun <S> AnimatedContentTransitionScope<S>.swap(): ContentTransform =
  fadeIn(Motion.calm(Motion.MEDIUM)) togetherWith fadeOut(Motion.calm(Motion.SHORT))

/**
 * Shows [content] for [value] while it's there, opening and closing smoothly (the Undo bar), and keeps the last
 * value on show while it closes.
 */
@Composable
fun <T : Any> Appearing(value: T?, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
  // Not state: it only changes along with value, which already recomposes this.
  val kept = remember { Kept<T>() }
  if (value != null) kept.value = value
  val last = kept.value
  AnimatedVisibility(
    visible = value != null,
    modifier = modifier,
    enter = expandVertically(Motion.calm(Motion.MEDIUM)) + fadeIn(Motion.calm(Motion.MEDIUM)),
    exit = shrinkVertically(Motion.calm(Motion.MEDIUM)) + fadeOut(Motion.calm(Motion.SHORT)),
  ) {
    last?.let { content(it) }
  }
}

private class Kept<T : Any> {
  var value: T? = null
}
