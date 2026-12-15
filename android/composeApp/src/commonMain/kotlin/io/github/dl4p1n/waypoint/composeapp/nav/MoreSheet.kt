package io.github.dl4p1n.waypoint.composeapp.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.NavIcon
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.WaypointIcons
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline

/** The sheet's sides: 20 dp, as the mockup's rows. */
private val SheetMargin = 20.dp

/**
 * More's sheet, above the bottom bar: "More" with Find at its right, then Plan (Waiting on, Bedtime), Keep (Lists,
 * Notes, History), a rule, and Settings. The page showing is white on the surface with the 3 dp accent bar; the
 * others are secondary grey. [counts] puts a quiet figure at a row's right ("8 left" for Lists), only for what the
 * iPhone really has.
 */
@Composable
fun MoreSheet(current: Page, counts: Map<Page, String>, onPick: (Page) -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  Column(
    modifier
      .fillMaxWidth()
      .background(colors.background)
      // A tap between rows stays in the sheet instead of closing it.
      .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
  ) {
    Rule()
    Row(Modifier.fillMaxWidth().padding(start = SheetMargin, end = SheetMargin - 11.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      Words("More", WaypointTheme.type.labelMedium, Modifier.weight(1f).semantics { heading() }, color = colors.quiet)
      Box(
        Modifier.size(44.dp).focusOutline().clickable(role = Role.Button, onClick = { onPick(Page.Find) }).semantics { contentDescription = Page.Find.label },
        contentAlignment = Alignment.Center,
      ) {
        NavIcon(WaypointIcons.Find, if (current == Page.Find) colors.text else colors.secondaryText)
      }
    }
    Column(Modifier.selectableGroup()) {
      Section("Plan")
      listOf(Page.WaitingOn, Page.Bedtime).forEach { SheetRow(it, current == it, counts[it], onPick) }
      Section("Keep")
      listOf(Page.Lists, Page.Notes, Page.History).forEach { SheetRow(it, current == it, counts[it], onPick) }
      Rule(Modifier.padding(top = 8.dp))
      SheetRow(Page.Settings, current == Page.Settings, counts[Page.Settings], onPick, Modifier.padding(top = 4.dp))
    }
    Spacer(Modifier.height(8.dp))
  }
}

@Composable
private fun Section(text: String) {
  Words(
    text,
    WaypointTheme.type.labelMedium,
    Modifier.fillMaxWidth().padding(start = SheetMargin, end = SheetMargin, top = 8.dp, bottom = 4.dp).semantics { heading() },
    color = WaypointTheme.colors.quiet,
  )
}

@Composable
private fun SheetRow(page: Page, picked: Boolean, count: String?, onPick: (Page) -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  val ink = if (picked) colors.text else colors.secondaryText
  Row(
    modifier
      .fillMaxWidth()
      .heightIn(min = 44.dp)
      .background(if (picked) colors.surface else colors.background)
      .focusOutline()
      .selectable(selected = picked, role = Role.Tab, onClick = { onPick(page) }),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.width(3.dp).height(44.dp).background(if (picked) colors.accent else colors.background))
    Row(
      Modifier.weight(1f).padding(start = SheetMargin - 3.dp, end = SheetMargin),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      NavIcon(page.icon, ink)
      Words(page.label, WaypointTheme.type.bodyLarge, Modifier.weight(1f), color = ink, maxLines = 1)
      if (count != null) Words(count, WaypointTheme.type.labelMedium, color = colors.quiet, maxLines = 1)
    }
  }
}
