package io.github.dl4p1n.waypoint.ui.nav

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.NavTags
import io.github.dl4p1n.waypoint.Tab
import io.github.dl4p1n.waypoint.ui.common.Motion
import io.github.dl4p1n.waypoint.ui.common.WaypointIcons
import io.github.dl4p1n.waypoint.ui.common.focusRing
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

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
 * The bottom bar, as the approved mockup: five buttons, each an icon over a small label. The one showing is white,
 * lifted 5 dp, with a 2 dp white line under it; the rest are quiet grey. There's no pill or fill. A small round red dot
 * sits at the banknote's corner while a payment needs an answer.
 */
@Composable
fun BottomBar(active: Tab, budgetAlert: Boolean, onPick: (Tab) -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  Column(modifier.fillMaxWidth().background(colors.background).navigationBarsPadding().testTag(NavTags.BOTTOM_BAR)) {
    HorizontalDivider(color = colors.rule)
    Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp).selectableGroup()) {
      Tab.entries.forEach { tab ->
        BarItem(tab, picked = tab == active, alert = tab == Tab.Budget && budgetAlert, onClick = { onPick(tab) }, modifier = Modifier.weight(1f))
      }
    }
  }
}

@Composable
private fun BarItem(tab: Tab, picked: Boolean, alert: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  val lift by animateDpAsState(if (picked) (-5).dp else 0.dp, Motion.standard(Motion.MEDIUM), label = "lift")
  val tint by animateColorAsState(if (picked) colors.text else colors.quiet, Motion.standard(Motion.MEDIUM), label = "tint")
  val line by animateFloatAsState(if (picked) 1f else 0f, Motion.standard(Motion.MEDIUM), label = "line")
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
      .semantics { if (alert) stateDescription = "Payments to sort out" }
      .testTag(NavTags.tab(tab)),
    contentAlignment = Alignment.Center,
  ) {
    Column(Modifier.offset(y = lift), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
      Box {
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
      Text(tab.label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp, lineHeight = 14.sp), color = tint, maxLines = 1)
    }
    // The 2 dp line under the page showing, most of the button's width. It grows from the middle as the page changes.
    Box(
      Modifier.align(Alignment.BottomCenter)
        .padding(bottom = 1.dp)
        .fillMaxWidth(0.84f)
        .height(2.dp)
        .graphicsLayer {
          scaleX = line
          alpha = line
        }
        .background(colors.text)
    )
  }
}
