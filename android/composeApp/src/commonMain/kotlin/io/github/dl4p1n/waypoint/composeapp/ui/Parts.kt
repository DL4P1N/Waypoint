package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.core.SmartPunctuation
import io.github.dl4p1n.waypoint.nav.ActionKey
import io.github.dl4p1n.waypoint.nav.KeyboardWay

/*
 * The parts every iPhone screen is built from, as the Android app draws them: a black page, flat surface panels
 * framed and split by 1 dp rules, square corners, no shadows. Buttons are outlined (1 dp white frame) except the
 * one main button of a screen, filled with the accent. Touch targets are at least 44 dp, and anything focused gets a
 * 2 dp white outline. Plain Compose Foundation, so the iPhone needs no Material library.
 */

/** Page margins: panels, headings and titles sit 16 dp in from the screen's sides. */
object PageMargins {
  val Start = 16.dp
  val End = 16.dp
}

/** The top of a page: its title, and what goes on the right ("Tuesday, December 8", a + button). */
typealias PageBar = @Composable (title: String, trailing: @Composable RowScope.() -> Unit) -> Unit

/** Words in the theme's colours, on [maxLines] lines with … when they don't fit. */
@Composable
fun Words(
  text: String,
  style: TextStyle,
  modifier: Modifier = Modifier,
  color: Color = WaypointTheme.colors.text,
  strike: Boolean = false,
  align: TextAlign? = null,
  maxLines: Int = Int.MAX_VALUE,
) {
  BasicText(
    text,
    modifier,
    style = style.copy(color = color, textDecoration = if (strike) TextDecoration.LineThrough else null, textAlign = align ?: TextAlign.Unspecified),
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
  )
}

/** A 2 dp white outline while the control holds focus (a keyboard or Switch Control). Put it before the clickable. */
fun Modifier.focusOutline(): Modifier = composed {
  var focused by remember { mutableStateOf(false) }
  val color = WaypointTheme.colors.focus
  onFocusChanged { focused = it.hasFocus }.then(if (focused) Modifier.border(2.dp, color) else Modifier)
}

/** A 1 dp rule across the page. */
@Composable
fun Rule(modifier: Modifier = Modifier) {
  Box(modifier.fillMaxWidth().height(1.dp).background(WaypointTheme.colors.rule))
}

// Top bar

/**
 * The bar at the top of a page: a 44 dp square button ([lead], when there is one), the [label] beside it, and
 * [trailing] on the right. Use [PageTopBar] or [BackTopBar].
 */
@Composable
fun TopBar(
  lead: (@Composable () -> Unit)?,
  label: String,
  labelColor: Color,
  modifier: Modifier = Modifier,
  heading: Boolean = false,
  trailing: @Composable RowScope.() -> Unit = {},
) {
  Row(
    modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = PageMargins.Start, end = PageMargins.End, top = 6.dp, bottom = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    lead?.invoke()
    Words(
      label,
      WaypointTheme.type.titleSmall,
      Modifier.padding(start = if (lead != null) 10.dp else 0.dp, end = 8.dp).weight(1f).then(if (heading) Modifier.semantics { heading() } else Modifier),
      color = labelColor,
      maxLines = 1,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { trailing() }
  }
}

/** A page's top bar: the page's name, and what goes on its right. The bottom bar gets around, so there's no ☰. */
@Composable
fun PageTopBar(title: String, trailing: @Composable RowScope.() -> Unit = {}) {
  TopBar(lead = null, label = title, labelColor = WaypointTheme.colors.text, heading = true, trailing = trailing)
}

/** A page opened over another: ← and, quiet, where it goes back to ("All lists"). */
@Composable
fun BackTopBar(to: String, onBack: () -> Unit, description: String = "Back to $to", trailing: @Composable RowScope.() -> Unit = {}) {
  // A swipe in from the left edge goes back too, as ← does.
  GoesBack(onBack = onBack)
  TopBar(lead = { SquareButton(description, onBack) { BackGlyph() } }, label = to, labelColor = WaypointTheme.colors.quiet, trailing = trailing)
}

/** The top bar's date, or other quiet words on its right. */
@Composable
fun BarNote(text: String) {
  Words(text, WaypointTheme.type.labelMedium, color = WaypointTheme.colors.secondaryText, maxLines = 1)
}

// Titles and headings

/** A page's big Light title ("Up next"). */
@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) {
  // A new title (another Budget section, a renamed list) crossfades in.
  Changing(text, modifier.fillMaxWidth()) { shown ->
    Words(shown, WaypointTheme.type.pageTitle, Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 2.dp).semantics { heading() })
  }
}

/** The line under a page title ("3 left of 4"). */
@Composable
fun SubLine(text: String, modifier: Modifier = Modifier) {
  // "3 left of 4" turning into "2 left of 4" crossfades.
  Changing(text, modifier.fillMaxWidth()) { shown ->
    Words(shown, WaypointTheme.type.subLine, Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 4.dp), color = WaypointTheme.colors.secondaryText)
  }
}

/** The heading over a group's panel ("Today", "Checked"): sentence case, secondary words, 22 dp above and 8 dp below. */
@Composable
fun GroupHeading(text: String, trailing: (@Composable RowScope.() -> Unit)? = null) {
  Row(
    Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 22.dp, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Words(text, WaypointTheme.type.titleSmall, Modifier.weight(1f).semantics { heading() }, color = WaypointTheme.colors.secondaryText)
    trailing?.invoke(this)
  }
}

/** The old name for [GroupHeading]. */
@Composable
fun SectionHeading(text: String) = GroupHeading(text)

/** A smaller heading inside a group ("Scheduled", "To do"). */
@Composable
fun SubHeading(text: String) {
  Words(
    text,
    WaypointTheme.type.labelMedium,
    Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 10.dp, bottom = 6.dp).semantics { heading() },
    color = WaypointTheme.colors.quiet,
  )
}

/** Quiet words where a panel would be, when it has nothing in it. */
@Composable
fun EmptyLine(text: String, modifier: Modifier = Modifier) {
  Words(
    text,
    WaypointTheme.type.bodyMedium,
    modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 16.dp, bottom = 8.dp),
    color = WaypointTheme.colors.secondaryText,
  )
}

// Panels

/**
 * One row of a panel: the surface, framed by 1 dp rules on the sides, a rule over it (the panel's top, or the line
 * between rows) and, on the [last] row, the panel's bottom. [mark] draws the 3 dp bar inside its left edge. Rows of
 * one group stack into one panel, 16 dp in from the screen's sides; [modifier] goes on the whole row (dragging),
 * [onClick] makes it one target.
 */
@Composable
fun PanelRow(
  last: Boolean,
  modifier: Modifier = Modifier,
  mark: Color? = null,
  fill: Color = WaypointTheme.colors.surface,
  onClick: (() -> Unit)? = null,
  onClickLabel: String? = null,
  padding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
  content: @Composable RowScope.() -> Unit,
) {
  val rule = WaypointTheme.colors.rule
  val lines =
    Modifier.drawBehind {
      val line = 1.dp.toPx()
      drawRect(fill)
      drawRect(rule, size = Size(size.width, line))
      drawRect(rule, size = Size(line, size.height))
      drawRect(rule, topLeft = Offset(size.width - line, 0f), size = Size(line, size.height))
      if (last) drawRect(rule, topLeft = Offset(0f, size.height - line), size = Size(size.width, line))
      if (mark != null) drawRect(mark, topLeft = Offset(line, line), size = Size(3.dp.toPx(), size.height - line * if (last) 2 else 1))
    }
  // One VoiceOver button: the clickable reads the row's words (title, detail, when) together.
  val tap = if (onClick != null) Modifier.focusOutline().clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick) else Modifier
  Row(
    Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End).then(modifier).then(lines).then(tap).heightIn(min = 48.dp).padding(padding),
    verticalAlignment = Alignment.CenterVertically,
    content = content,
  )
}

/** A row's title over its detail line, filling the row's middle. */
@Composable
fun RowScope.TitleAndDetail(
  title: String,
  detail: String?,
  modifier: Modifier = Modifier,
  titleStyle: TextStyle = WaypointTheme.type.bodyLarge,
  titleColor: Color = WaypointTheme.colors.text,
  strike: Boolean = false,
  maxLines: Int = Int.MAX_VALUE,
) {
  Column(modifier.weight(1f), verticalArrangement = Arrangement.Center) {
    // A row done turns quiet calmly.
    Words(title, titleStyle, color = calmColor(titleColor), strike = strike, maxLines = maxLines)
    if (!detail.isNullOrEmpty()) Words(detail, WaypointTheme.type.bodyMedium, Modifier.padding(top = 2.dp), color = WaypointTheme.colors.secondaryText, maxLines = maxLines)
  }
}

/** The right side of a row: when, or a count, in secondary words, and › when the row opens something. */
@Composable
fun RowEnd(text: String?, opens: Boolean = false, color: Color = WaypointTheme.colors.secondaryText) {
  Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    if (!text.isNullOrEmpty()) Words(text, WaypointTheme.type.bodyMedium, color = color, align = TextAlign.End, maxLines = 1)
    // Decorative: the row's button already says it opens something.
    if (opens) Words("›", WaypointTheme.type.bodyLarge.copy(fontSize = 18.sp), Modifier.padding(start = 8.dp).clearAndSetSemantics {}, color = WaypointTheme.colors.quiet)
  }
}

// Figures

/** One cell of the figures strip: a big number (with a small [unit], "PM") over its label. */
data class Figure(val number: String, val label: String, val unit: String? = null)

/** The figures strip: cells side by side, 1 dp rules between and around them, each a big Light number over its label. */
@Composable
fun Figures(cells: List<Figure>, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  Row(
    modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End).height(IntrinsicSize.Min).background(colors.rule).padding(1.dp),
    horizontalArrangement = Arrangement.spacedBy(1.dp),
  ) {
    cells.forEach { cell ->
      // A figure that changes (one more done, the next thing at a time) crossfades to the new one.
      Changing(cell, Modifier.weight(1f).fillMaxHeight().background(colors.surface).semantics(mergeDescendants = true) {}) { shown ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
          Row(verticalAlignment = Alignment.Bottom) {
            // No line limit: with larger text a long figure wraps rather than being cut off.
            Words(shown.number, WaypointTheme.type.figure)
            shown.unit?.let { Words(it, WaypointTheme.type.bodyMedium.copy(fontSize = 14.sp, lineHeight = 18.sp), Modifier.padding(start = 3.dp, bottom = 3.dp), color = colors.secondaryText) }
          }
          Words(shown.label, WaypointTheme.type.labelMedium, Modifier.padding(top = 2.dp), color = colors.secondaryText)
        }
      }
    }
  }
}

// Buttons

/** The square 44 dp button with a 1 dp rule frame: ☰, ←, +, ⋯. */
@Composable
fun SquareButton(description: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, glyph: @Composable () -> Unit) {
  Box(
    modifier.size(44.dp).focusOutline().border(1.dp, WaypointTheme.colors.rule).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics {
      contentDescription = description
    },
    contentAlignment = Alignment.Center,
  ) {
    glyph()
  }
}

/** ⋯ in a square, for a page's or a list's options. */
@Composable
fun MoreSquare(description: String, onClick: () -> Unit) {
  SquareButton(description, onClick) { Words("⋯", WaypointTheme.type.bodyLarge.copy(fontSize = 18.sp), color = WaypointTheme.colors.text) }
}

/** A row's ⋯: no frame, so the panel stays quiet, but a full 44 dp target. */
@Composable
fun RowMore(description: String, onClick: () -> Unit) {
  Box(
    Modifier.size(44.dp).focusOutline().clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
    contentAlignment = Alignment.Center,
  ) {
    Words("⋯", WaypointTheme.type.bodyLarge.copy(fontSize = 18.sp), color = WaypointTheme.colors.secondaryText)
  }
}

/**
 * The usual button: transparent with a 1 dp white frame. [small] is drawn 36 dp high with 13 sp words, but its
 * target is still 44 dp high (4 dp of empty target above and below the frame).
 */
@Composable
fun OutlinedButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, small: Boolean = false, enabled: Boolean = true, description: String? = null) {
  val colors = WaypointTheme.colors
  Box(
    modifier
      .heightIn(min = 44.dp)
      .focusOutline()
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
      .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
      .padding(vertical = if (small) 4.dp else 0.dp),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier.heightIn(min = if (small) 36.dp else 44.dp)
        .border(1.dp, if (enabled) colors.text else colors.rule)
        .padding(horizontal = if (small) 12.dp else 16.dp, vertical = if (small) 4.dp else 8.dp),
      contentAlignment = Alignment.Center,
    ) {
      Words(text, if (small) WaypointTheme.type.labelMedium else WaypointTheme.type.labelLarge, color = if (enabled) colors.text else colors.quiet, maxLines = 1)
    }
  }
}

/** A screen's one main button: the accent fill with black words. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  val colors = WaypointTheme.colors
  Box(
    modifier
      .heightIn(min = 44.dp)
      .focusOutline()
      .background(colors.accent)
      // A press darkens the fill a touch.
      .clickable(interactionSource = null, indication = CalmPress(colors.onAccent.copy(alpha = 0.12f)), enabled = enabled, role = Role.Button, onClick = onClick)
      .padding(horizontal = 16.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    Words(text, WaypointTheme.type.labelLarge, color = colors.onAccent, maxLines = 1)
  }
}

/** A form's button: [PrimaryButton] for the main one, otherwise [OutlinedButton]. */
@Composable
fun FlatButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, main: Boolean = false) {
  if (main) PrimaryButton(text, onClick, modifier) else OutlinedButton(text, onClick, modifier)
}

/** A button that's only its words, for the least of a form's choices ("Cancel" under others) and ✕. */
@Composable
fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, description: String = text) {
  Box(
    modifier.heightIn(min = 44.dp).focusOutline().clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description }.padding(horizontal = 12.dp),
    contentAlignment = Alignment.Center,
  ) {
    Words(text, WaypointTheme.type.labelLarge, color = WaypointTheme.colors.text)
  }
}

/** A menu's line: its words, the whole row one target. */
@Composable
fun MenuLine(text: String, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).focusOutline().clickable(role = Role.Button, onClick = onClick).padding(horizontal = PageMargins.Start),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Words(text, WaypointTheme.type.bodyLarge)
  }
}

// Fields

/**
 * A field: the surface, a 1 dp #444 frame (2 dp white while typing, red with a [problem]), 44 dp high, 16 sp words
 * and the [hint] in quiet words when it's empty. The keyboard's action key runs [onAction] and then puts the
 * keyboard away, unless the box takes [several] lines one after another (see [keyboardActions]).
 */
@Composable
fun Input(
  value: TextFieldValue,
  onValueChange: (TextFieldValue) -> Unit,
  modifier: Modifier = Modifier,
  hint: String? = null,
  description: String? = hint,
  singleLine: Boolean = true,
  maxLines: Int = if (singleLine) 1 else 4,
  imeAction: ImeAction = ImeAction.Done,
  keyboardType: KeyboardType = KeyboardType.Text,
  capitalization: KeyboardCapitalization = KeyboardCapitalization.Sentences,
  problem: Boolean = false,
  several: Boolean = false,
  onAction: () -> Unit = {},
) {
  val colors = WaypointTheme.colors
  val focus = LocalFocusManager.current
  var focused by remember { mutableStateOf(false) }
  BasicTextField(
    value = value,
    // The iPhone keyboard's curly quotes go in straight, as the PC and Android type them, so a search finds them.
    onValueChange = { typed -> onValueChange(typed.copy(text = SmartPunctuation.straightQuotes(typed.text))) },
    singleLine = singleLine,
    maxLines = maxLines,
    textStyle = WaypointTheme.type.bodyLarge.copy(color = colors.text),
    cursorBrush = SolidColor(colors.text),
    keyboardOptions = KeyboardOptions(capitalization = capitalization, keyboardType = keyboardType, imeAction = imeAction),
    keyboardActions = keyboardActions(focus, several, value.text, onAction),
    modifier = modifier.onFocusChanged { focused = it.isFocused }.then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
    decorationBox = { inner -> InputFrame(focused, problem, hint.takeIf { value.text.isEmpty() }, inner) },
  )
}

/** [Input] for plain words, such as the search box. */
@Composable
fun Input(
  value: String,
  onValueChange: (String) -> Unit,
  modifier: Modifier = Modifier,
  hint: String? = null,
  description: String? = hint,
  imeAction: ImeAction = ImeAction.Done,
  capitalization: KeyboardCapitalization = KeyboardCapitalization.Sentences,
  onAction: () -> Unit = {},
) {
  val colors = WaypointTheme.colors
  val focus = LocalFocusManager.current
  var focused by remember { mutableStateOf(false) }
  BasicTextField(
    value = value,
    onValueChange = { typed -> onValueChange(SmartPunctuation.straightQuotes(typed)) },
    singleLine = true,
    textStyle = WaypointTheme.type.bodyLarge.copy(color = colors.text),
    cursorBrush = SolidColor(colors.text),
    keyboardOptions = KeyboardOptions(capitalization = capitalization, imeAction = imeAction),
    keyboardActions = keyboardActions(focus, several = false, typed = value, onAction = onAction),
    modifier = modifier.onFocusChanged { focused = it.isFocused }.then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
    decorationBox = { inner -> InputFrame(focused, false, hint.takeIf { value.isEmpty() }, inner) },
  )
}

/**
 * The click for Save, or another button that keeps what the boxes beside it hold: the keyboard goes away as the
 * keyboard's own Done would have it, and then [save] runs. What it says back is under the boxes, where the keyboard
 * would cover it, and the iPhone has no back gesture to put a keyboard away.
 */
@Composable
internal fun savingClick(save: () -> Unit): () -> Unit {
  val focus = LocalFocusManager.current
  return {
    if (KeyboardWay.closesOnButton()) focus.clearFocus()
    save()
  }
}

/**
 * What the keyboard's action key does in every box: [onAction], and then the keyboard goes away by [KeyboardWay]'s
 * rules. Giving Compose these replaces its own "Done hides the keyboard", and the iPhone has no back gesture to put
 * a keyboard away, so without this it stayed up, over the bottom bar, for good. [typed] is what the box holds as
 * the key is pressed, before [onAction] clears it.
 */
internal fun keyboardActions(focus: FocusManager, several: Boolean, typed: String, onAction: () -> Unit): KeyboardActions {
  val pressed = { key: ActionKey ->
    onAction()
    if (KeyboardWay.closesAfter(key, several, typed)) focus.clearFocus()
  }
  return KeyboardActions(
    onDone = { pressed(ActionKey.Done) },
    onSend = { pressed(ActionKey.Send) },
    onSearch = { pressed(ActionKey.Search) },
    onGo = { pressed(ActionKey.Go) },
    onNext = { pressed(ActionKey.Next) },
  )
}

/**
 * The strip over the keyboard: Done at its end puts the keyboard away, whatever box has it. It is the number pad's
 * only way, since that has no action key, and the way out of a box of several lines. WaypointApp shows it.
 */
@Composable
fun KeyboardStrip(onDone: () -> Unit, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxWidth().background(WaypointTheme.colors.background)) {
    Rule()
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
      LinkButton(KeyboardWay.DONE, onDone, description = KeyboardWay.DONE_DESCRIPTION)
    }
  }
}

@Composable
private fun InputFrame(focused: Boolean, problem: Boolean, hint: String?, inner: @Composable () -> Unit) {
  val colors = WaypointTheme.colors
  val edge =
    calmColor(
      when {
        problem -> colors.urgent
        focused -> colors.focus
        else -> colors.inputBorder
      }
    )
  val frame = Modifier.border(if (focused) 2.dp else 1.dp, edge)
  Box(
    Modifier.fillMaxWidth().heightIn(min = 44.dp).background(colors.surface).then(frame).padding(horizontal = 12.dp, vertical = 10.dp),
    contentAlignment = Alignment.CenterStart,
  ) {
    if (hint != null) Words(hint, WaypointTheme.type.bodyLarge, color = colors.quiet, maxLines = 1)
    inner()
  }
}

// Bars

/** The Undo bar: a surface panel in a 1 dp rule frame, what just happened, an outlined small Undo, and ✕. */
@Composable
fun UndoBar(text: String, showUndo: Boolean, onUndo: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier, undoLabel: String = "Undo") {
  val colors = WaypointTheme.colors
  Row(
    modifier
      .fillMaxWidth()
      .padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp, bottom = 8.dp)
      .background(colors.surface)
      .border(1.dp, colors.rule)
      .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    // Read out as soon as it shows, as the Android app's Undo bar is.
    Words(text, WaypointTheme.type.bodyMedium, Modifier.weight(1f).padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
    if (showUndo) OutlinedButton(undoLabel, onUndo, small = true)
    LinkButton("✕", onClose, description = "Close")
  }
}

/**
 * The box at the bottom of a page: a rule over it, the black page, a field and its Add button ([primary] fills it
 * with the accent, as on To do; otherwise it's outlined). The keyboard's action key adds too, and a line that was
 * taken is cleared. The keyboard stays up for the next line; its key on an empty box puts it away.
 */
@Composable
fun CaptureBar(
  hint: String,
  onAdd: (String) -> Boolean,
  modifier: Modifier = Modifier,
  description: String = hint,
  primary: Boolean = true,
  button: String = "Add",
  multiLine: Boolean = false,
) {
  var field by remember { mutableStateOf(TextFieldValue("")) }
  val add = { if (field.text.isNotBlank() && onAdd(field.text)) field = TextFieldValue("") }
  Column(modifier.fillMaxWidth().background(WaypointTheme.colors.background)) {
    Rule()
    Row(Modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      Input(
        field,
        { field = it },
        Modifier.weight(1f),
        hint = hint,
        description = description,
        singleLine = !multiLine,
        imeAction = if (multiLine) ImeAction.Send else ImeAction.Done,
        several = true,
        onAction = { add() },
      )
      val buttonModifier = Modifier.padding(start = 8.dp)
      if (primary) PrimaryButton(button, { add() }, buttonModifier) else OutlinedButton(button, { add() }, buttonModifier)
    }
  }
}

// Boxes and glyphs

/** The PC's done box: an empty square with a thin grey frame, and a white X in it when done. */
@Composable
fun DoneBox(done: Boolean, modifier: Modifier = Modifier, size: Dp = 20.dp, frame: Color = WaypointTheme.colors.boxFrame) {
  val colors = WaypointTheme.colors
  // The X fades and grows in as the box is ticked, and fades back out.
  val ticked by animateFloatAsState(if (done) 1f else 0f, Motion.calm(Motion.SHORT), label = "done")
  Canvas(modifier.size(size)) {
    val line = 1.5.dp.toPx()
    val half = line / 2
    drawRect(color = frame, topLeft = Offset(half, half), size = Size(this.size.width - line, this.size.height - line), style = Stroke(line))
    if (ticked > 0f) {
      val grow = 0.6f + 0.4f * ticked
      val middle = this.size.width / 2
      val reach = (middle - this.size.width * 0.3f) * grow
      val stroke = 1.75.dp.toPx()
      val ink = colors.text.copy(alpha = colors.text.alpha * ticked)
      drawLine(ink, Offset(middle - reach, middle - reach), Offset(middle + reach, middle + reach), stroke, StrokeCap.Square)
      drawLine(ink, Offset(middle + reach, middle - reach), Offset(middle - reach, middle + reach), stroke, StrokeCap.Square)
    }
  }
}

/** The PC's form check box (Hide done, a list's entry): filled with the accent and a black tick when checked. */
@Composable
fun TickBox(checked: Boolean, modifier: Modifier = Modifier, size: Dp = 18.dp) {
  val colors = WaypointTheme.colors
  // The fill and the tick fade in over the frame as it's checked, and back out.
  val ticked by animateFloatAsState(if (checked) 1f else 0f, Motion.calm(Motion.SHORT), label = "tick")
  Canvas(modifier.size(size)) {
    val line = 1.5.dp.toPx()
    val half = line / 2
    if (ticked < 1f) drawRect(colors.boxFrame, topLeft = Offset(half, half), size = Size(this.size.width - line, this.size.height - line), style = Stroke(line))
    if (ticked > 0f) {
      drawRect(colors.accent.copy(alpha = colors.accent.alpha * ticked))
      val w = this.size.width
      val tick =
        Path().apply {
          moveTo(w * 0.22f, w * 0.52f)
          lineTo(w * 0.42f, w * 0.72f)
          lineTo(w * 0.78f, w * 0.30f)
        }
      drawPath(tick, colors.onAccent.copy(alpha = colors.onAccent.alpha * ticked), style = Stroke(1.75.dp.toPx(), cap = StrokeCap.Square))
    }
  }
}

/** The 3 dp mark beside something (the page list's current page). */
@Composable
fun MarkBar(color: Color, modifier: Modifier = Modifier) {
  Box(modifier.width(3.dp).background(color))
}

/** Three lines, the button for the page list. */
@Composable
fun MenuGlyph(modifier: Modifier = Modifier, color: Color = WaypointTheme.colors.text) {
  Canvas(modifier.size(20.dp)) {
    val stroke = 1.75.dp.toPx()
    val left = size.width * 0.12f
    val right = size.width * 0.88f
    for (y in listOf(0.25f, 0.5f, 0.75f)) drawLine(color, Offset(left, size.height * y), Offset(right, size.height * y), stroke)
  }
}

/** An arrow pointing left, Back. */
@Composable
fun BackGlyph(color: Color = WaypointTheme.colors.text) {
  Canvas(Modifier.size(20.dp)) {
    val stroke = 1.75.dp.toPx()
    val w = size.width
    drawLine(color, Offset(w * 0.15f, w * 0.5f), Offset(w * 0.85f, w * 0.5f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.15f, w * 0.5f), Offset(w * 0.42f, w * 0.23f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.15f, w * 0.5f), Offset(w * 0.42f, w * 0.77f), stroke, StrokeCap.Square)
  }
}

/** A plus, a New button. */
@Composable
fun PlusGlyph(color: Color = WaypointTheme.colors.text) {
  Canvas(Modifier.size(20.dp)) {
    val stroke = 1.75.dp.toPx()
    val w = size.width
    drawLine(color, Offset(w * 0.5f, w * 0.15f), Offset(w * 0.5f, w * 0.85f), stroke, StrokeCap.Square)
    drawLine(color, Offset(w * 0.15f, w * 0.5f), Offset(w * 0.85f, w * 0.5f), stroke, StrokeCap.Square)
  }
}
