package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.look.CalmMotion

/**
 * How the iPhone app moves (docs/design/look.md, Motion; the numbers are the shared [CalmMotion]): calm and short,
 * 120 to 250 ms, decelerating, never bouncing. A page from More fades up and slides 10 dp in from the right; a page
 * opened over another slides in from the right and back out again; rows fade in and fold away; cards, bars and notes
 * fade and lift in; dialogs fade up from 98%; sheets slide up from the bottom; chevrons turn; colours fade; a press
 * fades a fill in and out. With Reduce Motion ([Motion.reduced]) every one of these lands at once.
 */
object Motion {
  /** Fades out, and small things like a colour or a tick. */
  const val SHORT = CalmMotion.QUICK_MS

  /** Crossfades, the bar's raise, a bar or section opening. */
  const val MEDIUM = CalmMotion.FADE_MS

  /** Slides: a page over another, a sheet, rows moving into place. */
  const val LONG = CalmMotion.SLIDE_MS

  /** A row coming or folding away, a card lifting in, a chevron turning, a dialog fading up. */
  const val ROW = CalmMotion.ROW_MS

  /** A page coming in. */
  const val PAGE = CalmMotion.PAGE_MS

  /** Decelerate: starts quick and settles, with no overshoot. */
  val Easing = LinearOutSlowInEasing

  /**
   * True when the phone asks for less motion (Settings > Accessibility > Motion > Reduce Motion), kept by the app's
   * screen (MainViewController) as it changes. State, so a change redraws whatever moves.
   */
  var reduced by mutableStateOf(false)

  /** An eased animation over [millis], or none at all with Reduce Motion. */
  fun <T> calm(millis: Int = MEDIUM): FiniteAnimationSpec<T> = if (reduced) snap() else tween(millis, easing = Easing)
}

/**
 * True when the phone asks for less motion, provided by the app's screen from [Motion.reduced]. The bottom bar's
 * underline and label then switch instead of gliding and fading.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

/** How far things settle as they come in ([CalmMotion.SETTLE_DP]), in pixels. */
@Composable
fun settlePx(): Int = with(LocalDensity.current) { CalmMotion.SETTLE_DP.dp.roundToPx() }

/**
 * A lazy row that fades in when it's added, slides to its new place when rows around it change (checked off,
 * hidden, moved), and fades away as the rows under it close the gap. [placement] off keeps a held row under the
 * finger while it's dragged. With Reduce Motion, rows simply change.
 */
fun LazyItemScope.calmItem(placement: Boolean = true): Modifier =
  if (Motion.reduced) {
    Modifier
  } else {
    Modifier.animateItem(
      fadeInSpec = Motion.calm(Motion.ROW),
      placementSpec = if (placement) Motion.calm(Motion.LONG) else null,
      fadeOutSpec = Motion.calm(Motion.ROW),
    )
  }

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
  }.apply { targetContentZIndex = if (forward) 1f else -1f } using calmSize()
}

/** Two states of the same depth, such as one note swapped for another: a plain crossfade. */
fun <S> AnimatedContentTransitionScope<S>.swap(): ContentTransform =
  fadeIn(Motion.calm(Motion.MEDIUM)) togetherWith fadeOut(Motion.calm(Motion.SHORT)) using calmSize()

/** A change of size between two states follows the same calm easing (Compose's own is a spring). */
fun calmSize(): SizeTransform = SizeTransform { _, _ -> Motion.calm(Motion.MEDIUM) }

/** A page coming in from More: it fades up and slides [slidePx] in from the right over 240 ms; the old one fades. */
fun <S> AnimatedContentTransitionScope<S>.arrive(slidePx: Int): ContentTransform =
  (fadeIn(Motion.calm(Motion.PAGE)) + slideInHorizontally(Motion.calm(Motion.PAGE)) { slidePx }) togetherWith fadeOut(Motion.calm(Motion.SHORT)) using calmSize()

/** How far a page slides as it comes in ([CalmMotion.PAGE_SLIDE_DP]), in pixels. */
@Composable
fun pageSlidePx(): Int = with(LocalDensity.current) { CalmMotion.PAGE_SLIDE_DP.dp.roundToPx() }

/** A dialog opening: it fades up from 98% of its size, rising a few dp. */
fun dialogEnter(settle: Int): EnterTransition =
  fadeIn(Motion.calm(Motion.ROW)) + scaleIn(Motion.calm(Motion.ROW), initialScale = CalmMotion.OPEN_FROM_SCALE) + slideInVertically(Motion.calm(Motion.ROW)) { settle }

/** A dialog closing: it fades back down to 98%. */
fun dialogExit(): ExitTransition = fadeOut(Motion.calm(Motion.SHORT)) + scaleOut(Motion.calm(Motion.SHORT), targetScale = CalmMotion.OPEN_FROM_SCALE)

/** Something opening in place (a bar, a card, a note under a box): it unfolds, fading in and lifting [settle] px. */
fun unfold(settle: Int): EnterTransition =
  expandVertically(Motion.calm(Motion.MEDIUM), expandFrom = Alignment.Top) + fadeIn(Motion.calm(Motion.MEDIUM)) + slideInVertically(Motion.calm(Motion.MEDIUM)) { settle }

/** Something closing in place: it folds up as it fades. */
fun fold(): ExitTransition = shrinkVertically(Motion.calm(Motion.ROW), shrinkTowards = Alignment.Top) + fadeOut(Motion.calm(Motion.SHORT))

/**
 * Shows [content] for [value] while it's there, opening and closing smoothly (the Undo bar, a status line), and keeps
 * the last value on show while it closes.
 */
@Composable
fun <T : Any> Appearing(value: T?, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
  // Not state: it only changes along with value, which already recomposes this.
  val kept = remember { Kept<T>() }
  if (value != null) kept.value = value
  val last = kept.value
  AnimatedVisibility(visible = value != null, modifier = modifier.ignoringTaps(value == null), enter = unfold(settlePx()), exit = fold()) { last?.let { content(it) } }
}

/**
 * A page opened over the one showing (the Edit form), for [value] while it's there: it slides in from the right and
 * back out again, as [push] does, and keeps the last value on show while it goes.
 */
@Composable
fun <T : Any> OpenedOver(value: T?, content: @Composable (T) -> Unit) {
  val kept = remember { Kept<T>() }
  if (value != null) kept.value = value
  val last = kept.value
  AnimatedVisibility(
    visible = value != null,
    modifier = Modifier.fillMaxSize().ignoringTaps(value == null),
    enter = slideInHorizontally(Motion.calm(Motion.LONG)) { it } + fadeIn(Motion.calm(Motion.MEDIUM)),
    exit = slideOutHorizontally(Motion.calm(Motion.LONG)) { it } + fadeOut(Motion.calm(Motion.MEDIUM)),
  ) {
    last?.let { shown -> key(shown) { content(shown) } }
  }
}

/**
 * Something on its way out ([leaving]) still folds and fades where it was, but a tap on it does nothing, so a second
 * Remove can't land on a row that's already been taken away (and clear the Undo bar the first one brought).
 */
fun Modifier.ignoringTaps(leaving: Boolean): Modifier =
  if (!leaving) this
  else
    pointerInput(Unit) {
      awaitPointerEventScope {
        // Taken before the row's own buttons see it.
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
      }
    }

/**
 * [content] while [visible], opening and closing smoothly; [sideways] widens and narrows it instead, for a button
 * that comes and goes in a row.
 */
@Composable
fun Reveal(visible: Boolean, modifier: Modifier = Modifier, sideways: Boolean = false, content: @Composable AnimatedVisibilityScope.() -> Unit) {
  if (sideways) {
    AnimatedVisibility(
      visible,
      modifier.ignoringTaps(!visible),
      enter = expandHorizontally(Motion.calm(Motion.ROW), expandFrom = Alignment.Start) + fadeIn(Motion.calm(Motion.ROW)),
      exit = shrinkHorizontally(Motion.calm(Motion.ROW), shrinkTowards = Alignment.Start) + fadeOut(Motion.calm(Motion.SHORT)),
      content = content,
    )
  } else {
    AnimatedVisibility(visible, modifier.ignoringTaps(!visible), enter = unfold(settlePx()), exit = fold(), content = content)
  }
}

/** A page's content once it has loaded ([loaded]): it fades in rather than appearing all at once. */
@Composable
fun Loaded(loaded: Boolean, modifier: Modifier = Modifier, content: @Composable AnimatedVisibilityScope.() -> Unit) {
  AnimatedVisibility(loaded, modifier, enter = fadeIn(Motion.calm(Motion.MEDIUM)), exit = fadeOut(Motion.calm(Motion.SHORT)), content = content)
}

/** Words or a part that changes ([value]), crossfading from the old to the new; the size follows calmly. */
@Composable
fun <T> Changing(value: T, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
  AnimatedContent(value, modifier, transitionSpec = { swap() }, label = "changing") { content(it) }
}

/** [target], fading to it from the colour before over [millis] (a picked fill, a frame, words turning quiet). */
@Composable
fun calmColor(target: Color, millis: Int = Motion.SHORT): Color = animateColorAsState(target, Motion.calm(millis), label = "colour").value

/**
 * Rows outside a lazy list, one per item in [items] told apart by [key]: a new one opens and fades in, and one that
 * goes folds up where it was before it's dropped. The rows there at first simply show. [row] gets whether it's the
 * first row shown, for a rule between rows.
 */
@Composable
fun <T> FoldingRows(items: List<T>, key: (T) -> Any, row: @Composable (item: T, first: Boolean) -> Unit) {
  val held = remember { Held<T>() }
  var dropped by remember { mutableIntStateOf(0) }
  // Read so a row finished folding redraws the rest.
  dropped.let {}
  val now = items.map(key)
  val current = now.toSet()
  items.forEach { held.items[key(it)] = it }
  val order = CalmMotion.withLeaving(held.order, now)
  held.order = order
  val started = held.started
  SideEffect { held.started = true }
  order.forEachIndexed { index, k ->
    val item = held.items[k] ?: return@forEachIndexed
    key(k) {
      val shown = k in current
      val state = remember { MutableTransitionState(!started) }
      state.targetState = shown
      AnimatedVisibility(state, Modifier.ignoringTaps(!shown), enter = unfold(settlePx()), exit = fold()) { row(item, index == 0) }
      if (!shown) {
        LaunchedEffect(state) {
          snapshotFlow { state.isIdle && !state.currentState }.collect { gone ->
            if (gone) {
              held.order = held.order - k
              held.items.remove(k)
              dropped++
            }
          }
        }
      }
    }
  }
}

private class Held<T> {
  var order: List<Any> = emptyList()
  val items = HashMap<Any, T>()
  var started = false
}

private class Kept<T : Any> {
  var value: T? = null
}
