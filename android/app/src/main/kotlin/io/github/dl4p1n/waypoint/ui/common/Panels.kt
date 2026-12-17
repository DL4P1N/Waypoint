package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

/** The style guide's touch target: 44 dp. */
val TouchTarget = 44.dp

/** The style guide's visible focus: a 2 dp white outline while the control has keyboard focus. */
fun Modifier.focusRing(): Modifier = composed {
  var focused by remember { mutableStateOf(false) }
  val color = WaypointTheme.colors.text
  this.onFocusChanged { focused = it.isFocused }.then(if (focused) Modifier.border(2.dp, color) else Modifier)
}

/**
 * One row of a panel, the style guide's list: the flat surface with a 1 dp rule frame, and a rule between rows. The
 * [first] row draws the top edge; every row draws its own bottom edge, so the last one closes the panel. Rows sit
 * [PageMargins] in from the screen's sides, so a LazyColumn can put each row in its own item.
 */
fun Modifier.panelRow(first: Boolean): Modifier = composed {
  val colors = WaypointTheme.colors
  this.padding(start = PageMargins.Start, end = PageMargins.End).drawBehind {
    val line = 1.dp.toPx()
    drawRect(colors.surface)
    drawRect(colors.rule, topLeft = Offset(0f, 0f), size = size.copy(width = line))
    drawRect(colors.rule, topLeft = Offset(size.width - line, 0f), size = size.copy(width = line))
    drawRect(colors.rule, topLeft = Offset(0f, size.height - line), size = size.copy(height = line))
    if (first) drawRect(colors.rule, topLeft = Offset(0f, 0f), size = size.copy(height = line))
  }
}

/** A whole panel at once, for rows that aren't in a LazyColumn: the surface, a 1 dp rule frame, rules between rows. */
@Composable
fun Panel(modifier: Modifier = Modifier, rows: List<@Composable () -> Unit>) {
  val colors = WaypointTheme.colors
  Column(modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End).background(colors.surface).border(1.dp, colors.rule)) {
    rows.forEachIndexed { index, row ->
      if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.rule))
      row()
    }
  }
}

/** The 3 dp bar at the start of a marked row: red for due today or overdue, white for soon. */
@Composable
fun RowBar(color: Color?, modifier: Modifier = Modifier) {
  Box(modifier.width(3.dp).fillMaxHeight().background(color ?: Color.Transparent))
}

/**
 * A panel row's words, as in the mockup: the title, a muted detail line under it, and [end] (a time, "3 left ›")
 * right-aligned and muted. [marked] rows are SemiBold.
 */
@Composable
fun RowScope.RowWords(
  title: String,
  modifier: Modifier = Modifier,
  detail: String? = null,
  end: String? = null,
  chevron: Boolean = false,
  marked: Boolean = false,
  quietTitle: Boolean = false,
) {
  val colors = WaypointTheme.colors
  Column(modifier.weight(1f).padding(vertical = 10.dp), verticalArrangement = Arrangement.Center) {
    Text(
      title,
      style = MaterialTheme.typography.bodyLarge,
      fontWeight = if (marked) FontWeight.SemiBold else FontWeight.Normal,
      color = if (quietTitle) colors.quiet else colors.text,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
    if (!detail.isNullOrEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
  if (end != null || chevron) EndWords(end, chevron)
}

/** The muted words at a row's end, such as "2:30 PM" or "3 left", with a quiet › when the row opens something. */
@Composable
fun EndWords(text: String?, chevron: Boolean = false, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  Text(
    buildAnnotatedString {
      if (text != null) append(text)
      if (chevron) withStyle(SpanStyle(color = colors.quiet, fontSize = 18.sp)) { append(if (text != null) "  ›" else "›") }
    },
    style = MaterialTheme.typography.bodyMedium,
    color = colors.secondaryText,
    maxLines = 1,
    modifier = modifier.padding(start = 12.dp),
  )
}

/** A page's own big title under its top bar, Light, with the muted line saying what's true now. */
@Composable
fun PageHeader(title: String, modifier: Modifier = Modifier, sub: String? = null, titleModifier: Modifier = Modifier) {
  Column(modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 2.dp)) {
    Text(title, style = MaterialTheme.typography.displaySmall, color = WaypointTheme.colors.text, modifier = titleModifier.semantics { heading() })
    if (sub != null) Text(sub, style = MaterialTheme.typography.titleSmall, color = WaypointTheme.colors.secondaryText, modifier = Modifier.padding(top = 4.dp))
  }
}

/** One figure in a [Figures] strip: the big Light number, an optional small unit after it, and its muted label. */
data class Figure(val number: String, val label: String, val unit: String? = null, val tag: String? = null)

/**
 * The style guide's figures: cells side by side on the surface, with 1 dp rule lines between and around them. Each
 * has a big Light number with even-width digits and a small muted label under it.
 */
@Composable
fun Figures(figures: List<Figure>, modifier: Modifier = Modifier) {
  if (figures.isEmpty()) return
  val colors = WaypointTheme.colors
  Row(
    modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End).height(IntrinsicSize.Min).background(colors.rule).padding(1.dp),
    horizontalArrangement = Arrangement.spacedBy(1.dp),
  ) {
    figures.forEach { figure ->
      Column(
        Modifier.weight(1f)
          .fillMaxHeight()
          .background(colors.surface)
          .padding(horizontal = 12.dp, vertical = 10.dp)
          .semantics(mergeDescendants = true) {}
          .let { if (figure.tag != null) it.testTag(figure.tag) else it }
      ) {
        // A new number fades in, rising a little, as the old one fades out.
        CalmChange(figure.number to figure.unit) { (number, unit) ->
          Text(
            buildAnnotatedString {
              append(number)
              unit?.let { withStyle(SpanStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, color = colors.secondaryText)) { append(" $it") } }
            },
            style = MaterialTheme.typography.headlineLarge.copy(fontSize = 28.sp, lineHeight = 32.sp, fontFeatureSettings = "tnum"),
            color = colors.text,
            maxLines = 1,
          )
        }
        Text(figure.label, style = MaterialTheme.typography.bodySmall, color = colors.secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
      }
    }
  }
}

/**
 * The style guide's square button: 44 dp, a 1 dp rule frame, white. Pressed, it fills with the hover surface. Holds
 * an icon, such as ☰, ←, + or ⋯; [description] is what TalkBack says.
 */
@Composable
fun SquareButton(onClick: () -> Unit, icon: Int, description: String, modifier: Modifier = Modifier, iconSize: Int = 22) {
  val colors = WaypointTheme.colors
  val interaction = remember { MutableInteractionSource() }
  val pressed by interaction.collectIsPressedAsState()
  Box(
    modifier
      .size(TouchTarget)
      .focusRing()
      .background(pressColor(pressed, rest = colors.surfaceHover.copy(alpha = 0f), held = colors.surfaceHover))
      .border(1.dp, colors.rule)
      .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
      .semantics { contentDescription = description },
    contentAlignment = Alignment.Center,
  ) {
    Icon(painterResource(icon), contentDescription = null, tint = colors.text, modifier = Modifier.size(iconSize.dp))
  }
}

/**
 * The top of Home, To do, Lists and Notes, as in the mockup: an optional square button (← back on a screen opened
 * over a page), the page's name or where Back goes, and [end] at the right (the date, a small button, ⋯).
 */
@Composable
fun TopBarRow(
  name: String,
  modifier: Modifier = Modifier,
  quietName: Boolean = false,
  button: (@Composable () -> Unit)? = null,
  end: @Composable RowScope.() -> Unit = {},
) {
  Row(
    modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = PageMargins.Start, end = PageMargins.End, top = 6.dp, bottom = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    button?.invoke()
    Text(
      name,
      style = MaterialTheme.typography.titleSmall,
      color = if (quietName) WaypointTheme.colors.quiet else WaypointTheme.colors.text,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(start = if (button != null) 10.dp else 0.dp).weight(1f),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = end)
  }
}
