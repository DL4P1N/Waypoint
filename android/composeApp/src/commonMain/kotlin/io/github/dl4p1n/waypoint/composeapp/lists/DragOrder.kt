package io.github.dl4p1n.waypoint.composeapp.lists

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.LaunchedEffect
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import io.github.dl4p1n.waypoint.core.Lists

/**
 * The Android app's DragOrder (ui/lists there), line for line. Hold a row and drag it to put the rows in a new
 * order, as the PC's lists are dragged. The rows sit in a plain Column, drawn in the order [shown] gives; while one
 * is held that's [keys], and on letting go the new order goes to onDrop. A row only passes rows [canSwap] allows,
 * such as an open entry past other open ones.
 */
@Stable
internal class DragOrder<K>(private val onDrop: (List<K>) -> Unit, private val canSwap: (K, K) -> Boolean) {
  var keys by mutableStateOf<List<K>>(emptyList())
    private set

  var dragging by mutableStateOf<K?>(null)
    private set

  var offset by mutableFloatStateOf(0f)
    private set

  /** The row just let go of, easing from where the finger left it into its place. */
  var settling by mutableStateOf<K?>(null)
    internal set

  /** How far [settling] still is from its place. */
  internal val settle = Animatable(0f)

  private val heights = mutableMapOf<K, Int>()

  /** The order the data last gave. */
  private var latest: List<K> = emptyList()

  /** An order dropped and not yet saved, kept on show so the rows don't jump back for a moment. */
  private var dropped by mutableStateOf<List<K>?>(null)

  /** The order to show: the data's [fresh] order, unless a row is held or a drop is still being saved. */
  fun shown(fresh: List<K>): List<K> {
    latest = fresh
    if (dragging != null) return keys
    val waiting = dropped
    if (waiting != null && waiting != fresh && waiting.toSet() == fresh.toSet()) return waiting
    if (waiting != null) dropped = null
    return fresh
  }

  internal fun measured(key: K, height: Int) {
    heights[key] = height
  }

  internal fun start(key: K) {
    settling = null
    keys = dropped ?: latest
    dragging = key
    offset = 0f
  }

  internal fun drag(by: Float) {
    val key = dragging ?: return
    offset += by
    val at = keys.indexOf(key)
    if (offset > 0 && at < keys.lastIndex) {
      val next = keys[at + 1]
      val height = heights[next] ?: return
      if (offset > height / 2f && canSwap(key, next)) {
        keys = keys.toMutableList().apply { add(at + 1, removeAt(at)) }
        offset -= height
      }
    } else if (offset < 0 && at > 0) {
      val before = keys[at - 1]
      val height = heights[before] ?: return
      if (-offset > height / 2f && canSwap(key, before)) {
        keys = keys.toMutableList().apply { add(at - 1, removeAt(at)) }
        offset += height
      }
    }
  }

  /**
   * Moves a row one place ([by] -1 up, 1 down) with no drag, for a screen reader's Move up and Move down. The same
   * order goes to onDrop as a drag would send; false when the row can't go that way or is being held.
   */
  internal fun move(key: K, by: Int): Boolean {
    if (dragging != null) return false
    val current = dropped ?: latest
    val next = Lists.moved(current, current.indexOf(key), by) { a, b -> canSwap(a, b) } ?: return false
    dropped = next
    onDrop(next)
    return true
  }

  /** Whether Move up ([by] -1) or Move down (1) has anywhere to go for [key]; it redraws as the order changes. */
  internal fun canMove(key: K, by: Int): Boolean {
    if (dragging != null) return false
    val current = dropped ?: latest
    return Lists.moved(current, current.indexOf(key), by) { a, b -> canSwap(a, b) } != null
  }

  internal fun end() {
    if (dragging == null) return
    val original = dropped ?: latest
    if (keys != original) {
      dropped = keys
      onDrop(keys)
    }
    settling = dragging
    settleFrom = offset
    dragging = null
    offset = 0f
  }

  /** Where [settling] was let go, from its place. */
  internal var settleFrom = 0f
    private set

  /** The row's own nudge: under the finger while it's held, easing back into place once it's let go. */
  internal fun shift(key: K): Float =
    when (key) {
      dragging -> offset
      settling -> settle.value
      else -> 0f
    }
}

@Composable
internal fun <K> rememberDragOrder(onDrop: (List<K>) -> Unit, canSwap: (K, K) -> Boolean = { _, _ -> true }): DragOrder<K> {
  val drop by rememberUpdatedState(onDrop)
  val swap by rememberUpdatedState(canSwap)
  val order = remember { DragOrder<K>({ drop(it) }, { a, b -> swap(a, b) }) }
  // A row let go of eases into its place rather than jumping there.
  LaunchedEffect(order.settling) {
    if (order.settling == null) return@LaunchedEffect
    order.settle.snapTo(order.settleFrom)
    order.settle.animateTo(0f, Motion.calm(Motion.ROW))
    order.settling = null
  }
  return order
}

/** Makes a row one that can be held and dragged in [order]. */
internal fun <K> Modifier.dragToReorder(order: DragOrder<K>, key: K, haptics: (() -> Unit)? = null): Modifier =
  this.onSizeChanged { order.measured(key, it.height) }
    .zIndex(if (order.dragging == key || order.settling == key) 1f else 0f)
    .graphicsLayer { translationY = order.shift(key) }
    .semantics {
      customActions =
        buildList {
          if (order.canMove(key, -1)) add(CustomAccessibilityAction(Lists.MOVE_UP) { order.move(key, -1) })
          if (order.canMove(key, 1)) add(CustomAccessibilityAction(Lists.MOVE_DOWN) { order.move(key, 1) })
        }
    }
    .pointerInput(key) {
      detectDragGesturesAfterLongPress(
        onDragStart = {
          haptics?.invoke()
          order.start(key)
        },
        onDragEnd = { order.end() },
        onDragCancel = { order.end() },
      ) { change, amount ->
        change.consume()
        order.drag(amount.y)
      }
    }

/** The long-press buzz for picking a row up. */
@Composable
internal fun dragHaptics(): () -> Unit {
  val haptic = LocalHapticFeedback.current
  return { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
}
