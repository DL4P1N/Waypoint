package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme

/*
 * The Android app's Panels.kt helpers that Parts.kt doesn't already have (it has PanelRow, TitleAndDetail, RowEnd,
 * Figures, SquareButton and the top bars): a whole panel at once, a row's bar, and a label-and-value row.
 */

/**
 * A whole panel at once, for rows that aren't in a LazyColumn: the surface, a 1 dp rule frame, rules between rows,
 * 16 dp in from the screen's sides. Each row lays itself out; [PanelLine] is the usual one. With [keys] (one per row,
 * telling the rows apart), a row added opens and fades in and a row removed folds away ([FoldingRows]).
 */
@Composable
fun Panel(modifier: Modifier = Modifier, rows: List<@Composable () -> Unit>, keys: List<Any>? = null) {
  if (rows.isEmpty()) return
  val colors = WaypointTheme.colors
  Column(modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End).background(colors.surface).border(1.dp, colors.rule)) {
    if (keys != null && keys.size == rows.size) {
      FoldingRows(rows.zip(keys), key = { it.second }) { (row, _), first ->
        Column {
          if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.rule))
          row()
        }
      }
    } else {
      rows.forEachIndexed { index, row ->
        if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.rule))
        row()
      }
    }
  }
}

/**
 * A row inside a [Panel]: [label] on the left (with [detail] under it), [value] on the right in secondary words
 * (SemiBold and red when [urgent]), › when it opens something. 48 dp high at least, 14 dp in.
 */
@Composable
fun PanelLine(
  label: String,
  value: String? = null,
  modifier: Modifier = Modifier,
  detail: String? = null,
  urgent: Boolean = false,
  opens: Boolean = false,
  onClick: (() -> Unit)? = null,
  trailing: (@Composable RowScope.() -> Unit)? = null,
) {
  val colors = WaypointTheme.colors
  val tap = if (onClick != null) Modifier.focusOutline().clickable(role = Role.Button, onClick = onClick) else Modifier
  Row(modifier.fillMaxWidth().then(tap).heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    TitleAndDetail(label, detail)
    if (value != null) {
      Words(
        value,
        WaypointTheme.type.bodyMedium.copy(fontWeight = if (urgent) FontWeight.SemiBold else FontWeight.Normal),
        Modifier.padding(start = 12.dp),
        color = if (urgent) colors.urgent else colors.secondaryText,
        align = TextAlign.End,
        maxLines = 1,
      )
    }
    trailing?.invoke(this)
    if (opens) RowEnd(null, opens = true)
  }
}

/** The 3 dp bar at the start of a marked row: red for due today or overdue, white for soon, nothing otherwise. */
@Composable
fun RowBar(color: Color?, modifier: Modifier = Modifier) {
  Box(modifier.width(3.dp).fillMaxHeight().background(color ?: Color.Transparent))
}
