package io.github.dl4p1n.waypoint.composeapp.notes

import io.github.dl4p1n.waypoint.composeapp.ui.Changing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointColors
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.core.notes.EditorLine
import io.github.dl4p1n.waypoint.core.notes.InlineMark
import io.github.dl4p1n.waypoint.core.notes.InlineStyle
import io.github.dl4p1n.waypoint.core.notes.ItemType
import io.github.dl4p1n.waypoint.core.notes.LineKind
import io.github.dl4p1n.waypoint.core.notes.NoteDoc
import io.github.dl4p1n.waypoint.core.notes.Segment

/*
 * The note editor, ported from the Android app's ui/notes/MarkdownEditor.kt onto Compose Foundation: the same shared
 * NoteDoc (the PC's Markdown editor model) under it, the same line-per-field layout and the same look. Keep the two
 * in step.
 */

/**
 * Each line's text starts with one hidden space. The keyboard deletes it when Backspace is pressed at the start of
 * the line, which is how the editor hears that Backspace (a keyboard sends nothing for a Backspace with nothing
 * before it). A space rather than an invisible character, so the keyboard still starts each line with a capital.
 */
internal const val LEAD = " "

/** Where a line's caret should go after the note moved it, such as onto a new line after Enter. */
data class CaretRequest(val start: Int, val end: Int, val nonce: Int)

/**
 * The note editor for a screen: the [NoteDoc] and its lines as Compose state, and what carries the caret from the
 * document to the line fields. Each line is its own text field in a lazy list, so a key costs the same in a 10,000
 * line note as in a short one.
 */
@Stable
class EditorState(markdown: String, raw: Boolean = false, private val onEdited: () -> Unit = {}) {
  val doc = NoteDoc(markdown, raw)
  val lines = mutableStateListOf<EditorLine>().also { it.addAll(doc.lines) }
  var format by mutableStateOf(doc.format())
    private set
  var canUndo by mutableStateOf(false)
    private set
  var canRedo by mutableStateOf(false)
    private set

  /** Changes when list numbers may have changed. */
  var numbers by mutableIntStateOf(0)
    private set
  internal val requests = mutableStateMapOf<Long, CaretRequest>()
  internal val focusers = HashMap<Long, FocusRequester>()

  /** A line to scroll to, because the caret went to a line that isn't on screen. */
  var scrollRequest by mutableStateOf<Int?>(null)
  private var nonce = 0

  init {
    doc.onChange { change ->
      val sameShape =
        change.removed == 1 && change.inserted.size == 1 && lines.getOrNull(change.start)?.info?.shape == change.inserted[0].info.shape
      lines.removeRange(change.start, change.start + change.removed)
      lines.addAll(change.start, change.inserted)
      if (!sameShape) numbers++
      onEdited()
    }
  }

  val markdown: String
    get() = doc.markdown()

  internal fun refresh() {
    format = doc.format()
    canUndo = doc.canUndo
    canRedo = doc.canRedo
  }

  /** Puts the caret where the document says, on the line's field, after a command or Enter. */
  fun moveCaret() {
    val caret = doc.caret
    val line = doc.lines.getOrNull(caret.line) ?: return
    requests[line.id] = CaretRequest(caret.start, caret.end, ++nonce)
    val focuser = focusers[line.id]
    if (focuser != null) runCatching { focuser.requestFocus() } else scrollRequest = caret.line
    refresh()
  }

  /** A toolbar command or a key: runs it on the document and puts the caret back on its line. */
  fun command(action: NoteDoc.() -> Unit) {
    doc.action()
    moveCaret()
  }

  fun toggleCheck(index: Int) {
    doc.toggleCheck(index)
    refresh()
  }

  private fun resolve(index: Int, id: Long): Int? {
    if (doc.lines.getOrNull(index)?.id == id) return index
    return doc.indexOf(id).takeIf { it >= 0 }
  }

  internal fun onFocus(index: Int, id: Long, selection: TextRange) {
    val i = resolve(index, id) ?: return
    doc.select(i, selection.start - LEAD.length, selection.end - LEAD.length)
    refresh()
  }

  /**
   * What the keyboard did to a line's field: moved the caret, typed, deleted, or pasted. [show] puts a value in the
   * field at once, so what the keyboard is composing stays as it is.
   */
  internal fun onValueChange(index: Int, id: Long, old: TextFieldValue, new: TextFieldValue, show: (TextFieldValue) -> Unit) {
    val i = resolve(index, id) ?: return
    if (new.text == old.text) {
      val selection = TextRange(maxOf(LEAD.length, new.selection.start), maxOf(LEAD.length, new.selection.end))
      show(new.copy(selection = selection))
      doc.select(i, selection.start - LEAD.length, selection.end - LEAD.length)
      refresh()
      return
    }
    val before = old.text.substring(LEAD.length)
    if (!new.text.startsWith(LEAD)) {
      // The hidden space went: Backspace at the start of the line, perhaps with more deleted after it.
      if (new.text != before) {
        val (start, end, inserted) = difference(before, new.text, new.selection.start)
        doc.replace(i, start, end, inserted)
      }
      doc.backspaceAtStart(i)
      moveCaret()
      return
    }
    val after = new.text.substring(LEAD.length)
    val caret = new.selection.start - LEAD.length
    val (start, end, inserted) = difference(before, after, caret)
    show(new)
    doc.replace(i, start, end, inserted)
    val now = doc.lines.getOrNull(i)
    if (now?.id != id || now.text != after || doc.caret.line != i) {
      // The note did more than the keyboard: a new line, a typed shortcut, or a paste of several lines.
      moveCaret()
    } else {
      doc.select(i, caret, new.selection.end - LEAD.length)
      refresh()
    }
  }

  /** Delete at the end of a line, and the editor's shortcuts, from a hardware keyboard (Ctrl or ⌘). */
  internal fun onKey(event: KeyEvent, index: Int, id: Long, value: TextFieldValue, openLink: () -> Unit): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val i = resolve(index, id) ?: return false
    val line = doc.lines[i]
    val ctrl = event.isCtrlPressed || event.isMetaPressed
    val shift = event.isShiftPressed
    when {
      event.key == Key.Enter && ctrl -> toggleCheck(i)
      event.key == Key.Tab && (line.info.kind == LineKind.Item || line.info.kind == LineKind.More) -> command { indent(if (shift) -1 else 1) }
      event.key == Key.Delete && !ctrl && value.selection.collapsed && value.selection.start == value.text.length && i < doc.lines.lastIndex ->
        command { deleteAtEnd(i) }
      ctrl && event.key == Key.B -> command { toggleInline(InlineMark.Bold) }
      ctrl && event.key == Key.I -> command { toggleInline(InlineMark.Italic) }
      ctrl && event.key == Key.U -> command { toggleInline(InlineMark.Underline) }
      ctrl && shift && event.key == Key.X -> command { toggleInline(InlineMark.Strike) }
      ctrl && event.key == Key.K -> openLink()
      ctrl && (event.key == Key.Y || shift && event.key == Key.Z) -> command { redo() }
      ctrl && event.key == Key.Z -> command { undo() }
      else -> return false
    }
    return true
  }

  /** A tap under the last line: the caret goes to the end of the note, on a line that can be typed in. */
  fun tapEnd() {
    val index = doc.lineAtEnd()
    doc.select(index, doc.lines[index].text.length)
    moveCaret()
  }

  companion object {
    /**
     * What changed between two texts of a line, as a range of the old one and what took its place. The caret after
     * the change says where it ended, so typing "a" after "a" is read where it was typed.
     */
    fun difference(before: String, after: String, caret: Int): Triple<Int, Int, String> {
      val tail = after.length - caret.coerceIn(0, after.length)
      var suffix = if (tail <= before.length && before.endsWith(after.substring(after.length - tail))) tail else 0
      if (suffix == 0) {
        while (suffix < before.length && suffix < after.length && before[before.length - 1 - suffix] == after[after.length - 1 - suffix]) suffix++
      }
      var prefix = 0
      val most = minOf(before.length, after.length) - suffix
      while (prefix < most && before[prefix] == after[prefix]) prefix++
      return Triple(prefix, before.length - suffix, after.substring(prefix, after.length - suffix))
    }
  }
}

/** Hides each line's leading space from view; the caret can't go before it. */
private object Lead : OffsetMapping {
  override fun originalToTransformed(offset: Int): Int = maxOf(0, offset - LEAD.length)

  override fun transformedToOriginal(offset: Int): Int = offset + LEAD.length
}

/** Draws a line's formatting: its marks are already gone, kept only as styles beside the text. */
private class LineLook(private val segments: List<Segment>, private val colors: WaypointColors, private val plain: Boolean) : VisualTransformation {
  override fun filter(text: AnnotatedString): TransformedText {
    val shown = text.text.substring(minOf(LEAD.length, text.length))
    val styled =
      buildAnnotatedString {
        append(shown)
        if (!plain && segments.sumOf { it.text.length } == shown.length) {
          var at = 0
          for (segment in segments) {
            val span = span(segment.style)
            if (span != null) addStyle(span, at, at + segment.text.length)
            at += segment.text.length
          }
        }
      }
    return TransformedText(styled, Lead)
  }

  private fun span(style: InlineStyle): SpanStyle? {
    if (style == InlineStyle.Plain) return null
    val decorations = buildList {
      if (style.underline || style.link != null) add(TextDecoration.Underline)
      if (style.strike) add(TextDecoration.LineThrough)
    }
    return SpanStyle(
      color = if (style.link != null) colors.accent else Color.Unspecified,
      fontWeight = if (style.bold) FontWeight.Bold else null,
      fontStyle = if (style.italic) FontStyle.Italic else null,
      fontFamily = if (style.code) FontFamily.Monospace else null,
      background = if (style.code) colors.surface else Color.Unspecified,
      textDecoration = if (decorations.isEmpty()) null else TextDecoration.combine(decorations),
    )
  }

  override fun equals(other: Any?): Boolean = other is LineLook && other.segments == segments && other.colors == colors && other.plain == plain

  override fun hashCode(): Int = segments.hashCode() * 31 + plain.hashCode()
}

private val Indent = 24.dp

/**
 * The note's lines, each its own field: headings, list items with their bullets, numbers, or ☐/☑ boxes to tap,
 * quotes with their bar, code, rules, and the tables and HTML the editor keeps as they are.
 */
@Composable
fun MarkdownEditor(
  state: EditorState,
  modifier: Modifier = Modifier,
  listState: LazyListState = rememberLazyListState(),
  contentPadding: PaddingValues = PaddingValues(0.dp),
  onOpenLink: () -> Unit = {},
  header: (@Composable () -> Unit)? = null,
) {
  LaunchedEffect(state.scrollRequest) {
    val line = state.scrollRequest ?: return@LaunchedEffect
    listState.scrollToItem(line + if (header != null) 1 else 0)
    state.scrollRequest = null
  }
  LazyColumn(state = listState, contentPadding = contentPadding, modifier = modifier) {
    if (header != null) item(key = "header") { header() }
    itemsIndexed(state.lines, key = { _, line -> line.id }, contentType = { _, line -> line.info.kind }) { index, line ->
      EditorLineRow(line, index, state, onOpenLink)
    }
    item(key = "end") {
      Box(
        Modifier.fillMaxWidth()
          .height(240.dp)
          .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = state::tapEnd)
          .semantics { contentDescription = "Keep writing" }
      )
    }
  }
}

private fun monospace(body: TextStyle) = body.copy(fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 20.sp)

@Composable
private fun EditorLineRow(line: EditorLine, index: Int, state: EditorState, onOpenLink: () -> Unit) {
  val colors = WaypointTheme.colors
  val info = line.info
  val body = WaypointTheme.type.bodyLarge
  val raw = state.doc.raw
  val margins = Modifier.padding(start = PageMargins.Start, end = PageMargins.End)
  when (info.kind) {
    LineKind.Rule -> Box(margins.fillMaxWidth().height(28.dp), contentAlignment = Alignment.Center) { Rule() }
    LineKind.Raw ->
      SelectionContainer(margins.padding(vertical = 4.dp)) { BasicText(line.code, style = monospace(body).copy(color = colors.secondaryText)) }
    LineKind.Code ->
      Box(margins.padding(vertical = 3.dp).fillMaxWidth().background(colors.surface).padding(horizontal = 10.dp, vertical = 6.dp)) {
        LineField(line, index, state, monospace(body), onOpenLink, plain = true)
      }
    else -> {
      val style =
        when {
          raw -> monospace(body)
          info.kind == LineKind.Heading ->
            when (info.level) {
              1 -> body.copy(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold)
              2 -> body.copy(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
              3 -> body.copy(fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
              else -> body.copy(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
            }
          info.kind == LineKind.Quote || info.kind == LineKind.Item && info.type == ItemType.Task && info.checked ->
            body.copy(color = colors.secondaryText)
          else -> body
        }
      Row(margins.fillMaxWidth().padding(vertical = if (info.kind == LineKind.Heading) 4.dp else 2.dp), verticalAlignment = Alignment.Top) {
        when (info.kind) {
          LineKind.Item -> {
            Spacer(Modifier.width(Indent * info.level))
            ItemMark(line, index, state)
          }
          LineKind.More -> Spacer(Modifier.width(Indent * (info.level + 1)))
          LineKind.Quote -> {
            Box(Modifier.width(3.dp).heightIn(min = 22.dp).height(22.dp).background(colors.rule))
            Spacer(Modifier.width(12.dp))
          }
          else -> Unit
        }
        LineField(line, index, state, style, onOpenLink, plain = raw, modifier = Modifier.weight(1f))
      }
    }
  }
}

/** A bullet, a number, or a checklist box drawn as ☐ or ☑ where the marker goes. A tap on the box ticks it. */
@Composable
private fun ItemMark(line: EditorLine, index: Int, state: EditorState) {
  val colors = WaypointTheme.colors
  val info = line.info
  val body = WaypointTheme.type.bodyLarge.copy(color = colors.text)
  when (info.type) {
    ItemType.Task -> {
      val ticked = info.checked
      Box(
        Modifier.width(Indent + 12.dp)
          .heightIn(min = 30.dp)
          .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = { state.toggleCheck(state.doc.indexOf(line.id).takeIf { it >= 0 } ?: index) },
          )
          .semantics {
            role = Role.Checkbox
            contentDescription = "Done: ${line.text}"
            stateDescription = if (ticked) "Ticked" else "Not ticked"
          },
        contentAlignment = Alignment.TopStart,
      ) {
        // Ticking crossfades the box to the ticked one.
        Changing(ticked) { on -> BasicText(if (on) "☑" else "☐", style = body.copy(fontSize = 19.sp, lineHeight = 22.sp, color = if (on) colors.secondaryText else colors.text)) }
      }
    }
    ItemType.Number -> {
      @Suppress("UNUSED_VARIABLE") val version = state.numbers
      Box(Modifier.width(Indent + 6.dp)) { BasicText("${state.doc.shownNumber(index)}${info.delimiter}", style = body) }
    }
    ItemType.Bullet ->
      Box(Modifier.width(Indent)) {
        BasicText(
          when (info.level % 3) {
            0 -> "•"
            1 -> "◦"
            else -> "▪"
          },
          style = body,
        )
      }
  }
}

@Composable
private fun LineField(
  line: EditorLine,
  index: Int,
  state: EditorState,
  style: TextStyle,
  onOpenLink: () -> Unit,
  plain: Boolean,
  modifier: Modifier = Modifier,
) {
  val colors = WaypointTheme.colors
  val focuser = remember { FocusRequester() }
  DisposableEffect(line.id) {
    state.focusers[line.id] = focuser
    onDispose { if (state.focusers[line.id] === focuser) state.focusers.remove(line.id) }
  }
  val text = line.text
  var value by remember(line.id) { mutableStateOf(TextFieldValue(LEAD + text, TextRange(LEAD.length + text.length))) }
  if (value.text.length != LEAD.length + text.length || !value.text.regionMatches(LEAD.length, text, 0, text.length)) {
    // The note changed this line itself, such as a typed shortcut taking its marks away.
    val selection = value.selection
    val most = LEAD.length + text.length
    value = TextFieldValue(LEAD + text, TextRange(selection.start.coerceIn(LEAD.length, most), selection.end.coerceIn(LEAD.length, most)))
  }
  val request = state.requests[line.id]
  LaunchedEffect(request) {
    if (request == null) return@LaunchedEffect
    val most = LEAD.length + line.text.length
    value =
      value.copy(
        selection = TextRange((request.start + LEAD.length).coerceIn(LEAD.length, most), (request.end + LEAD.length).coerceIn(LEAD.length, most)),
        composition = null,
      )
    runCatching { focuser.requestFocus() }
    state.requests.remove(line.id)
  }
  val look = remember(line.segments, colors, plain) { LineLook(line.segments, colors, plain || line.info.kind == LineKind.Code) }
  BasicTextField(
    value = value,
    onValueChange = { new -> state.onValueChange(index, line.id, value, new) { value = it } },
    textStyle = style.copy(color = if (style.color == Color.Unspecified) colors.text else style.color),
    cursorBrush = SolidColor(colors.text),
    visualTransformation = look,
    keyboardOptions = KeyboardOptions(capitalization = if (plain) KeyboardCapitalization.None else KeyboardCapitalization.Sentences),
    modifier =
      modifier
        .fillMaxWidth()
        .focusRequester(focuser)
        .onFocusChanged { if (it.isFocused) state.onFocus(index, line.id, value.selection) }
        .onPreviewKeyEvent { state.onKey(it, index, line.id, value, onOpenLink) },
  )
}
