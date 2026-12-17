package io.github.dl4p1n.waypoint.ui.common

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.look.CalmMotion

/**
 * The app's motion: short and calm, with no bounce or overshoot (docs/design/look.md, Motion). Things that arrive ease
 * out into place; a press fades its fill in quickly and out a little slower. The numbers are the shared [CalmMotion],
 * the same on the iPhone. When the phone's animations are off ("Remove animations", an animator duration scale of 0)
 * [reducedMotion] is true and every helper here lands its change at once.
 */
object Motion {
  /** Small things: a dot, the bar's active mark, a row's fill. */
  const val SHORT = 150

  /** Most moves: switching pages, a row coming or going, a section opening. */
  const val MEDIUM = 220

  /** The largest move: a sheet rising, a screen pushed over another. */
  const val LONG = 250

  const val PRESS_IN = CalmMotion.PRESS_IN_MS
  const val PRESS_OUT = CalmMotion.PRESS_OUT_MS
  const val FOLD = CalmMotion.ROW_MS
  const val DIALOG = CalmMotion.ROW_MS
  const val PAGE = CalmMotion.PAGE_MS
  const val APPEAR = CalmMotion.ROW_MS

  val PageRise = CalmMotion.PAGE_SLIDE_DP.dp
  val RowSettle = CalmMotion.SETTLE_DP.dp
  /** How far a card, bar or note lifts as it appears: a few dp, less than a row's settle. */
  val Lift = 4.dp

  val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
  val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
  val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

  /** The look's cubic ease-out: fast at the start, settling gently. */
  val EaseOut: Easing = CubicBezierEasing(0.33f, 1f, 0.68f, 1f)

  /** The quintic ease-out, for dialogs and pages. */
  val EaseOutQuint: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

  fun <T> standard(duration: Int = MEDIUM): FiniteAnimationSpec<T> = tween(duration, easing = Standard)

  fun <T> enter(duration: Int = MEDIUM, delay: Int = 0): FiniteAnimationSpec<T> = tween(duration, delay, EmphasizedDecelerate)

  fun <T> exit(duration: Int = SHORT): FiniteAnimationSpec<T> = tween(duration, easing = EmphasizedAccelerate)

  /** The look's ease-out over [duration]. */
  fun <T> calm(duration: Int = APPEAR, delay: Int = 0): FiniteAnimationSpec<T> = tween(duration, delay, EaseOut)

  /** A press fill: in over 120 ms while held, out over 200 ms once let go. */
  fun <T> press(pressed: Boolean): FiniteAnimationSpec<T> = tween(if (pressed) PRESS_IN else PRESS_OUT, easing = EaseOut)

  /** For LazyColumn rows' animateItem: rows fade in, fold away over 180 ms, and slide to their new places. */
  val rowFade: FiniteAnimationSpec<Float> = tween(APPEAR, easing = EaseOut)
  val rowFold: FiniteAnimationSpec<Float> = tween(FOLD, easing = EaseOut)
  val rowPlace: FiniteAnimationSpec<IntOffset> = tween(APPEAR, easing = EaseOut)

  /** For animateContentSize: a section opening or closing. */
  val resize: FiniteAnimationSpec<IntSize> = tween(APPEAR, easing = EaseOut)
}

/** Whether the phone asks for no motion. The theme provides it, kept live; a test may provide true. */
val LocalReducedMotion = compositionLocalOf<Boolean?> { null }

/**
 * True when the phone's animations are off (Settings > Accessibility > Remove animations, or an animator duration
 * scale of 0). Compose already skips its own animations then; every helper in this file also checks it, so a change
 * lands at once, and it covers what isn't an animation, such as the bottom bar's label that would otherwise fade away.
 */
@Composable
fun reducedMotion(): Boolean {
  LocalReducedMotion.current?.let { return it }
  val context = LocalContext.current
  return remember(context) { animatorScale(context) == 0f }
}

private fun animatorScale(context: android.content.Context): Float =
  Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

/** Provides [LocalReducedMotion] to [content], following the phone's setting while the screen is up. */
@Composable
fun ProvideReducedMotion(content: @Composable () -> Unit) {
  if (LocalReducedMotion.current != null) return content()
  val context = LocalContext.current
  var off by remember(context) { mutableStateOf(animatorScale(context) == 0f) }
  DisposableEffect(context) {
    val resolver = context.contentResolver
    val watcher =
      object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
          off = animatorScale(context) == 0f
        }
      }
    resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, watcher)
    onDispose { resolver.unregisterContentObserver(watcher) }
  }
  CompositionLocalProvider(LocalReducedMotion provides off, content = content)
}

// ---- Colours ----

/** A press fill: [held] fades in over 120 ms while pressed and back to [rest] over 200 ms. */
@Composable
fun pressColor(pressed: Boolean, rest: Color, held: Color): Color {
  val reduce = reducedMotion()
  val color by animateColorAsState(if (pressed) held else rest, if (reduce) snap() else Motion.press(pressed), label = "press")
  return color
}

/** A colour that changes calmly: a picked chip's fill, a row's words turning grey as it's done. */
@Composable
fun calmColor(target: Color, duration: Int = Motion.SHORT): Color {
  val reduce = reducedMotion()
  val color by animateColorAsState(target, if (reduce) snap() else Motion.calm(duration), label = "calm colour")
  return color
}

/** A number that eases to [target]: a bar's fill, a chevron's turn, a mark fading in. */
@Composable
fun calmFloat(target: Float, duration: Int = Motion.APPEAR): Float {
  val reduce = reducedMotion()
  val value by animateFloatAsState(target, if (reduce) snap() else Motion.calm(duration), label = "calm value")
  return value
}

// ---- Things that appear and go ----

/**
 * A card, bar, banner or note coming in: it fades and lifts a few dp while the space for it opens. With [fold] off
 * (a button in a row) its space is simply there.
 */
@Composable
fun appearIn(fold: Boolean = true): EnterTransition {
  if (reducedMotion()) return EnterTransition.None
  val lift = with(LocalDensity.current) { Motion.Lift.roundToPx() }
  val rise = fadeIn(Motion.calm(Motion.APPEAR)) + slideInVertically(Motion.calm(Motion.APPEAR)) { lift }
  return if (fold) rise + expandVertically(Motion.calm(Motion.APPEAR), expandFrom = Alignment.Top) else rise
}

/** The same going: it fades and folds up over 180 ms. */
@Composable
fun appearOut(fold: Boolean = true): ExitTransition {
  if (reducedMotion()) return ExitTransition.None
  val fade = fadeOut(Motion.calm(Motion.FOLD))
  return if (fold) fade + shrinkVertically(Motion.calm(Motion.FOLD), shrinkTowards = Alignment.Top) else fade
}

/**
 * [content] while [visible], fading and lifting in as it appears and folding away as it goes. Shown from the start,
 * it's simply there: only a change moves.
 */
@Composable
fun Appear(visible: Boolean, modifier: Modifier = Modifier, fold: Boolean = true, content: @Composable () -> Unit) {
  // Something the first read brings a moment after the page is up (a card, a list's note) is simply there too, so a
  // page opening doesn't shuffle; only a change after that moves.
  val made = remember { System.nanoTime() }
  var state by remember { mutableStateOf(MutableTransitionState(visible)) }
  if (visible && !state.currentState && !state.targetState && System.nanoTime() - made < FIRST_READ_NS) state = MutableTransitionState(true)
  state.targetState = visible
  AnimatedVisibility(state, modifier.ignoringTaps(!visible), enter = appearIn(fold), exit = appearOut(fold), label = "appear") { content() }
}

/**
 * Something on its way out ([leaving]) still fades and folds where it was, but a tap on it does nothing, so a second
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

/** Anything that comes this soon after it's first composed is the first read, not a change. */
private const val FIRST_READ_NS = 400_000_000L

/** [content] for [value] while there is one; the last value stays on show while it folds away. */
@Composable
fun <T : Any> AppearWith(value: T?, modifier: Modifier = Modifier, fold: Boolean = true, content: @Composable (T) -> Unit) {
  val holder = remember { Last<T>() }
  if (value != null) holder.value = value
  Appear(value != null, modifier, fold) { holder.value?.let { content(it) } }
}

private class Last<T>(var value: T? = null)

// ---- Rows ----

/** A LazyColumn row's motion: it fades in, folds away over 180 ms, and slides to a new place. [held] rows follow the finger instead. */
fun LazyItemScope.calmItem(held: Boolean = false): Modifier =
  Modifier.animateItem(fadeInSpec = Motion.rowFade, placementSpec = if (held) null else Motion.rowPlace, fadeOutSpec = Motion.rowFold)

/**
 * Which rows are new since the list last changed, so they can [settleIn]. The first keys seen are none of them new: a
 * page opening, or rows scrolled into view, don't move.
 */
@Stable
class Arrivals<K> internal constructor() {
  private var seen: Set<K>? = null
  private var fresh: Set<K> = emptySet()
  private var at = 0L

  internal fun update(keys: Collection<K>) {
    val before = seen
    seen = keys.toSet()
    fresh = if (before == null) emptySet() else keys.filterNotTo(HashSet()) { it in before }
    at = System.nanoTime()
  }

  /** Whether [key] has just arrived. A row added off screen and scrolled to later has long since settled. */
  fun isNew(key: K): Boolean = key in fresh && System.nanoTime() - at < SETTLE_WINDOW_NS

  private companion object {
    const val SETTLE_WINDOW_NS = 400_000_000L
  }
}

@Composable
fun <K> rememberArrivals(keys: Collection<K>): Arrivals<K> {
  val arrivals = remember { Arrivals<K>() }
  remember(keys) { arrivals.update(keys) }
  return arrivals
}

/**
 * A new row settles 6 dp down into place. Rows that were already there don't move. A LazyColumn row fades in with
 * [calmItem]; anywhere else, [fade] fades it in too.
 */
fun Modifier.settleIn(arriving: Boolean, fade: Boolean = false): Modifier = composed {
  val reduce = reducedMotion()
  val offset = remember { Animatable(if (arriving && !reduce) 1f else 0f) }
  LaunchedEffect(Unit) { if (offset.value != 0f) offset.animateTo(0f, Motion.calm(Motion.APPEAR)) }
  val settle = with(LocalDensity.current) { Motion.RowSettle.toPx() }
  graphicsLayer {
    translationY = -offset.value * settle
    if (fade) alpha = 1f - offset.value
  }
}

/**
 * Rows in a plain Column (Settings' lists, Edit's steps), keyed by [key]: a new one fades and lifts in as its space
 * opens, and one taken away fades and folds up where it was before the rows under it close the gap. The rows there
 * when it's first shown, or that the first read brings a moment later, are simply there.
 */
@Composable
fun <T> CalmRows(items: List<T>, key: (T) -> Any, content: @Composable (T) -> Unit) {
  val rows = remember { CalmRowList<T>() }
  val enter = appearIn()
  val exit = appearOut()
  for (row in rows.merge(items, key)) {
    androidx.compose.runtime.key(row.key) {
      AnimatedVisibility(row.state, Modifier.ignoringTaps(!row.state.targetState), enter = enter, exit = exit, label = "row") { content(row.item) }
    }
  }
}

private class CalmRow<T>(val key: Any, var item: T, shown: Boolean) {
  val state = MutableTransitionState(shown)
}

private class CalmRowList<T> {
  private var rows: List<CalmRow<T>>? = null
  private val made = System.nanoTime()

  /** The rows to draw: [items] in their order, with any just taken away kept where they were until they've folded up. */
  fun merge(items: List<T>, key: (T) -> Any): List<CalmRow<T>> {
    val before = rows
    val old = before.orEmpty().associateBy { it.key }
    val merged =
      items.mapTo(ArrayList()) { item ->
        val k = key(item)
        (old[k] ?: CalmRow(k, item, shown = before == null || System.nanoTime() - made < FIRST_READ_NS)).also {
          it.item = item
          it.state.targetState = true
        }
      }
    val kept = merged.mapTo(HashSet()) { it.key }
    // Rows taken away stay where they were (the shared order, as on the iPhone) until they've folded up.
    val leaving =
      before.orEmpty().filter { row ->
        row.key !in kept && (row.state.currentState || row.state.targetState)
      }.onEach { it.state.targetState = false }.associateBy { it.key }
    val byKey = merged.associateBy { it.key } + leaving
    val order = CalmMotion.withLeaving(before.orEmpty().map { it.key }.filter { it in byKey }, merged.map { it.key })
    merged.clear()
    order.forEach { key -> byKey[key]?.let(merged::add) }
    rows = merged
    return merged
  }

}

// ---- Dialogs ----

/** A dialog or sheet fading up from 98% of its size over 180 ms as it opens. Put it on the dialog's own surface. */
fun Modifier.dialogIn(): Modifier = composed {
  val reduce = reducedMotion()
  val shown = remember { Animatable(if (reduce) 1f else 0f) }
  LaunchedEffect(Unit) { shown.animateTo(1f, tween(Motion.DIALOG, easing = Motion.EaseOutQuint)) }
  graphicsLayer {
    val p = shown.value
    alpha = p
    val scale = CalmMotion.OPEN_FROM_SCALE + (1f - CalmMotion.OPEN_FROM_SCALE) * p
    scaleX = scale
    scaleY = scale
  }
}

// ---- Views that change in place ----

/**
 * A new view of the same page (another week, a filter, a section): the new one fades up 10 dp over 240 ms while the
 * old one fades quickly away. [direction] slides it in from the end (1) or the start (-1) instead. [rise] is 10 dp in
 * pixels; with [reduce] nothing moves.
 */
fun pageSwap(rise: Int, reduce: Boolean, direction: Int = 0): ContentTransform {
  val sizes = SizeTransform(clip = false) { _, _ -> snap() }
  if (reduce) return ContentTransform(EnterTransition.None, ExitTransition.None, sizeTransform = sizes)
  val page = tween<IntOffset>(Motion.PAGE, easing = Motion.EaseOutQuint)
  val enter =
    fadeIn(tween(Motion.PAGE, easing = Motion.EaseOutQuint)) +
      if (direction == 0) slideInVertically(page) { rise } else slideInHorizontally(page) { rise * direction }
  return ContentTransform(enter, fadeOut(tween(90, easing = Motion.EaseOut)), sizeTransform = sizes)
}

/**
 * [content] for [target], swapping calmly ([pageSwap]) when [key] of it changes; other changes simply redraw.
 * [direction] says which way a change goes: 1 forward, -1 back, 0 neither.
 */
@Composable
fun <T> PageSwap(
  target: T,
  modifier: Modifier = Modifier,
  direction: (from: T, to: T) -> Int = { _, _ -> 0 },
  key: (T) -> Any? = { it },
  content: @Composable (T) -> Unit,
) {
  val reduce = reducedMotion()
  val rise = with(LocalDensity.current) { Motion.PageRise.roundToPx() }
  AnimatedContent(
    target,
    modifier,
    transitionSpec = { pageSwap(rise, reduce, direction(initialState, targetState)) },
    contentAlignment = Alignment.TopStart,
    contentKey = key,
    label = "page swap",
  ) {
    content(it)
  }
}

/** A figure that changes: the old number fades out as the new one fades in, rising a few dp. */
@Composable
fun <T> CalmChange(target: T, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
  val reduce = reducedMotion()
  val rise = with(LocalDensity.current) { Motion.Lift.roundToPx() }
  AnimatedContent(
    target,
    modifier,
    transitionSpec = {
      if (reduce) ContentTransform(EnterTransition.None, ExitTransition.None, sizeTransform = SizeTransform(clip = false) { _, _ -> snap() })
      else ContentTransform(fadeIn(Motion.calm(Motion.APPEAR)) + slideInVertically(Motion.calm(Motion.APPEAR)) { rise }, fadeOut(Motion.calm(Motion.SHORT)), sizeTransform = SizeTransform(clip = false))
    },
    contentAlignment = Alignment.TopStart,
    label = "calm change",
  ) {
    content(it)
  }
}

// ---- A list's view changing ----

/**
 * A view of a list's rows (Budget's section and month): when [key] changes, the old rows go at once and the new ones
 * fade up 10 dp over 240 ms. Rows added with [entering] follow it; rows outside it (the section picker) stay still.
 */
@Stable
class ViewEntrance internal constructor(key: Any?) {
  internal var reduce = false
  internal val progress = Animatable(1f)
  internal var started by mutableStateOf(key)
  internal var latest: Any? = key
}

@Composable
fun rememberViewEntrance(key: Any?): ViewEntrance {
  val reduce = reducedMotion()
  val entrance = remember { ViewEntrance(key) }
  entrance.latest = key
  entrance.reduce = reduce
  LaunchedEffect(key) {
    if (entrance.started == key) return@LaunchedEffect
    if (reduce) {
      entrance.progress.snapTo(1f)
      entrance.started = key
      return@LaunchedEffect
    }
    entrance.progress.snapTo(0f)
    entrance.started = key
    entrance.progress.animateTo(1f, tween(Motion.PAGE, easing = Motion.EaseOutQuint))
  }
  return entrance
}

/** Adds [block]'s rows, each with [calmItem] and following [entrance]. */
fun LazyListScope.entering(entrance: ViewEntrance, block: LazyListScope.() -> Unit) {
  EnteringScope(this, entrance).block()
}

private class EnteringScope(private val base: LazyListScope, private val entrance: ViewEntrance) : LazyListScope by base {
  override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
    val view = entrance.latest
    val shown = entrance
    base.item(key, contentType) { EnteringItem(shown, view) { content() } }
  }

  override fun items(count: Int, key: ((index: Int) -> Any)?, contentType: (index: Int) -> Any?, itemContent: @Composable LazyItemScope.(index: Int) -> Unit) {
    val view = entrance.latest
    val shown = entrance
    base.items(count, key, contentType) { index -> EnteringItem(shown, view) { itemContent(index) } }
  }
}

/** One row of [entering]: hidden while its view is on its way out, fading up with [entrance] as its view comes in. */
@Composable
private fun LazyItemScope.EnteringItem(entrance: ViewEntrance, view: Any?, content: @Composable () -> Unit) {
  val rise = with(LocalDensity.current) { Motion.PageRise.toPx() }
  androidx.compose.foundation.layout.Box(
    calmItem().graphicsLayer {
      val shown =
        when {
          view == entrance.started -> entrance.progress.value
          view == entrance.latest && entrance.reduce -> 1f
          else -> 0f
        }
      alpha = shown
      translationY = (1f - shown) * rise
    }
  ) {
    content()
  }
}
