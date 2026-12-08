package io.github.dl4p1n.waypoint.ui.card

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The pieces the PC's cards are made of, drawn with the theme's colors only: a square card with a 1 dp accent border,
 * the main button filled with the accent, the rest outlined, and quiet link buttons under them.
 */

/** A floating card with a thin accent border, like the PC's ReminderWindow. */
@Composable
fun FramedCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RectangleShape,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
    tonalElevation = 0.dp,
    shadowElevation = 0.dp,
  ) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), content = content)
  }
}

/** A card set in the page, with the PC's 2 dp accent bar at its start, like the session and after-this cards. */
@Composable
fun BarCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  val bar = MaterialTheme.colorScheme.primary
  // The bar is drawn rather than laid out, so the card grows with its buttons when they wrap to a second line.
  Column(
    modifier
      .fillMaxWidth()
      .background(MaterialTheme.colorScheme.surfaceContainer)
      .drawBehind { drawRect(bar, size = Size(2.dp.toPx(), size.height)) }
      .padding(start = 16.dp, end = 14.dp, top = 11.dp, bottom = 11.dp),
    content = content,
  )
}

/** The small kind line over a card's title: "Task", "Exam". */
@Composable
fun KindLine(text: String) {
  Text(text, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun CardTitle(text: String) {
  Text(
    text,
    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
    style = MaterialTheme.typography.titleLarge,
    color = MaterialTheme.colorScheme.onSurface,
  )
}

@Composable
fun DetailLine(text: String) {
  if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

private val buttonPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)

/** The card's main action: filled with the accent, as the PC's default button is. */
@Composable
fun MainButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
  Button(
    onClick = onClick,
    enabled = enabled,
    shape = RectangleShape,
    contentPadding = buttonPadding,
    modifier = Modifier.heightIn(min = 48.dp),
    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary),
  ) {
    Text(text, style = MaterialTheme.typography.labelLarge)
  }
}

/** Every other button on a card: outlined. */
@Composable
fun PlainButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
  OutlinedButton(
    onClick = onClick,
    enabled = enabled,
    shape = RectangleShape,
    contentPadding = buttonPadding,
    modifier = Modifier.heightIn(min = 48.dp),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
  ) {
    Text(text, style = MaterialTheme.typography.labelLarge)
  }
}

/** A quiet link under a card's buttons, such as Save my spot first. */
@Composable
fun LinkButton(text: String, onClick: () -> Unit) {
  TextButton(onClick = onClick, shape = RectangleShape, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 8.dp)) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** A line of what just happened, in the quiet text color. */
@Composable
fun ReplyLine(text: String?, modifier: Modifier = Modifier) {
  if (!text.isNullOrEmpty()) {
    Text(text, modifier = modifier.fillMaxWidth().padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** Lays buttons out in order, the first as the main one. */
@Composable
fun CardButtons(labels: List<String>, onClick: (Int) -> Unit, enabled: Boolean = true) {
  ButtonRow {
    labels.forEachIndexed { index, label ->
      if (index == 0) MainButton(label, { onClick(index) }, enabled) else PlainButton(label, { onClick(index) }, enabled)
    }
  }
}
