package io.github.dl4p1n.waypoint.composeapp.notes

import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import io.github.dl4p1n.waypoint.composeapp.ui.calmColor
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.core.notes.InlineMark
import io.github.dl4p1n.waypoint.core.notes.ItemType

/** The text styles the toolbar's style menu offers, by heading level: 0 is Normal. */
internal val TextStyles = listOf("Normal", "Heading 1", "Heading 2", "Heading 3")

/**
 * The PC's note toolbar (NoteToolbar.xaml), above the keyboard, as on Android: Normal or Heading 1 to 3, bold,
 * italic, underline, strikethrough, code, clear formatting, bulleted and numbered lists, checklist, quote, link, undo
 * and redo. On a list item it also has Indent and Outdent, since a phone has no Tab key. In Show Markdown it has only
 * undo and redo. [onStyle] opens the style menu, which the screen shows.
 */
@Composable
internal fun NoteToolbar(state: EditorState, onLink: () -> Unit, onStyle: () -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  val format = state.format
  val raw = state.doc.raw
  Column(modifier.fillMaxWidth().background(colors.background)) {
    Rule()
    Row(
      Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      if (!raw) {
        StyleButton(format.heading, enabled = format.editable, onStyle)
        Gap()
        val base = WaypointTheme.type.labelLarge
        Tool("B", "Bold", format.bold, format.editable, base.copy(fontWeight = FontWeight.Bold)) { state.command { toggleInline(InlineMark.Bold) } }
        Tool("I", "Italic", format.italic, format.editable, base.copy(fontStyle = FontStyle.Italic)) { state.command { toggleInline(InlineMark.Italic) } }
        Tool("U", "Underline", format.underline, format.editable, base.copy(textDecoration = TextDecoration.Underline)) {
          state.command { toggleInline(InlineMark.Underline) }
        }
        Tool("S", "Strikethrough", format.strike, format.editable, base.copy(textDecoration = TextDecoration.LineThrough)) {
          state.command { toggleInline(InlineMark.Strike) }
        }
        Tool("</>", "Code", format.code, format.editable, base.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp)) {
          state.command { toggleInline(InlineMark.Code) }
        }
        Tool("Tx", "Clear formatting", null, format.editable) { state.command { clearFormatting() } }
        Gap()
        Tool("•≡", "Bulleted list", format.list == ItemType.Bullet, format.editable) { state.command { toggleList(ItemType.Bullet) } }
        Tool("1.", "Numbered list", format.list == ItemType.Number, format.editable) { state.command { toggleList(ItemType.Number) } }
        Tool("☐", "Checklist", format.list == ItemType.Task, format.editable) { state.command { toggleList(ItemType.Task) } }
        Reveal(format.list != null, sideways = true) {
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Tool("→", "Indent", null, true) { state.command { indent(1) } }
            Tool("←", "Outdent", null, true) { state.command { indent(-1) } }
          }
        }
        Tool("”", "Quote", format.quote, format.editable) { state.command { toggleQuote() } }
        Tool("Link", "Link", format.link, format.editable, wide = true, onClick = onLink)
        Gap()
      }
      Tool("↶", "Undo", null, state.canUndo) { state.command { undo() } }
      Tool("↷", "Redo", null, state.canRedo) { state.command { redo() } }
    }
  }
}

@Composable
private fun Gap() {
  Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(20.dp).background(WaypointTheme.colors.rule))
}

/**
 * One toolbar button, a square cell in a 1 dp rule frame. [on] is null for a button that isn't on or off. Pressed on,
 * it has the surface fill, white words and an accent line.
 */
@Composable
private fun Tool(
  glyph: String,
  name: String,
  on: Boolean?,
  enabled: Boolean,
  style: TextStyle = WaypointTheme.type.labelLarge,
  wide: Boolean = false,
  onClick: () -> Unit,
) {
  val colors = WaypointTheme.colors
  val base =
    Modifier.height(44.dp)
      .widthIn(min = if (wide) 52.dp else 44.dp)
      .focusOutline()
      .background(calmColor(if (on == true) colors.surface else colors.background))
      .border(1.dp, colors.rule)
  val clickable =
    if (on != null) {
      base.toggleable(value = on, enabled = enabled, role = Role.Checkbox) { onClick() }
    } else {
      base.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    }
  Box(clickable.semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
    BasicText(glyph, Modifier.padding(horizontal = 8.dp), style = style.copy(color = calmColor(if (enabled) colors.secondaryText.takeIf { on != true } ?: colors.text else colors.quiet)))
    // The accent line fades in under a style that's on.
    val line = calmColor(if (on == true) colors.accent else colors.accent.copy(alpha = 0f))
    if (on != null) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(width = 16.dp, height = 2.dp).background(line))
  }
}

/** "Normal ▾": opens the text style menu, Normal or Heading 1 to 3. */
@Composable
private fun StyleButton(heading: Int, enabled: Boolean, onClick: () -> Unit) {
  val colors = WaypointTheme.colors
  Box(
    Modifier.height(44.dp).widthIn(min = 92.dp).focusOutline().border(1.dp, WaypointTheme.colors.rule).clickable(enabled = enabled, role = Role.DropdownList, onClick = onClick).semantics { contentDescription = "Text style" },
    contentAlignment = Alignment.CenterStart,
  ) {
    BasicText(
      (TextStyles.getOrNull(heading) ?: "Heading $heading") + "  ▾",
      Modifier.padding(horizontal = 8.dp),
      style = WaypointTheme.type.labelLarge.copy(color = if (enabled) colors.text else colors.quiet),
    )
  }
}
