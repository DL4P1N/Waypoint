package io.github.dl4p1n.waypoint.ui.card

import io.github.dl4p1n.waypoint.ui.common.AppearWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.PrimaryButton
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/*
 * The pieces the PC's cards are made of, in the theme's colours only: the reminder card is the page colour with a
 * 1 dp accent frame, the session and after-this cards are the surface with a 2 dp accent bar at the start. Buttons
 * are the shared ones in ui/common: the main one filled with the accent, the rest framed, and quiet links under them.
 */

/** A floating card with a thin accent frame, like the PC's ReminderWindow. */
@Composable
fun FramedCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  val colors = WaypointTheme.colors
  Column(
    modifier.fillMaxWidth().background(colors.background).border(1.dp, colors.accent).padding(horizontal = 20.dp, vertical = 16.dp),
    content = content,
  )
}

/** A card set in the page, with the PC's 2 dp accent bar at its start, like the session and after-this cards. */
@Composable
fun BarCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  val colors = WaypointTheme.colors
  val bar = colors.accent
  // The bar is drawn rather than laid out, so the card grows with its buttons when they wrap to a second line.
  Column(
    modifier
      .fillMaxWidth()
      .background(colors.surface)
      .drawBehind { drawRect(bar, size = Size(2.dp.toPx(), size.height)) }
      .padding(start = 16.dp, end = 14.dp, top = 11.dp, bottom = 11.dp),
    content = content,
  )
}

/** The small kind line over a card's title: "Task", "Exam". */
@Composable
fun KindLine(text: String) {
  Text(text, style = MaterialTheme.typography.labelMedium, color = WaypointTheme.colors.secondaryText)
}

/** A card's title, in the PC's Light weight. */
@Composable
fun CardTitle(text: String) {
  Text(
    text,
    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
    style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Light),
    color = WaypointTheme.colors.text,
  )
}

@Composable
fun DetailLine(text: String) {
  if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ButtonRow(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) {
  FlowRow(
    modifier = modifier.padding(top = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    content = content,
  )
}

/**
 * A quiet link under a card's buttons, such as Save my spot first. It's the shared [LinkButton], moved back by its
 * own inner margin so its words line up with the card's, as on the PC.
 */
@Composable
fun CardLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
  LinkButton(text, onClick, modifier.offset(x = (-12).dp))
}

/** A line of what just happened, in secondary text. */
@Composable
fun ReplyLine(text: String?, modifier: Modifier = Modifier) {
  // It fades and lifts in as it's said.
  AppearWith(text?.takeIf { it.isNotEmpty() }) { said ->
    Text(said, modifier = modifier.fillMaxWidth().padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText)
  }
}

/** Lays buttons out in order, the first as the main one. */
@Composable
fun CardButtons(labels: List<String>, onClick: (Int) -> Unit, enabled: Boolean = true) {
  ButtonRow {
    labels.forEachIndexed { index, label ->
      if (index == 0) PrimaryButton(label, { onClick(index) }, enabled = enabled) else SecondaryButton(label, { onClick(index) }, enabled = enabled)
    }
  }
}
