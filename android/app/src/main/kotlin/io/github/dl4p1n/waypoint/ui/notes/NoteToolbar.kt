package io.github.dl4p1n.waypoint.ui.notes

import io.github.dl4p1n.waypoint.ui.common.calmColor
import io.github.dl4p1n.waypoint.ui.common.calmFloat
import io.github.dl4p1n.waypoint.ui.common.Motion
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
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
import androidx.compose.foundation.clickable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
import io.github.dl4p1n.waypoint.core.notes.InlineMark
import io.github.dl4p1n.waypoint.core.notes.ItemType
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuItem
import io.github.dl4p1n.waypoint.ui.common.focusRing
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

object NoteToolbarTags {
  const val BAR = "note-toolbar"

  fun tool(name: String) = "note-tool-$name"
}

/**
 * The PC's note toolbar (NoteToolbar.xaml), above the keyboard: Normal or Heading 1 to 3, bold, italic, underline,
 * strikethrough, code, clear formatting, bulleted and numbered lists, checklist, quote, link, undo and redo. On a
 * list item it also has Indent and Outdent, since a phone has no Tab key. In Show Markdown it has only undo and redo.
 */
@Composable
fun NoteToolbar(state: EditorState, onLink: () -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  val format = state.format
  val raw = state.doc.raw
  Column(modifier.fillMaxWidth().background(colors.background).testTag(NoteToolbarTags.BAR)) {
    HorizontalDivider(color = colors.rule)
    Row(
      Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (!raw) {
        StylePicker(format.heading, enabled = format.editable) { level -> state.command { setHeading(level) } }
        Gap()
        val base = MaterialTheme.typography.labelLarge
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
        if (format.list != null) {
          Tool("→", "Indent", null, true) { state.command { indent(1) } }
          Tool("←", "Outdent", null, true) { state.command { indent(-1) } }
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
 * One toolbar button, a 44 dp cell with a 1 dp rule frame. [on] is null for a button that isn't on or off. Pressed on,
 * it has the surface fill and an accent line.
 */
@Composable
private fun Tool(
  glyph: String,
  name: String,
  on: Boolean?,
  enabled: Boolean,
  style: TextStyle = MaterialTheme.typography.labelLarge,
  wide: Boolean = false,
  onClick: () -> Unit,
) {
  val colors = WaypointTheme.colors
  val base =
    Modifier.height(44.dp)
      .widthIn(min = if (wide) 52.dp else 44.dp)
      .focusRing()
      .background(calmColor(if (on == true) colors.surface else colors.background))
      .border(1.dp, colors.rule)
  val clickable =
    if (on != null) {
      base.toggleable(value = on, enabled = enabled, role = Role.Checkbox) { onClick() }
    } else {
      base.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    }
  Box(clickable.semantics { contentDescription = name }.testTag(NoteToolbarTags.tool(name)), contentAlignment = Alignment.Center) {
    Text(glyph, style = style, color = calmColor(if (enabled) colors.text else colors.quiet), modifier = Modifier.padding(horizontal = 8.dp))
    // The tool's mark fades in as it's turned on.
    val mark = calmFloat(if (on == true) 1f else 0f, Motion.SHORT)
    if (mark > 0f) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(width = 16.dp, height = 2.dp).graphicsLayer { alpha = mark }.background(colors.accent))
  }
}

/** "Normal ▾": the text style menu, Normal or Heading 1 to 3. */
@Composable
private fun StylePicker(heading: Int, enabled: Boolean, onPick: (Int) -> Unit) {
  val colors = WaypointTheme.colors
  var open by remember { mutableStateOf(false) }
  Box {
    Box(
      Modifier.height(44.dp)
        .widthIn(min = 92.dp)
        .focusRing()
        .border(1.dp, colors.rule)
        .clickable(enabled = enabled, role = Role.DropdownList) { open = true }
        .semantics { contentDescription = "Text style" }
        .testTag(NoteToolbarTags.tool("Text style")),
      contentAlignment = Alignment.CenterStart,
    ) {
      Text(
        (if (heading > 0) "Heading $heading" else "Normal") + "  ▾",
        style = MaterialTheme.typography.labelLarge,
        color = if (enabled) colors.text else colors.quiet,
        modifier = Modifier.padding(horizontal = 8.dp),
      )
    }
    WaypointMenu(expanded = open, onDismissRequest = { open = false }) {
      listOf("Normal", "Heading 1", "Heading 2", "Heading 3").forEachIndexed { level, name ->
        WaypointMenuItem(
          name,
          onClick = {
            open = false
            onPick(level)
          },
        )
      }
    }
  }
}
