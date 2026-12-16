package io.github.dl4p1n.waypoint.composeapp.nav

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import io.github.dl4p1n.waypoint.composeapp.ui.NavIcon
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline

/**
 * The bar at the bottom of every page (option B): Home, To do, Week, Budget and More, each its icon over a small
 * label. The one showing is white, raised 5 dp, with a 2 dp white line under it across most of its width; the
 * others are quiet grey. [budgetAlert] puts a small round red dot at the banknote's top right, for a payment that
 * needs an answer (Budget's payments to sort out, set by the app's shell). The home indicator's room is under it,
 * kept by the app's shell.
 */
@Composable
fun BottomBar(active: Tab, onPick: (Tab) -> Unit, modifier: Modifier = Modifier, budgetAlert: Boolean = false) {
  val colors = WaypointTheme.colors
  Column(modifier.fillMaxWidth().background(colors.background)) {
    Rule()
    Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp).selectableGroup()) {
      Tab.entries.forEach { tab -> BarItem(tab, active = tab == active, alert = tab == Tab.Budget && budgetAlert, onClick = { onPick(tab) }) }
    }
  }
}

@Composable
private fun RowScope.BarItem(tab: Tab, active: Boolean, alert: Boolean, onClick: () -> Unit) {
  val colors = WaypointTheme.colors
  val lift by animateDpAsState(if (active) (-5).dp else 0.dp, Motion.calm(Motion.MEDIUM), label = "lift")
  val ink by animateColorAsState(if (active) colors.text else colors.quiet, Motion.calm(Motion.MEDIUM), label = "ink")
  val line by animateFloatAsState(if (active) 1f else 0f, Motion.calm(Motion.MEDIUM), label = "line")
  val label = WaypointTheme.type.labelMedium.copy(fontSize = 11.5.sp, lineHeight = 14.sp)
  Box(
    Modifier.weight(1f)
      .heightIn(min = 54.dp)
      .focusOutline()
      .selectable(selected = active, role = Role.Tab, onClick = onClick)
      // The red dot is said, not only shown.
      .semantics { contentDescription = if (alert) "${tab.label}, a payment to sort out" else tab.label },
    contentAlignment = Alignment.Center,
  ) {
    Column(
      Modifier.offset { IntOffset(0, lift.roundToPx()) },
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
      Box {
        NavIcon(tab.icon, ink)
        if (alert) Box(Modifier.align(Alignment.TopEnd).offset(x = 7.dp, y = (-1).dp).size(8.dp).clip(CircleShape).background(colors.urgent))
      }
      // Two lines at most, so a large text size wraps the label instead of cutting it off.
      Words(tab.label, label, color = ink, align = TextAlign.Center, maxLines = 2)
    }
    // The line under the page showing grows from the middle.
    Box(
      Modifier.align(Alignment.BottomCenter)
        .padding(bottom = 3.dp)
        .fillMaxWidth(0.84f)
        .height(2.dp)
        .graphicsLayer {
          scaleX = line
          alpha = line
        }
        .background(colors.text),
    )
  }
}
