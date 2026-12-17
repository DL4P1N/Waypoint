package io.github.dl4p1n.waypoint.ui.nav

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.NavTags
import io.github.dl4p1n.waypoint.Tab
import io.github.dl4p1n.waypoint.nav.BarGlide
import io.github.dl4p1n.waypoint.ui.common.Motion
import io.github.dl4p1n.waypoint.ui.common.WaypointIcons
import io.github.dl4p1n.waypoint.ui.common.focusRing
import io.github.dl4p1n.waypoint.ui.common.reducedMotion
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlin.math.abs
import kotlinx.coroutines.delay

/** A tab's icon. */
val Tab.icon: ImageVector
  get() =
    when (this) {
      Tab.Home -> WaypointIcons.Home
      Tab.Todo -> WaypointIcons.Todo
      Tab.Week -> WaypointIcons.Week
      Tab.Budget -> WaypointIcons.Budget
      Tab.More -> WaypointIcons.More
    }

/**
 * The bottom bar, as the approved mockup: five icons with no labels at rest, the others quiet grey. The item that
 * becomes highlighted (a tap, a finger dragged along the bar, a swipe between pages) turns white, lifts its icon and
 * fades its label in under it; a moment after the last change the label fades and the icon settles. One 2 dp white
 * underline glides under the highlighted item: it follows a finger on the bar or the pages' swipe as it goes, and
 * slides to a tapped item. A small round red dot sits at the banknote's corner while a payment needs an answer.
 *
 * [active] is the button that's selected (More while its sheet is open); [current] the one for the page showing,
 * where the underline rests. [swipe], while the pages are being swiped, gives the swipe's bar position (see
 * [BarGlide.pagerPosition]). Letting go of a finger dragged along the bar picks the item under it with [onPick].
 */
@Composable
fun BottomBar(
  active: Tab,
  budgetAlert: Boolean,
  onPick: (Tab) -> Unit,
  modifier: Modifier = Modifier,
  current: Tab = active,
  swipe: (() -> Float)? = null,
) {
  val colors = WaypointTheme.colors
  val reduce = reducedMotion()
  val count = Tab.entries.size
  val restIndex = if (current == Tab.More) Tab.More.ordinal else current.ordinal
  val glide = remember { Animatable(restIndex.toFloat()) }
  // A finger on the bar: its position as a fractional slot, or null.
  var scrub by remember { mutableStateOf<Float?>(null) }
  // Each tap, even on the item already lit, shows its label again.
  var taps by remember { mutableIntStateOf(0) }
  val swiping = swipe != null
  val swipeNow by rememberUpdatedState(swipe)

  // The underline: with the swipe while it goes, with the finger while it's on the bar, else to the page showing.
  LaunchedEffect(swiping) {
    if (swiping) snapshotFlow { swipeNow?.invoke() }.collect { if (it != null) glide.snapTo(it) }
  }
  LaunchedEffect(reduce) {
    var was: Float? = null
    snapshotFlow { scrub }.collect { at ->
      // The finger's first spot is reached quickly, then followed exactly.
      if (at != null) if (was == null && !reduce) glide.animateTo(at, tween(Motion.SHORT, easing = Motion.Standard)) else glide.snapTo(at)
      was = at
    }
  }
  LaunchedEffect(restIndex, swiping, scrub == null) {
    if (!swiping && scrub == null) glide.animateTo(restIndex.toFloat(), if (reduce) snap() else tween(BarGlide.GLIDE_MS, easing = Motion.Standard))
  }
  val position = scrub ?: if (swiping) glide.value else null
  val lit = position?.let { BarGlide.nearest(it, count) } ?: active.ordinal
  val holding = scrub != null || swiping

  // The label: shown on each change, then gone after a moment (except the page's own with reduced motion).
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
  Column(modifier.fillMaxWidth().background(colors.background).navigationBarsPadding().testTag(NavTags.BOTTOM_BAR)) {
    HorizontalDivider(color = colors.rule)
    var width by remember { mutableIntStateOf(0) }
    val pick by rememberUpdatedState(onPick)
    Row(
      Modifier.fillMaxWidth()
        .padding(horizontal = 2.dp, vertical = 4.dp)
        .onSizeChanged { width = it.width }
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
          drawRect(ink, Offset(BarGlide.lineStart(shown, slot), size.height - line - 1.dp.toPx()), Size(BarGlide.lineWidth(slot), line))
        }
        .testTag(NavTags.BAR_TRACK)
        .selectableGroup()
    ) {
      Tab.entries.forEach { tab ->
        BarItem(
          tab,
          picked = tab == active,
          lit = tab.ordinal == lit,
          labelled = tab.ordinal == labelled,
          reduce = reduce,
          alert = tab == Tab.Budget && budgetAlert,
          onClick = {
            taps++
            onPick(tab)
          },
          modifier = Modifier.weight(1f),
        )
      }
    }
  }
}

@Composable
private fun BarItem(tab: Tab, picked: Boolean, lit: Boolean, labelled: Boolean, reduce: Boolean, alert: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  fun <T> spec(millis: Int): AnimationSpec<T> = if (reduce) snap() else tween(millis, easing = Motion.EmphasizedDecelerate)
  val lift by animateFloatAsState(if (labelled) 1f else 0f, spec(BarGlide.LIFT_MS), label = "lift")
  val label by animateFloatAsState(if (labelled) 1f else 0f, spec(BarGlide.LABEL_FADE_MS), label = "label")
  val tint by animateColorAsState(if (lit) colors.text else colors.quiet, if (reduce) snap() else tween(Motion.SHORT, easing = Motion.Standard), label = "tint")
  Box(
    modifier
      .height(56.dp)
      .focusRing()
      .selectable(
        selected = picked,
        onClick = onClick,
        role = Role.Tab,
        interactionSource = remember { MutableInteractionSource() },
        indication = androidx.compose.material3.ripple(bounded = false, radius = 32.dp, color = colors.text),
      )
      // The label is said even while it's hidden.
      .semantics {
        contentDescription = tab.label
        if (alert) stateDescription = "Payments to sort out"
      }
      .testTag(NavTags.tab(tab)),
    contentAlignment = Alignment.Center,
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
      // At rest the icon sits lower, in the middle; it lifts as its label comes.
      Box(Modifier.graphicsLayer { translationY = (1f - lift) * BarGlide.REST_DROP_DP.dp.toPx() }) {
        Icon(tab.icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        androidx.compose.animation.AnimatedVisibility(
          visible = alert,
          modifier = Modifier.align(Alignment.TopEnd).offset(x = 7.dp, y = (-1).dp),
          enter = fadeIn(Motion.enter(Motion.MEDIUM)) + scaleIn(Motion.enter(Motion.MEDIUM), initialScale = 0.4f),
          exit = fadeOut(Motion.exit()) + scaleOut(Motion.exit(), targetScale = 0.4f),
        ) {
          Box(Modifier.size(8.dp).background(colors.urgent, CircleShape).testTag(NavTags.BUDGET_DOT))
        }
      }
      Text(
        tab.label,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp, lineHeight = 14.sp),
        color = tint,
        maxLines = 1,
        modifier = Modifier.graphicsLayer { alpha = label }.clearAndSetSemantics {},
      )
    }
  }
}
