package io.github.dl4p1n.waypoint.core.notes

import io.github.dl4p1n.waypoint.core.SmartPunctuation

/**
 * One line of the editor: a lasting [id] for the screen, its record, and its formatted text. A line is never changed
 * in place; an edit makes a new one with the same id, so the screen keeps its place and undo can put the old one back.
 */
class EditorLine(val id: Long, val info: LineInfo, val segments: List<Segment>, val code: String = "") {
  /** What the line shows: its words, or for a code or raw block its text. */
  val text: String = if (info.kind.isTextLike) segments.joinToString("") { it.text } else code

  /** The line's Markdown once written, so saving writes again only the lines that changed. */
  internal var markdown: String? = null

  fun with(info: LineInfo = this.info, segments: List<Segment> = this.segments, code: String = this.code) =
    EditorLine(id, info, MarkdownInlines.merge(segments), code)
}

/** Where the caret or selection is: a line, and a range in that line's text. */
data class Caret(val line: Int, val start: Int, val end: Int = start) {
  val collapsed: Boolean
    get() = start == end
}

enum class InlineMark {
  Bold,
  Italic,
  Underline,
  Strike,
  Code,
}

/** What the toolbar shows for the caret or selection. */
data class NoteFormat(
  val bold: Boolean = false,
  val italic: Boolean = false,
  val underline: Boolean = false,
  val strike: Boolean = false,
  val code: Boolean = false,
  val link: Boolean = false,
  val heading: Int = 0,
  val list: ItemType? = null,
  val quote: Boolean = false,
  val editable: Boolean = true,
)

/** Lines [start] to [start] + [removed] were taken out and [inserted] put in their place. */
data class LineChange(val start: Int, val removed: Int, val inserted: List<EditorLine>)

/**
 * The formatted note editor's document, without any screen: its lines, the caret, and every edit the PC's editor
 * makes (MarkdownBox.Editing.cs). Typing, Enter and Backspace, the typed Markdown shortcuts, the toolbar's commands,
 * check boxes, links, and undo. [markdown] writes the note back, each untouched line exactly as it was read.
 *
 * With [raw], it's Show Markdown instead: each line of the note is a line of plain text, typed and kept as it is.
 */
class NoteDoc(markdown: String, val raw: Boolean = false) {
  private var nextId = 1L
  private val all = ArrayList<EditorLine>()
  val lines: List<EditorLine>
    get() = all

  /** "\n", or "\r\n" for a note written on Windows, for new lines. */
  val newline: String

  var caret = Caret(0, 0)
    private set

  /** Formatting chosen for what's typed next with nothing selected, such as Bold pressed before typing. */
  private var pending: InlineStyle? = null
  private var pendingAt: Caret? = null

  private class Step(
    val start: Int,
    val before: List<EditorLine>,
    var after: List<EditorLine>,
    val caretBefore: Caret,
    var caretAfter: Caret,
    val typing: Boolean,
  )

  private val undoSteps = ArrayList<Step>()
  private val redoSteps = ArrayList<Step>()
  private var burstOpen = false
  private val listeners = ArrayList<(LineChange) -> Unit>()
  private var numbers: IntArray? = null

  /** How many times a line's Markdown has been written again, so a test can see typing doesn't rewrite the note. */
  var linesWritten = 0L
    private set

  init {
    if (raw) {
      val pieces = markdown.split('\n')
      newline = if (pieces.size > 1 && pieces[0].endsWith('\r')) "\r\n" else "\n"
      for ((i, piece) in pieces.withIndex()) {
        val last = i == pieces.size - 1
        val text = if (!last && piece.endsWith('\r')) piece.dropLast(1) else piece
        val ending = if (last) "" else if (piece.endsWith('\r')) "\r\n" else "\n"
        val line = EditorLine(nextId++, LineInfo(kind = LineKind.Text, verbatim = true, source = text, ending = ending), listOf(Segment(text)))
        line.markdown = text
        all.add(line)
      }
    } else {
      val loaded = MarkdownLines.parse(markdown)
      newline = loaded.newline
      for (block in loaded.blocks) {
        val line = EditorLine(nextId++, block.info, block.segments, block.text)
        line.markdown = block.info.source
        all.add(line)
      }
    }
  }

  val canUndo: Boolean
    get() = undoSteps.isNotEmpty()

  val canRedo: Boolean
    get() = redoSteps.isNotEmpty()

  /** Calls [listener] after each change to the lines, so a screen can follow them. */
  fun onChange(listener: (LineChange) -> Unit) {
    listeners.add(listener)
  }

  fun indexOf(id: Long): Int = all.indexOfFirst { it.id == id }

  // Writing

  /** The note as Markdown. Only lines that changed since they were last written are written again. */
  fun markdown(): String {
    val out = StringBuilder()
    var previousMarkdown = ""
    for (i in all.indices) {
      val line = all[i]
      val written = markdownOf(i)
      if (i > 0) {
        val previous = all[i - 1]
        out.append(previous.info.ending?.takeIf { it.isNotEmpty() } ?: newline)
        if (!raw && previousMarkdown.isNotBlank() && written.isNotBlank() &&
          (MarkdownLines.needsBlank(previous.info, line.info, written) || MarkdownLines.needsBlankAbove(previous.info, line.info))
        ) {
          out.append(previous.info.hiddenBlank?.takeIf { it.isNotEmpty() } ?: newline)
        }
      }
      out.append(written)
      previousMarkdown = written
    }
    return out.toString()
  }

  private fun markdownOf(index: Int): String {
    val line = all[index]
    line.markdown?.let { return it }
    linesWritten++
    if (raw) return line.text.also { line.markdown = it }
    val info = line.info
    val written = MarkdownLines.write(info, line.segments, line.code) { level -> parentItem(index, level) }
    var markdown = if (info.source != null && written == info.fresh) info.source else written
    if (markdown != info.source && newline == "\r\n" && markdown.contains('\n')) markdown = markdown.replace("\n", "\r\n")
    line.markdown = markdown
    return markdown
  }

  private fun parentItem(index: Int, level: Int): LineInfo? {
    for (i in index - 1 downTo 0) {
      val info = all[i].info
      if (info.kind == LineKind.Item && info.level == level) return info
      if (info.kind != LineKind.Item && info.kind != LineKind.More && !(info.kind == LineKind.Text && all[i].segments.isEmpty())) return null
    }
    return null
  }

  /** The number a numbered item shows, counted the way Markdown counts, which can differ from the one typed. */
  fun shownNumber(index: Int): Int {
    val known = numbers ?: countNumbers().also { numbers = it }
    return known.getOrElse(index) { 1 }
  }

  private fun countNumbers(): IntArray {
    val shown = IntArray(all.size)
    // For each level, the list being counted there: its delimiter, and the number it's up to. Null when none.
    val delimiters = arrayOfNulls<Char>(10)
    val counts = IntArray(10)
    fun clearFrom(level: Int) {
      for (l in maxOf(0, level) until delimiters.size) delimiters[l] = null
    }
    for (i in all.indices) {
      val info = all[i].info
      val level = info.level.coerceIn(0, 9)
      when {
        info.kind == LineKind.Item && info.type == ItemType.Number -> {
          clearFrom(level + 1)
          if (delimiters[level] == info.delimiter) {
            counts[level]++
          } else {
            delimiters[level] = info.delimiter
            counts[level] = info.number
          }
          shown[i] = counts[level]
        }
        info.kind == LineKind.Item -> clearFrom(level)
        info.kind == LineKind.More -> clearFrom(level + 1)
        info.kind == LineKind.Text && all[i].segments.isEmpty() -> Unit
        else -> clearFrom(0)
      }
    }
    return shown
  }

  // Changing lines

  /** Runs [action], which changes [all] and [caret], and keeps it as one step to undo. */
  private inline fun edit(typing: Boolean = false, action: () -> Unit) {
    val before = ArrayList(all)
    val caretBefore = caret
    action()
    var start = 0
    while (start < before.size && start < all.size && before[start] === all[start]) start++
    var end = 0
    while (end < before.size - start && end < all.size - start && before[before.size - 1 - end] === all[all.size - 1 - end]) end++
    if (start < all.size) {
      renumber(start, all.size - 1 - end)
      if (!raw) keepNested(start, all.size - 1 - end)
    }
    commit(before, caretBefore, typing)
  }

  private fun inList(index: Int): Boolean {
    val line = all[index]
    val kind = line.info.kind
    return kind == LineKind.Item || kind == LineKind.More ||
      kind == LineKind.Text && line.segments.isEmpty() && (line.info.source == null || line.info.source == "")
  }

  /**
   * Numbers each numbered list from its first item, counting items at the same level, as Markdown counts them, from
   * the start of the list around [from] to the end of the list around [to]. An item whose number changed writes the new one.
   */
  private fun renumber(from: Int, to: Int) {
    var start = from.coerceIn(0, all.size - 1)
    while (start > 0 && inList(start - 1)) start--
    val counters = ArrayList<Pair<ItemType, Pair<Int, Char>>?>()
    var i = start
    while (i < all.size) {
      if (i > to && !inList(i)) break
      val info = all[i].info
      if (info.kind != LineKind.Item) {
        if (!inList(i)) counters.clear()
        i++
        continue
      }
      val level = maxOf(0, info.level)
      while (counters.size > level + 1) counters.removeAt(counters.size - 1)
      while (counters.size < level + 1) counters.add(null)
      val last = counters[level]
      val number =
        if (info.type != ItemType.Number) 1
        else if (last != null && last.first == ItemType.Number && last.second.second == info.delimiter) last.second.first + 1
        else maxOf(0, info.number)
      counters[level] = info.type to (number to info.delimiter)
      if (info.type == ItemType.Number && info.number != number) all[i] = all[i].with(info = info.copy(number = number))
      i++
    }
  }

  /**
   * Lines under a list item whose marker got wider, such as "1." for "-", or 10 for 9, stay under it when the note is
   * read again: the lists around [from] to [to] are looked at, and a line that would no longer be under its item
   * gets other spaces before it. As on the PC (MarkdownBox.KeepNested).
   */
  private fun keepNested(from: Int, to: Int) {
    fun empty(index: Int) = all[index].info.kind.isTextLike && all[index].text.isEmpty()
    fun nests(index: Int): Boolean {
      val info = all[index].info
      return info.kind == LineKind.Item || info.kind == LineKind.More || info.kind == LineKind.Raw && info.level > 0 ||
        info.kind == LineKind.Text && empty(index)
    }
    var start = from.coerceIn(0, all.size - 1)
    while (start > 0 && nests(start - 1)) start--
    var end = start
    while (end < all.size && (end <= to || nests(end))) end++
    if ((start until end).none { all[it].info.kind == LineKind.Item }) return
    val kept = MarkdownLines.keepNested((start until end).map { all[it].info to empty(it) })
    for ((offset, info) in kept.withIndex()) {
      val line = all[start + offset]
      // What the editor keeps as it is shows its Markdown, so that's what moved.
      if (info !== line.info) all[start + offset] = line.with(info = info, code = if (info.kind == LineKind.Raw) info.source ?: line.code else line.code)
    }
  }

  private fun commit(before: List<EditorLine>, caretBefore: Caret, typing: Boolean) {
    var start = 0
    while (start < before.size && start < all.size && before[start] === all[start]) start++
    var end = 0
    while (end < before.size - start && end < all.size - start && before[before.size - 1 - end] === all[all.size - 1 - end]) end++
    if (start == before.size && start == all.size) return
    val removed = before.subList(start, before.size - end).toList()
    val inserted = all.subList(start, all.size - end).toList()
    record(Step(start, removed, inserted, caretBefore, caret, typing))
    numbers = null
    for (listener in listeners) listener(LineChange(start, removed.size, inserted))
  }

  private fun record(step: Step) {
    redoSteps.clear()
    val last = undoSteps.lastOrNull()
    if (step.typing && burstOpen && last != null && last.typing && last.start == step.start && last.after.size == 1 &&
      step.before.size == 1 && step.before[0] === last.after[0] && step.after.size == 1
    ) {
      last.after = step.after
      last.caretAfter = step.caretAfter
    } else {
      undoSteps.add(step)
    }
    burstOpen = step.typing
  }

  /** Puts one line in place of another during typing, the quick way: no copy of the whole note. */
  private fun replaceLine(index: Int, line: EditorLine, caretAfter: Caret) {
    val old = all[index]
    if (line.info.kind == LineKind.Item || line.info.kind == LineKind.More) {
      // A list's numbers may be written again, so the whole list is looked at.
      edit(typing = true) {
        all[index] = line
        caret = caretAfter
      }
      return
    }
    val caretBefore = caret
    all[index] = line
    caret = caretAfter
    if (old.info.shape != line.info.shape || old.segments.isEmpty() != line.segments.isEmpty()) numbers = null
    record(Step(index, listOf(old), listOf(line), caretBefore, caretAfter, typing = true))
    for (listener in listeners) listener(LineChange(index, 1, listOf(line)))
  }

  private fun newLine(info: LineInfo, segments: List<Segment> = emptyList(), code: String = "") =
    EditorLine(nextId++, info, MarkdownInlines.merge(segments), code)

  // The caret

  /** The caret or selection moved, by a tap or the keyboard. Typing after a move starts a new step to undo. */
  fun select(line: Int, start: Int, end: Int = start) {
    if (line !in all.indices) return
    val length = all[line].text.length
    val moved = Caret(line, start.coerceIn(0, length), end.coerceIn(0, length))
    if (moved != caret) {
      burstOpen = false
      caret = moved
    }
  }

  /** The style what's typed at [offset] gets: the character before it's, as in a word processor, but never a link's end. */
  private fun styleAt(index: Int, offset: Int, end: Int = offset): InlineStyle {
    if (pending != null && pendingAt == Caret(index, offset, end)) return pending!!
    val line = all[index]
    val chars = charStyles(line)
    if (chars.isEmpty()) return InlineStyle.Plain
    if (end > offset) return chars[offset]
    val style = if (offset == 0) chars[0] else chars[offset - 1]
    val inside = offset in 1 until chars.size && chars[offset].link == style.link
    return if (style.link != null && !inside) style.copy(link = null, title = null) else style
  }

  private fun charStyles(line: EditorLine): List<InlineStyle> {
    val styles = ArrayList<InlineStyle>(line.text.length)
    for (segment in line.segments) repeat(segment.text.length) { styles.add(segment.style) }
    return styles
  }

  private fun replaceSegments(segments: List<Segment>, start: Int, end: Int, text: String, style: InlineStyle): List<Segment> {
    val out = ArrayList<Segment>()
    var at = 0
    var placed = false
    for (segment in segments) {
      val from = at
      val to = at + segment.text.length
      if (to <= start) {
        out.add(segment)
      } else {
        if (from < start) out.add(Segment(segment.text.substring(0, start - from), segment.style))
        if (!placed && to >= start) {
          if (text.isNotEmpty()) out.add(Segment(text, style))
          placed = true
        }
        if (to > end) out.add(Segment(segment.text.substring(maxOf(0, end - from)), segment.style))
      }
      at = to
    }
    if (!placed && text.isNotEmpty()) out.add(Segment(text, style))
    return MarkdownInlines.merge(out)
  }

  private fun slice(segments: List<Segment>, start: Int, end: Int): List<Segment> {
    val out = ArrayList<Segment>()
    var at = 0
    for (segment in segments) {
      val from = maxOf(start, at)
      val to = minOf(end, at + segment.text.length)
      if (from < to) out.add(Segment(segment.text.substring(from - at, to - at), segment.style))
      at += segment.text.length
    }
    return out
  }

  private fun restyle(segments: List<Segment>, start: Int, end: Int, change: (InlineStyle) -> InlineStyle): List<Segment> {
    val length = segments.sumOf { it.text.length }
    return MarkdownInlines.merge(
      slice(segments, 0, start) + slice(segments, start, end).map { it.copy(style = change(it.style)) } + slice(segments, end, length)
    )
  }

  // Typing

  /**
   * Text typed, pasted or deleted on a line: [start] to [end] replaced with [inserted]. A new line in it is Enter,
   * and a space or closing mark typed after Markdown formats it, as on the PC.
   */
  fun replace(index: Int, start: Int, end: Int, inserted: String) {
    if (index !in all.indices) return
    val line = all[index]
    val from = start.coerceIn(0, line.text.length)
    val to = end.coerceIn(from, line.text.length)
    val text = asTyped(index, from, to, inserted.replace("\r\n", "\n").replace('\r', '\n'))
    when {
      raw -> typeRaw(index, from, to, text)
      line.info.kind == LineKind.Code -> typeCode(index, from, to, text)
      !line.info.kind.isTextLike -> return
      text == "\n" -> {
        caret = Caret(index, from, to)
        enter()
      }
      text.contains('\n') -> paste(index, from, to, text)
      else -> type(index, from, to, text)
    }
  }

  /**
   * The iPhone keyboard's curly quotes and long dash put back as typed where they'd spoil the note: in Show Markdown,
   * in code, and for hyphens on a line of their own, which are a rule in the making.
   */
  private fun asTyped(index: Int, start: Int, end: Int, text: String): String {
    val line = all[index]
    val replaced = line.text.substring(start, end)
    if (SmartPunctuation.asTyped(replaced, text) == text) return text
    val verbatim = raw || line.info.kind == LineKind.Code || line.info.kind.isTextLike && styleAt(index, start, end).code
    val rule = SmartPunctuation.isDashes(replaced, text) && line.text.substring(0, start).isBlank() && line.text.substring(end).isBlank()
    return if (verbatim || rule) SmartPunctuation.asTyped(replaced, text) else text
  }

  /** Typing in Show Markdown: plain text, and a new line splits the line. */
  private fun typeRaw(index: Int, start: Int, end: Int, text: String) {
    val line = all[index]
    if (!text.contains('\n')) {
      val typed = line.text.substring(0, start) + text + line.text.substring(end)
      replaceLine(index, line.with(segments = listOf(Segment(typed))), Caret(index, start + text.length))
      return
    }
    edit {
      val parts = text.split('\n')
      val after = line.text.substring(end)
      var at = index
      all[at] = line.with(info = line.info.copy(ending = null), segments = listOf(Segment(line.text.substring(0, start) + parts[0])))
      for (k in 1 until parts.size) {
        val last = k == parts.size - 1
        at++
        val info = LineInfo(kind = LineKind.Text, verbatim = true, ending = if (last) line.info.ending else null)
        all.add(at, newLine(info, listOf(Segment(parts[k] + if (last) after else ""))))
      }
      caret = Caret(at, parts.last().length)
    }
  }

  private fun typeCode(index: Int, start: Int, end: Int, text: String) {
    val line = all[index]
    if (text == "\n" && start == end && start == line.code.length && line.code.endsWith("\n")) {
      // Enter on an empty last line of code leaves the code block.
      edit {
        all[index] = line.with(code = line.code.dropLast(1))
        all.add(index + 1, newLine(LineInfo.of(LineKind.Text)))
        caret = Caret(index + 1, 0)
      }
      return
    }
    val code = line.code.substring(0, start) + text + line.code.substring(end)
    replaceLine(index, line.with(code = code), Caret(index, start + text.length))
  }

  private fun type(index: Int, start: Int, end: Int, text: String) {
    val line = all[index]
    val style = styleAt(index, start, end)
    val typed = line.with(segments = replaceSegments(line.segments, start, end, text, style))
    replaceLine(index, typed, Caret(index, start + text.length))
    pending = null
    pendingAt = null
    if (text.length != 1 || start != end) return
    val before = typed.text.substring(0, start)
    if (text == " ") {
      val apply = blockTrigger(line.info, before) ?: return
      // A typed "# ", "- ", "1. ", "> " or "[] " starts a heading, list or quote. Undo puts the marks back.
      edit {
        all[index] = convert(typed.with(segments = replaceSegments(typed.segments, 0, start + 1, "", InlineStyle.Plain)), apply)
        caret = Caret(index, 0)
      }
      burstOpen = false
      return
    }
    if (text[0] in "*`~_" && !style.code) {
      val found = inlineTrigger(before + text) ?: return
      val (at, open, content, close, mark) = found
      val stop = at + open + content + close
      edit {
        var segments = replaceSegments(typed.segments, stop - close, stop, "", InlineStyle.Plain)
        segments = replaceSegments(segments, at, at + open, "", InlineStyle.Plain)
        segments = restyle(segments, at, at + content) { set(it, mark, true) }
        all[index] = typed.with(segments = segments)
        caret = Caret(index, at + content)
      }
      burstOpen = false
      // What's typed next is plain again.
      pending = set(styleAt(index, at + content), mark, false)
      pendingAt = caret
    }
  }

  private fun paste(index: Int, start: Int, end: Int, text: String) {
    edit {
      val parts = text.split('\n')
      val line = all[index]
      if (start == 0 && end < line.text.length) {
        pasteAbove(index, end, parts)
        return@edit
      }
      val style = styleAt(index, start, end)
      all[index] = line.with(segments = replaceSegments(line.segments, start, end, parts[0], style))
      caret = Caret(index, start + parts[0].length)
      for (part in parts.drop(1)) {
        val kind = all[caret.line].info.kind
        if (part.isBlank() && (kind == LineKind.Item || kind == LineKind.Quote || kind == LineKind.More)) continue
        split(caret.line, caret.start, shift = false)
        val at = all[caret.line]
        all[caret.line] = at.with(segments = replaceSegments(at.segments, 0, 0, part, InlineStyle.Plain))
        caret = Caret(caret.line, part.length)
      }
    }
  }

  /**
   * Lines pasted at the start of a line that has text after them: the line is the part after, tick and all, so a
   * finished task stays finished. The pasted lines go above it, the first on a new line of the kind Enter there makes
   * ([LineInfo.before]), and the last joins the line's text. [selected] is how much of the line's start is pasted over.
   */
  private fun pasteAbove(index: Int, selected: Int, parts: List<String>) {
    val line = all[index]
    val kind = line.info.kind
    val skipsBlank = kind == LineKind.Item || kind == LineKind.Quote || kind == LineKind.More
    val above = parts.dropLast(1).filter { !skipsBlank || it.isNotBlank() }
    val joins = parts.last()
    var at = index
    var info = line.info.before()
    for (part in above) {
      all.add(at, newLine(info, if (part.isEmpty()) emptyList() else listOf(Segment(part))))
      info = if (info.kind == LineKind.Item) info.next() else info
      at++
    }
    if (selected > 0 || joins.isNotEmpty()) all[at] = line.with(segments = replaceSegments(line.segments, 0, selected, joins, InlineStyle.Plain))
    caret = Caret(at, joins.length)
  }

  // Enter, Backspace and Delete

  /**
   * Enter continues a list, checklist, or quote, and on an empty item ends it (or steps out one level). After a
   * heading the next line is normal text. In a code block it's a new line of code.
   */
  fun enter(shift: Boolean = false) {
    val index = caret.line
    val line = all.getOrNull(index) ?: return
    val info = line.info
    if (raw) {
      typeRaw(index, caret.start, caret.end, "\n")
      return
    }
    if (info.kind == LineKind.Code) {
      typeCode(index, caret.start, caret.end, "\n")
      return
    }
    edit {
      if (!caret.collapsed && info.kind.isTextLike) {
        all[index] = line.with(segments = replaceSegments(line.segments, caret.start, caret.end, "", InlineStyle.Plain))
        caret = Caret(index, caret.start)
      }
      val current = all[index]
      when {
        !info.kind.isTextLike -> {
          // A table or other kept block: a new line goes under it.
          all.add(index + 1, newLine(LineInfo.of(LineKind.Text)))
          caret = Caret(index + 1, 0)
        }
        !shift && current.text.isEmpty() && (info.kind == LineKind.Item || info.kind == LineKind.Quote || info.kind == LineKind.More) -> {
          all[index] =
            if (info.kind == LineKind.Item && info.level > 0) convert(current) { it.copy(level = it.level - 1) }
            else convert(current) { it.copy(kind = LineKind.Text, level = 0) }
        }
        else -> split(index, caret.start, shift)
      }
    }
    pending = null
  }

  /** Splits a line at [offset], the second half being the kind Enter makes. The caret goes to its start. */
  private fun split(index: Int, offset: Int, shift: Boolean) {
    val line = all[index]
    val info = line.info
    val length = line.text.length
    val next =
      when {
        info.kind == LineKind.Item && shift -> LineInfo.of(LineKind.More, info.level)
        info.kind == LineKind.Item -> info.next()
        info.kind == LineKind.More -> LineInfo.of(LineKind.More, info.level)
        info.kind == LineKind.Heading && offset >= length -> LineInfo.of(LineKind.Text)
        info.kind == LineKind.Heading -> LineInfo.of(LineKind.Heading, info.level)
        info.kind == LineKind.Quote -> LineInfo.of(LineKind.Quote)
        else -> LineInfo.of(LineKind.Text)
      }
    if (offset == 0 && length > 0 && !(shift && info.kind == LineKind.Item)) {
      // At the start of a line, the new line is the empty one above, and the text keeps its own record: a task's tick
      // stays with it, and it's written as it was. Above a heading it's a normal line, as in a word processor.
      all.add(index, newLine(info.before()))
      caret = Caret(index + 1, 0)
      return
    }
    if (offset < length) all[index] = line.with(segments = slice(line.segments, 0, offset))
    all.add(index + 1, newLine(next, slice(line.segments, offset, length)))
    caret = Caret(index + 1, 0)
  }

  /** Backspace at the start of a line: takes a bullet or quote off first, else joins the line to the one above. */
  fun backspaceAtStart(index: Int) {
    val line = all.getOrNull(index) ?: return
    val info = line.info
    caret = Caret(index, 0)
    pending = null
    when {
      raw -> if (index > 0) join(index)
      info.kind == LineKind.Item ->
        edit { all[index] = convert(line) { it.copy(kind = if (it.level > 0) LineKind.More else LineKind.Text, level = maxOf(0, it.level - 1)) } }
      info.kind == LineKind.Quote -> edit { all[index] = convert(line) { it.copy(kind = LineKind.Text) } }
      info.kind == LineKind.More && index > 0 && all[index - 1].info.kind.let { it == LineKind.Item || it == LineKind.More } -> join(index)
      index == 0 -> if (info.kind == LineKind.Heading) edit { all[index] = convert(line) { it.copy(kind = LineKind.Text, level = 0) } }
      else -> {
        val previous = all[index - 1]
        when {
          previous.info.kind == LineKind.Rule -> edit {
            all.removeAt(index - 1)
            caret = Caret(index - 1, 0)
          }
          previous.info.kind == LineKind.Raw ->
            // Kept blocks aren't taken by Backspace. An empty line after one goes, though.
            if (line.text.isEmpty() && info.kind.isTextLike && index + 1 < all.size) edit {
              all.removeAt(index)
              caret = Caret(index, 0)
            }
          info.kind != LineKind.Text && previous.info.kind == LineKind.Text && previous.text.isEmpty() -> edit {
            // An empty line above goes without taking this line's heading or code with it.
            all.removeAt(index - 1)
            caret = Caret(index - 1, 0)
          }
          info.kind == LineKind.Code -> if (line.code.isEmpty()) edit { all[index] = newLine(LineInfo.of(LineKind.Text)) }
          previous.info.kind == LineKind.Code -> if (line.text.isEmpty()) edit {
            all.removeAt(index)
            caret = Caret(index - 1, previous.code.length)
          }
          else -> join(index)
        }
      }
    }
  }

  /** Joins line [index] onto the end of the line above, which keeps its kind. */
  private fun join(index: Int) {
    val line = all[index]
    val previous = all[index - 1]
    edit {
      all[index - 1] =
        if (raw) previous.with(info = previous.info.copy(ending = line.info.ending), segments = listOf(Segment(previous.text + line.text)))
        else previous.with(segments = previous.segments + line.segments)
      all.removeAt(index)
      caret = Caret(index - 1, previous.text.length)
    }
  }

  /** Delete at the end of a line: takes a rule below, or joins the next line on. A table below is kept. */
  fun deleteAtEnd(index: Int) {
    val line = all.getOrNull(index) ?: return
    val next = all.getOrNull(index + 1) ?: return
    if (!line.info.kind.isTextLike) return
    caret = Caret(index, line.text.length)
    when {
      next.info.kind == LineKind.Rule -> edit { all.removeAt(index + 1) }
      next.info.kind.isTextLike -> join(index + 1)
    }
  }

  // Changing what a line is

  private inline fun convert(line: EditorLine, change: (LineInfo) -> LineInfo): EditorLine {
    var info = change(line.info)
    if (info.kind != LineKind.Item) info = info.copy(checked = false)
    return line.with(info = info)
  }

  private fun textLine(): Int? = caret.line.takeIf { !raw && it in all.indices && all[it].info.kind.isTextLike }

  /** Headings 1 to 3, or 0 for normal text. Normal text leaves list items and quotes as they are. */
  fun setHeading(level: Int) {
    val index = textLine() ?: return
    val info = all[index].info
    if (level == 0 && info.kind != LineKind.Heading || level > 0 && info.kind == LineKind.Heading && info.level == level) return
    edit { all[index] = convert(all[index]) { it.copy(kind = if (level == 0) LineKind.Text else LineKind.Heading, level = level.coerceIn(0, 6)) } }
  }

  fun toggleList(type: ItemType) {
    val index = textLine() ?: return
    val info = all[index].info
    val off = info.kind == LineKind.Item && info.type == type
    edit {
      all[index] =
        convert(all[index]) { line ->
          when {
            off -> line.copy(kind = LineKind.Text, level = 0)
            else -> {
              var made = if (line.kind != LineKind.Item && line.kind != LineKind.More) line.copy(level = 0) else line
              made = made.copy(kind = LineKind.Item)
              if (made.type != type) made = made.copy(checked = false, number = 1)
              made.copy(type = type)
            }
          }
        }
    }
  }

  fun toggleQuote() {
    val index = textLine() ?: return
    val off = all[index].info.kind == LineKind.Quote
    edit { all[index] = convert(all[index]) { it.copy(kind = if (off) LineKind.Text else LineKind.Quote, level = 0) } }
  }

  /** Nests a list item one level deeper, under the item above, or steps it out, and off the list from the top. */
  fun indent(change: Int) {
    val index = caret.line.takeIf { it in all.indices } ?: return
    val info = all[index].info
    if (info.kind != LineKind.Item && info.kind != LineKind.More) return
    if (change > 0) {
      val above = previousItem(index) ?: return
      if (info.level > above.level) return
      edit { all[index] = convert(all[index]) { it.copy(level = it.level + 1) } }
    } else if (info.level > 0) {
      edit { all[index] = convert(all[index]) { it.copy(level = it.level - 1) } }
    } else if (info.kind == LineKind.Item) {
      edit { all[index] = convert(all[index]) { it.copy(kind = LineKind.Text) } }
    }
  }

  private fun previousItem(index: Int): LineInfo? {
    for (i in index - 1 downTo 0) {
      val info = all[i].info
      if (info.kind == LineKind.Item) return info
      if (info.kind != LineKind.More) return null
    }
    return null
  }

  /** Ticks a checklist box, or takes the tick off. */
  fun toggleCheck(index: Int) {
    val line = all.getOrNull(index) ?: return
    if (line.info.kind != LineKind.Item || line.info.type != ItemType.Task) return
    val keep = caret
    edit {
      all[index] = line.with(info = line.info.copy(checked = !line.info.checked))
      caret = keep
    }
  }

  // Bold, italic, and the rest

  private fun has(style: InlineStyle, mark: InlineMark) =
    when (mark) {
      InlineMark.Bold -> style.bold
      InlineMark.Italic -> style.italic
      InlineMark.Underline -> style.underline
      InlineMark.Strike -> style.strike
      InlineMark.Code -> style.code
    }

  private fun set(style: InlineStyle, mark: InlineMark, on: Boolean) =
    when (mark) {
      InlineMark.Bold -> style.copy(bold = on)
      InlineMark.Italic -> style.copy(italic = on)
      InlineMark.Underline -> style.copy(underline = on)
      InlineMark.Strike -> style.copy(strike = on)
      InlineMark.Code -> style.copy(code = on)
    }

  /**
   * Bold, italic, underline, strikethrough, or code on the selection: on for all of it unless all of it already has
   * it. With nothing selected, it applies to what's typed next.
   */
  fun toggleInline(mark: InlineMark) {
    val index = textLine() ?: return
    val line = all[index]
    if (caret.collapsed) {
      val current = styleAt(index, caret.start)
      pending = set(current, mark, !has(current, mark))
      pendingAt = caret
      return
    }
    val styles = charStyles(line).subList(caret.start, caret.end)
    val on = !styles.all { has(it, mark) }
    edit { all[index] = line.with(segments = restyle(line.segments, caret.start, caret.end) { set(it, mark, on) }) }
  }

  /** Takes bold, italic, underline, strikethrough and code off the selection, keeping links. With none, for what's typed next. */
  fun clearFormatting() {
    val index = textLine() ?: return
    val line = all[index]
    fun plain(style: InlineStyle) = InlineStyle(link = style.link, title = style.title)
    if (caret.collapsed) {
      pending = plain(styleAt(index, caret.start))
      pendingAt = caret
      return
    }
    edit { all[index] = line.with(segments = restyle(line.segments, caret.start, caret.end, ::plain)) }
  }

  // Links

  /** Where the link at the caret runs, touching it at either end, or null. */
  private fun linkRange(line: EditorLine, at: Int): IntRange? {
    val chars = charStyles(line)
    val probe =
      when {
        at > 0 && chars.getOrNull(at - 1)?.link != null -> at - 1
        chars.getOrNull(at)?.link != null -> at
        else -> return null
      }
    val link = chars[probe].link
    var start = probe
    while (start > 0 && chars[start - 1].link == link) start--
    var end = probe
    while (end + 1 < chars.size && chars[end + 1].link == link) end++
    return start..end
  }

  /** The address of the link at the caret, or "" when there's none. */
  fun linkAtCaret(): String {
    val line = all.getOrNull(caret.line) ?: return ""
    if (!line.info.kind.isTextLike) return ""
    val range = linkRange(line, caret.start) ?: return ""
    return charStyles(line)[range.first].link ?: ""
  }

  /**
   * Adds a link to the selection, or changes or removes (with "") the one at the caret. With nothing selected the
   * address goes in as its own link. Only web and mail addresses become links.
   */
  fun setLink(typed: String) {
    val index = textLine() ?: return
    val line = all[index]
    val url = webAddress(typed)
    if (url.isNotEmpty() && !isSafeLink(url)) return
    val existing = if (caret.collapsed) linkRange(line, caret.start) else null
    if (existing != null) {
      edit {
        all[index] =
          line.with(segments = restyle(line.segments, existing.first, existing.last + 1) { it.copy(link = url.ifEmpty { null }, title = null) })
      }
      return
    }
    if (url.isEmpty()) return
    edit {
      if (caret.collapsed) {
        all[index] = line.with(segments = replaceSegments(line.segments, caret.start, caret.start, url, InlineStyle(link = url)))
        caret = Caret(index, caret.start + url.length)
      } else {
        all[index] = line.with(segments = restyle(line.segments, caret.start, caret.end) { it.copy(link = url, title = null) })
        caret = Caret(index, caret.end)
      }
    }
  }

  // What the toolbar shows

  fun format(): NoteFormat {
    val line = all.getOrNull(caret.line) ?: return NoteFormat(editable = false)
    val info = line.info
    if (!info.kind.isTextLike) return NoteFormat(editable = false, code = info.kind == LineKind.Code)
    val style = if (caret.collapsed) styleAt(caret.line, caret.start) else charStyles(line).getOrElse(caret.start) { InlineStyle.Plain }
    return NoteFormat(
      bold = style.bold,
      italic = style.italic,
      underline = style.underline,
      strike = style.strike,
      code = style.code,
      link = linkRange(line, caret.start) != null,
      heading = if (info.kind == LineKind.Heading) info.level else 0,
      list = if (info.kind == LineKind.Item) info.type else null,
      quote = info.kind == LineKind.Quote,
    )
  }

  // Undo

  fun undo() {
    val step = undoSteps.removeLastOrNull() ?: return
    swap(step.start, step.after.size, step.before)
    caret = step.caretBefore
    redoSteps.add(step)
    burstOpen = false
    pending = null
  }

  fun redo() {
    val step = redoSteps.removeLastOrNull() ?: return
    swap(step.start, step.before.size, step.after)
    caret = step.caretAfter
    undoSteps.add(step)
    burstOpen = false
    pending = null
  }

  private fun swap(start: Int, count: Int, lines: List<EditorLine>) {
    repeat(count) { all.removeAt(start) }
    all.addAll(start, lines)
    numbers = null
    for (listener in listeners) listener(LineChange(start, count, lines))
  }

  /** A line at the end to type on, for a tap under the last line when it isn't one that can be typed in. */
  fun lineAtEnd(): Int {
    val last = all.lastIndex
    if (all[last].info.kind.isTextLike) return last
    edit {
      all.add(newLine(LineInfo.of(LineKind.Text)))
      caret = Caret(all.lastIndex, 0)
    }
    return all.lastIndex
  }

  companion object {
    private fun blockTrigger(info: LineInfo, before: String): ((LineInfo) -> LineInfo)? {
      if (info.kind == LineKind.Item && info.type == ItemType.Bullet && (before == "[]" || before == "[ ]")) return { it.copy(type = ItemType.Task) }
      if (info.kind != LineKind.Text) return null
      return when (before) {
        "#", "##", "###" -> { line -> line.copy(kind = LineKind.Heading, level = before.length) }
        "-", "*", "+" -> { line -> line.copy(kind = LineKind.Item, type = ItemType.Bullet, level = 0) }
        "1.", "1)" -> { line -> line.copy(kind = LineKind.Item, type = ItemType.Number, delimiter = before[1], number = 1, level = 0) }
        "[]", "[ ]" -> { line -> line.copy(kind = LineKind.Item, type = ItemType.Task, level = 0) }
        ">" -> { line -> line.copy(kind = LineKind.Quote) }
        else -> null
      }
    }

    internal data class Trigger(val start: Int, val open: Int, val content: Int, val close: Int, val mark: InlineMark)

    private fun isWord(c: Char): Boolean =
      c == '_' ||
        c.isLetter() ||
        c.category.let { it == CharCategory.DECIMAL_DIGIT_NUMBER || it == CharCategory.LETTER_NUMBER || it == CharCategory.OTHER_NUMBER }

    /**
     * The pair of marks that the last typed character closes: "**bold**", "~~struck~~", "*italic*", "_italic_" or
     * "`code`" at the end of [text], with words between that don't start or end on a space. A mark after a backslash,
     * or a single one inside a word ("snake_case_"), isn't one. It reads back from the end by hand: as patterns with a
     * look behind, each typed mark cost the iPhone the line's length squared and stalled typing on a long paragraph.
     */
    internal fun inlineTrigger(text: String): Trigger? =
      closedPair(text, '*', 2, InlineMark.Bold, inWord = true)
        ?: closedPair(text, '~', 2, InlineMark.Strike, inWord = true)
        ?: closedPair(text, '*', 1, InlineMark.Italic, inWord = false)
        ?: closedPair(text, '_', 1, InlineMark.Italic, inWord = false)
        ?: closedPair(text, '`', 1, InlineMark.Code, inWord = true)

    private fun closedPair(text: String, mark: Char, marks: Int, style: InlineMark, inWord: Boolean): Trigger? {
      val end = text.length - marks
      if (end < marks + 1) return null
      for (i in end until text.length) if (text[i] != mark) return null
      // The words between hold no mark of their own, so they start just after the last one before the closing marks.
      val last = text.lastIndexOf(mark, end - 1)
      val start = last - marks + 1
      if (start < 0 || last + 1 == end) return null
      for (i in start..last) if (text[i] != mark) return null
      if (style != InlineMark.Code && (text[last + 1].isWhitespace() || text[end - 1].isWhitespace())) return null
      if (start > 0) {
        val before = text[start - 1]
        if (before == mark || before == '\\' || !inWord && isWord(before)) return null
      }
      return Trigger(start, marks, end - last - 1, marks, style)
    }

    /** Only web and mail addresses become links, so a note can never hold one that runs something. */
    fun isSafeLink(url: String): Boolean {
      val scheme = UriSyntax.absoluteScheme(url.trim())?.lowercase() ?: return false
      return scheme == "http" || scheme == "https" || scheme == "mailto"
    }

    private val scheme = Regex("^[A-Za-z][A-Za-z0-9+.-]+:")

    /** A typed address gets https:// when it has no scheme, or mailto: when it's an email address. */
    fun webAddress(typed: String): String {
      val text = typed.trim()
      if (text.isEmpty() || scheme.containsMatchIn(text) && UriSyntax.absoluteScheme(text) != null) return text
      return if (text.contains('@') && !text.contains('/')) "mailto:$text" else "https://$text"
    }
  }
}
