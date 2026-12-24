package io.github.dl4p1n.waypoint.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.MoreItem
import io.github.dl4p1n.waypoint.NavTags
import io.github.dl4p1n.waypoint.ui.common.TouchTarget
import io.github.dl4p1n.waypoint.ui.common.WaypointIcons
import io.github.dl4p1n.waypoint.ui.common.focusRing
import io.github.dl4p1n.waypoint.ui.home.MoreUi
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

val MoreItem.icon: ImageVector
  get() =
    when (this) {
      MoreItem.Find -> WaypointIcons.Find
      MoreItem.WaitingOn -> WaypointIcons.Waiting
      MoreItem.Bedtime -> WaypointIcons.Bedtime
      MoreItem.Lists -> WaypointIcons.Lists
      MoreItem.Notes -> WaypointIcons.Notes
      MoreItem.History -> WaypointIcons.History
      MoreItem.Settings -> WaypointIcons.Settings
    }

/** The words at a More line's end: how many wait, tonight's bedtime, what's left on the lists, how many notes. */
fun MoreUi.count(item: MoreItem): String? =
  when (item) {
    MoreItem.WaitingOn -> waitingCount.takeIf { it > 0 }?.toString()
    MoreItem.Bedtime -> bedtime
    MoreItem.Lists -> listsLeft
    MoreItem.Notes -> notesCount.takeIf { it > 0 }?.toString()
    else -> null
  }

/**
 * More's sheet, over the page and above the bar: "More" with Find at its end, then Plan (Waiting on, Bedtime) and
 * Keep (Lists, Notes, History), each with its count, and Settings under a rule. It scrolls when there isn't the height
 * for all of it (the phone on its side, a split screen).
 */
@Composable
fun MoreSheet(more: MoreUi, onPick: (MoreItem) -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  Column(
    modifier
      .fillMaxWidth()
      .background(colors.background)
      // Taps on the sheet's gaps stay on the sheet rather than closing it through the scrim.
      .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
      .testTag(NavTags.MORE_SHEET)
      .verticalScroll(rememberScrollState())
      .padding(top = 2.dp, bottom = 8.dp)
  ) {
    HorizontalDivider(color = colors.rule)
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("More", style = MaterialTheme.typography.bodySmall, color = colors.quiet, modifier = Modifier.weight(1f).semantics { heading() })
      Box(
        Modifier.size(TouchTarget)
          .focusRing()
          .clickable(role = Role.Button, interactionSource = remember { MutableInteractionSource() }, indication = ripple(bounded = false, radius = 22.dp, color = colors.text)) {
            onPick(MoreItem.Find)
          }
          .semantics { contentDescription = MoreItem.Find.label }
          .testTag(NavTags.more(MoreItem.Find)),
        contentAlignment = Alignment.Center,
      ) {
        Icon(MoreItem.Find.icon, contentDescription = null, tint = colors.text, modifier = Modifier.size(22.dp))
      }
    }
    Group("Plan")
    MoreItem.Plan.forEach { MoreLine(it, more.count(it), onPick) }
    Group("Keep")
    MoreItem.Keep.forEach { MoreLine(it, more.count(it), onPick) }
    HorizontalDivider(color = colors.rule, modifier = Modifier.padding(top = 8.dp))
    MoreLine(MoreItem.Settings, null, onPick)
  }
}

@Composable
private fun Group(title: String) {
  Text(
    title,
    style = MaterialTheme.typography.bodySmall,
    color = WaypointTheme.colors.quiet,
    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 2.dp).semantics { heading() },
  )
}

@Composable
private fun MoreLine(item: MoreItem, count: String?, onPick: (MoreItem) -> Unit) {
  val colors = WaypointTheme.colors
  Row(
    Modifier.fillMaxWidth()
      .heightIn(min = 46.dp)
      .focusRing()
      .clickable(role = Role.Button, interactionSource = remember { MutableInteractionSource() }, indication = ripple(color = colors.text)) { onPick(item) }
      .padding(horizontal = 20.dp)
      .testTag(NavTags.more(item)),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Icon(item.icon, contentDescription = null, tint = colors.secondaryText, modifier = Modifier.size(22.dp))
    Text(item.label, style = MaterialTheme.typography.bodyLarge, color = colors.secondaryText, modifier = Modifier.weight(1f))
    if (count != null) Text(count, style = MaterialTheme.typography.bodySmall, color = colors.quiet)
    else Spacer(Modifier.width(0.dp))
  }
}
