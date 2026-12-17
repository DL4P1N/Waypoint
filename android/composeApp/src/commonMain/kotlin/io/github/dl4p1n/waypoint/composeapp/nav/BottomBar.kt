package io.github.dl4p1n.waypoint.composeapp.nav

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.LocalReduceMotion
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import io.github.dl4p1n.waypoint.composeapp.ui.NavIcon
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.nav.BarGlide
import kotlin.math.abs
import kotlinx.coroutines.delay

/** The underline's glide: quick to start, settling softly. */
private val Glide = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/**
 * The bar at the bottom of every page: Home, To do, Week, Budget and More as icons only, the others quiet grey. The
 * item that becomes highlighted (a tap, a finger dragged along the bar, a swipe between pages) turns white, lifts its
 * icon and fades its label in under it; a moment after the last change the label fades and the icon settles. One
 * 2 dp white underline glides under the highlighted item: with a finger on the bar or the pages' swipe as it goes, and
 * to a tapped item. [budgetAlert] puts a small round red dot at the banknote's top right, for a payment that needs an
 * answer. With Reduce Motion the underline and label switch at once, and the page's own label stays.
 *
 * [active] is the button selected (More while its sheet is open); [current] the one for the page showing, where the
 * underline rests. [swipe], while the pages are being swiped, gives the swipe's bar position. Letting go of a finger
 * dragged along the bar picks the item under it with [onPick]. The home indicator's room is under it, kept by the
 * app's shell.
 */
@Composable
fun BottomBar(
  active: Tab,
  onPick: (Tab) -> Unit,
  modifier: Modifier = Modifier,
  budgetAlert: Boolean = false,
  current: Tab = active,
  swipe: (() -> Float)? = null,
) {
  val colors = WaypointTheme.colors
  val reduce = LocalReduceMotion.current
  val count = Tab.entries.size
  val restIndex = current.ordinal
  val glide = remember { Animatable(restIndex.toFloat()) }
  var scrub by remember { mutableStateOf<Float?>(null) }
  var taps by remember { mutableIntStateOf(0) }
  val swiping = swipe != null
  val swipeNow by rememberUpdatedState(swipe)

  LaunchedEffect(swiping) {
    if (swiping) snapshotFlow { swipeNow?.invoke() }.collect { if (it != null) glide.snapTo(it) }
  }
  LaunchedEffect(reduce) {
    var was: Float? = null
    snapshotFlow { scrub }.collect { at ->
      // The finger's first spot is reached quickly, then followed exactly.
      if (at != null) if (was == null && !reduce) glide.animateTo(at, tween(Motion.SHORT, easing = Glide)) else glide.snapTo(at)
      was = at
    }
  }
  LaunchedEffect(restIndex, swiping, scrub == null) {
    if (!swiping && scrub == null) glide.animateTo(restIndex.toFloat(), if (reduce) snap() else tween(BarGlide.GLIDE_MS, easing = Glide))
  }
  val position = scrub ?: if (swiping) glide.value else null
  val lit = position?.let { BarGlide.nearest(it, count) } ?: active.ordinal
  val holding = scrub != null || swiping

  var fresh by remember { mutableStateOf(false) }
  var started by remember { mutableStateOf(false) }
  LaunchedEffect(lit, taps, holding) {
    // Opening the app shows icons only.
    if (!started) {
      started = true
      if (taps == 0 && !holding) return@LaunchedEffect
    }
    fresh = true
    if (!holding) {
      delay(BarGlide.LABEL_HOLD_MS)
      fresh = false
    }
  }
  val labelled = BarGlide.labelFor(lit, active.ordinal, fresh, reduce)

  val ink = colors.text
  val pick by rememberUpdatedState(onPick)
  Column(modifier.fillMaxWidth().background(colors.background)) {
    Rule()
    Row(
      Modifier.fillMaxWidth()
        .padding(horizontal = 2.dp, vertical = 4.dp)
        .pointerInput(count) {
          // A finger dragged along the bar: the underline follows it, and letting go picks the item under it. A tap
          // is left to the item itself.
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var dragging = false
            var released = false
            try {
              while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                val at = BarGlide.slotAt(change.position.x, size.width.toFloat(), count)
                if (!change.pressed) {
                  if (dragging) {
                    change.consume()
                    released = true
                    scrub = null
                    taps++
                    pick(Tab.entries[BarGlide.nearest(at, count)])
                  }
                  break
                }
                if (!dragging && abs(change.position.x - down.position.x) > viewConfiguration.touchSlop) dragging = true
                if (dragging) {
                  change.consume()
                  scrub = at
                }
              }
            } finally {
              // Cancelled: back to the page showing.
              if (dragging && !released) scrub = null
            }
          }
        }
        .drawWithContent {
          drawContent()
          val slot = size.width / count
          val shown = BarGlide.shownPosition(glide.value, count, reduce)
          val line = 2.dp.toPx()
          drawRect(ink, Offset(BarGlide.lineStart(shown, slot), size.height - line - 3.dp.toPx()), Size(BarGlide.lineWidth(slot), line))
        }
        .selectableGroup()
    ) {
      Tab.entries.forEach { tab ->
        BarItem(
          tab,
          active = tab == active,
          lit = tab.ordinal == lit,
          labelled = tab.ordinal == labelled,
          reduce = reduce,
          alert = tab == Tab.Budget && budgetAlert,
          onClick = {
            taps++
            onPick(tab)
          },
        )
      }
    }
  }
}

@Composable
private fun RowScope.BarItem(tab: Tab, active: Boolean, lit: Boolean, labelled: Boolean, reduce: Boolean, alert: Boolean, onClick: () -> Unit) {
  val colors = WaypointTheme.colors
  fun <T> spec(millis: Int): AnimationSpec<T> = if (reduce) snap() else tween(millis, easing = Motion.Easing)
  val lift by animateFloatAsState(if (labelled) 1f else 0f, spec(BarGlide.LIFT_MS), label = "lift")
  val shown by animateFloatAsState(if (labelled) 1f else 0f, spec(BarGlide.LABEL_FADE_MS), label = "label")
  val ink by animateColorAsState(if (lit) colors.text else colors.quiet, spec(Motion.SHORT), label = "ink")
  val label = WaypointTheme.type.labelMedium.copy(fontSize = 11.5.sp, lineHeight = 14.sp)
  Box(
    Modifier.weight(1f)
      .heightIn(min = 54.dp)
      .focusOutline()
      .selectable(selected = active, role = Role.Tab, onClick = onClick)
      // The label and the red dot are said even while the label is hidden.
      .semantics { contentDescription = if (alert) "${tab.label}, a payment to sort out" else tab.label },
    contentAlignment = Alignment.Center,
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
      // At rest the icon sits lower, in the middle; it lifts as its label comes, and the red dot with it.
      Box(Modifier.graphicsLayer { translationY = (1f - lift) * BarGlide.REST_DROP_DP.dp.toPx() }) {
        NavIcon(tab.icon, ink)
        // The red dot fades in when a payment needs an answer, and out once it's answered.
        val dot by animateFloatAsState(if (alert) 1f else 0f, spec(Motion.ROW), label = "dot")
        if (dot > 0f) Box(Modifier.align(Alignment.TopEnd).offset(x = 7.dp, y = (-1).dp).size(8.dp).graphicsLayer { alpha = dot }.clip(CircleShape).background(colors.urgent))
      }
      // Two lines at most, so a large text size wraps the label instead of cutting it off.
      Words(tab.label, label, Modifier.graphicsLayer { alpha = shown }.clearAndSetSemantics {}, color = ink, align = TextAlign.Center, maxLines = 2)
    }
  }
}
