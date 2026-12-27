package io.github.dl4p1n.waypoint.core.notes

/**
 * Markdown in and out for the formatted note editor, line by line, ported from the PC's MarkdownLines.cs. Each line
 * of the note is one line in the editor. Writing back makes conventional Markdown, anything the editor can't format
 * is kept as raw text, and a line nobody changed writes back exactly the Markdown it was read from, so a note can
 * sync with the PC byte for byte.
 */
object MarkdownLines {
  /** A note read for the editor: its lines, and the line ending new lines get ("\n", or "\r\n" for a PC note). */
  class Loaded(val blocks: List<ParsedBlock>, val newline: String)

  internal val spaces = Regex("^[ \t]*")
  private val headingPrefix = Regex("^ {0,3}#{1,6}(?=[ \t]|$)[ \t]*")
  internal val itemPrefix = Regex("^[ \t]*(?:[-*+]|\\d{1,9}[.)])(?:[ \t]+|$)")
  private val taskPrefix = Regex("^[ \t]*[-*+][ \t]+\\[[ xX]](?:[ \t]+|$)")
  private val quotePrefix = Regex("^[ \t]{0,3}>[ \t]?")
  private val closingHashes = Regex("(?:^|[ \t]+)#+[ \t]*$")
  private val taskBox = Regex("^\\[([ xX])](?:[ \t]|$)")
  private val looksLikeBlock = Regex("^(?:#{1,6}(?:[ \t]|$)|[-+*](?:[ \t]|$)|>|```|~~~)")
  private val orderedStart = Regex("^(\\d{1,9})[.)](?:[ \t]|$)")
  private val taskStart = Regex("^\\[[ xX]](?:[ \t]|$)")
  private val entity = Regex("&(?:#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{0,31});")
  private val bareLink = Regex("^(?:https?://|www\\.)[^\\s<>\\[\\]()`*_~]*[^\\s<>\\[\\]()`*_~.,:;!?'\"]$")

  /**
   * Whether a line is nothing but one of [marks] repeated at least [least] times, with spaces or tabs between: a rule,
   * or the line under a heading. It may start up to [indent] spaces in, or any spaces and tabs when that's -1. It's
   * counted by hand: as a pattern, a line of a thousand marks ran the iPhone out of stack.
   */
  internal fun oneMarkLine(text: String, marks: String, least: Int, indent: Int): Boolean {
    var at = 0
    if (indent >= 0) {
      while (at < text.length && text[at] == ' ') at++
      if (at > indent) return false
    }
    var mark = ' '
    var count = 0
    for (i in at until text.length) {
      val c = text[i]
      if (c == ' ' || c == '\t') {
        if (count == 0 && indent >= 0) return false
        continue
      }
      if (count == 0) {
        if (c !in marks) return false
        mark = c
      } else if (c != mark) {
        return false
      }
      count++
    }
    return count >= least
  }

  // Reading

  fun parse(text: String): Loaded {
    val pieces = text.split('\n')
    val lines = Array(pieces.size) { i -> if (i < pieces.size - 1 && pieces[i].endsWith('\r')) pieces[i].dropLast(1) else pieces[i] }
    val endings = Array(pieces.size) { i -> if (i == pieces.size - 1) "" else if (pieces[i].endsWith('\r')) "\r\n" else "\n" }
    val newline = if (endings.firstOrNull { it.isNotEmpty() } == "\r\n") "\r\n" else "\n"
    val result = MarkdownBlocks.parse(lines.asList())
    val mapper = Mapper(lines, endings, result.references)
    for (block in result.blocks) mapper.top(block)
    return Loaded(mapper.build(), newline)
  }

  private class Mapper(val lines: Array<String>, val endings: Array<String>, val references: Set<String>) {
    private val at = arrayOfNulls<ParsedBlock>(lines.size)
    private val span = IntArray(lines.size)

    private fun put(line: Int, parsed: ParsedBlock, count: Int = 1) {
      at[line] = parsed
      span[line] = count
      for (i in line + 1 until minOf(lines.size, line + count)) {
        at[i] = null
        span[i] = -1
      }
    }

    private fun source(first: Int, last: Int): String =
      buildString {
        for (i in first..last) {
          append(lines[i])
          if (i < last) append(endings[i])
        }
      }

    private fun rawLines(first: Int, last: Int) {
      val source = source(first, last)
      put(first, ParsedBlock(LineInfo(kind = LineKind.Raw, source = source), emptyList(), source), last - first + 1)
    }

    fun top(node: MarkdownBlocks.Node) {
      when (node) {
        is MarkdownBlocks.Heading ->
          paragraph(node.line, node.line, { LineInfo(kind = LineKind.Heading, level = node.level) }, { headingPrefix }, heading = true)
        is MarkdownBlocks.Paragraph -> paragraph(node.first, node.last, { LineInfo.of(LineKind.Text) }, { spaces })
        is MarkdownBlocks.ListBlock -> list(node, 0)
        is MarkdownBlocks.Quote -> quote(node)
        is MarkdownBlocks.Fenced -> code(node)
        is MarkdownBlocks.Rule -> put(node.line, ParsedBlock(LineInfo(kind = LineKind.Rule, source = lines[node.line]), emptyList()))
        is MarkdownBlocks.Raw -> rawLines(node.first, node.last)
      }
    }

    private fun raw(node: MarkdownBlocks.Node) {
      when (node) {
        is MarkdownBlocks.Paragraph -> rawLines(node.first, node.last)
        is MarkdownBlocks.Heading -> rawLines(node.line, node.line)
        is MarkdownBlocks.Fenced -> rawLines(node.first, node.last)
        is MarkdownBlocks.Rule -> rawLines(node.line, node.line)
        is MarkdownBlocks.Raw -> rawLines(node.first, node.last)
        is MarkdownBlocks.Quote -> rawLines(node.first, node.last)
        is MarkdownBlocks.ListBlock -> rawLines(node.items.first().line, node.items.last().last)
      }
    }

    private fun code(fenced: MarkdownBlocks.Fenced) {
      val first = fenced.first
      val last = fenced.last
      val closed = fenced.closed && last > first
      val body = if (closed) (first + 1 until last).map { lines[it] } else (first + 1..last).map { lines[it] }
      val info =
        LineInfo(
          kind = LineKind.Code,
          fence = lines[first],
          closeFence = if (closed) lines[last] else null,
          source = source(first, last),
        )
      put(first, ParsedBlock(info, emptyList(), body.joinToString("\n")), last - first + 1)
    }

    private fun quote(quote: MarkdownBlocks.Quote) {
      if (!quote.children.all { it is MarkdownBlocks.Paragraph }) {
        rawLines(quote.first, quote.last)
        return
      }
      // Lines between its paragraphs are empty quote lines, ">" on their own.
      for (i in quote.first..quote.last) {
        val start = quotePrefix.find(lines[i])?.value?.length ?: 0
        put(i, line(LineInfo(kind = LineKind.Quote), lines[i], start, listOf(Segment(lines[i].substring(start))), verbatim = false))
      }
      for (child in quote.children) {
        val paragraph = child as MarkdownBlocks.Paragraph
        paragraph(paragraph.first, paragraph.last, { LineInfo.of(LineKind.Quote) }, { quotePrefix })
      }
    }

    private fun list(list: MarkdownBlocks.ListBlock, level: Int) {
      for (item in list.items) {
        var info =
          LineInfo(
            kind = LineKind.Item,
            level = level,
            type = if (list.ordered) ItemType.Number else ItemType.Bullet,
            bullet = if (list.ordered) "-" else list.bullet.toString(),
            delimiter = if (list.ordered) list.delimiter else '.',
            number = if (list.ordered) maxOf(0, item.number) else 1,
          )
        val line = item.line
        info.indent = spaces.find(lines[line])!!.value
        info.indentLevel = level
        if (item.children.isEmpty()) {
          val marker = itemPrefix.find(lines[line])
          put(line, line(info, lines[line], marker?.value?.length ?: lines[line].length, emptyList(), verbatim = false))
          continue
        }
        val first = item.children[0]
        if (first !is MarkdownBlocks.Paragraph || first.first != line || level > 8) {
          rawLines(item.line, item.last)
          continue
        }
        val afterMarker = itemPrefix.find(lines[line])?.value?.length ?: 0
        val box = taskBox.find(lines[line].substring(afterMarker))
        val task = box != null
        if (task) {
          if (list.ordered) {
            rawLines(item.line, item.last)
            continue
          }
          info = info.copy(type = ItemType.Task, checked = box!!.groupValues[1] != " ", number = 1)
        }
        val firstInfo = info
        paragraph(
          first.first,
          first.last,
          { index -> if (index == 0) firstInfo else LineInfo.of(LineKind.More, level) },
          { index -> if (index == 0) (if (task) taskPrefix else itemPrefix) else spaces },
        )
        for (child in item.children.drop(1)) {
          when (child) {
            is MarkdownBlocks.Paragraph -> paragraph(child.first, child.last, { LineInfo.of(LineKind.More, level) }, { spaces })
            is MarkdownBlocks.ListBlock -> list(child, level + 1)
            else -> raw(child)
          }
        }
      }
    }

    /**
     * A paragraph's lines, each its own line. Formatting that runs across a line break can't be split, so those
     * lines keep their Markdown as text.
     */
    private fun paragraph(first: Int, last: Int, info: (Int) -> LineInfo, prefix: (Int) -> Regex, heading: Boolean = false) {
      val count = last - first + 1
      val starts = IntArray(count) { i -> prefix(i).find(lines[first + i])?.value?.length ?: 0 }
      val contents =
        List(count) { i ->
          val content = lines[first + i].substring(starts[i])
          if (heading) content.replace(closingHashes, "") else content
        }
      val hasReturn = contents.any { it.contains('\r') }
      val groups = if (hasReturn) null else MarkdownInlines.parse(contents.joinToString("\n"), references)
      val verbatim = groups == null || groups.size != count
      for (i in 0 until count) {
        val line = lines[first + i]
        val segments =
          if (verbatim) {
            // A lone \r shows as a space.
            listOf(Segment(line.substring(starts[i]).replace('\r', ' ')))
          } else {
            val group = groups!![i].toMutableList()
            if (group.isNotEmpty() && group[0].style == InlineStyle.Plain) group[0] = group[0].copy(text = group[0].text.trimStart())
            group
          }
        put(first + i, line(info(i), line, starts[i], segments, verbatim))
      }
    }

    private fun line(info: LineInfo, line: String, prefixLength: Int, segments: List<Segment>, verbatim: Boolean): ParsedBlock =
      ParsedBlock(
        info.copy(source = line, prefix = line.substring(0, minOf(prefixLength, line.length)), verbatim = verbatim),
        MarkdownInlines.merge(segments),
      )

    fun build(): List<ParsedBlock> {
      val blocks = ArrayList<ParsedBlock>()
      var i = 0
      while (i < lines.size) {
        val parsed = at[i]
        if (span[i] < 0) {
          i++
          continue
        }
        if (parsed != null) {
          val last = i + span[i] - 1
          blocks.add(parsed.copy(info = parsed.info.copy(ending = endings[last])))
          i = last + 1
        } else if (MarkdownBlocks.isBlank(lines[i])) {
          blocks.add(ParsedBlock(LineInfo(kind = LineKind.Text, source = lines[i], prefix = lines[i], ending = endings[i]), emptyList()))
          i++
        } else {
          // Nothing claimed it, so it's kept exactly as it is.
          blocks.add(ParsedBlock(LineInfo(kind = LineKind.Raw, source = lines[i], ending = endings[i]), emptyList(), lines[i]))
          i++
        }
      }

      for (k in blocks.indices) blocks[k] = blocks[k].copy(info = blocks[k].info.copy(loadedShape = blocks[k].info.shape))
      val nested = nest(blocks.map { it.info to it.segments.isEmpty() }, loading = true)
      for (k in blocks.indices) blocks[k] = blocks[k].copy(info = nested[k])

      for (k in 1 until blocks.size) {
        val before = blocks[k - 1]
        val block = blocks[k]
        val joins = if (before.info.kind == LineKind.Raw && !isBlank(block)) block.info.shape else null
        val under = if (block.info.kind == LineKind.Raw && !isBlank(before)) before.info.shape else null
        if (joins != block.info.joinsRaw || under != block.info.rawUnder) {
          blocks[k] = block.copy(info = block.info.copy(joinsRaw = joins, rawUnder = under))
        }
      }

      // A blank line Markdown needs, such as between a list and the paragraph after it, isn't shown. It's written back.
      // One under a table or HTML stays in view.
      for (k in blocks.size - 2 downTo 1) {
        val info = blocks[k].info
        if (info.kind == LineKind.Text && info.source == "" && !isBlank(blocks[k - 1]) && !isBlank(blocks[k + 1]) &&
          blocks[k - 1].info.kind != LineKind.Raw &&
          needsBlank(blocks[k - 1].info, blocks[k + 1].info, blocks[k + 1].info.source ?: "")
        ) {
          blocks[k - 1] = blocks[k - 1].copy(info = blocks[k - 1].info.copy(hiddenBlank = info.ending))
          blocks.removeAt(k)
        }
      }

      val infos = blocks.map { it.info }
      for (k in blocks.indices) {
        val block = blocks[k]
        val fresh = write(block.info, block.segments, block.text) { level -> parentItem(infos, blocks, k, level) }
        blocks[k] = block.copy(info = block.info.copy(fresh = fresh))
      }
      return blocks
    }
  }

  private fun isBlank(block: ParsedBlock): Boolean =
    block.info.kind == LineKind.Text && block.segments.isEmpty() && (block.info.source ?: "").isBlank()

  private fun parentItem(infos: List<LineInfo>, blocks: List<ParsedBlock>, index: Int, level: Int): LineInfo? {
    for (i in index - 1 downTo 0) {
      val info = infos[i]
      if (info.kind == LineKind.Item && info.level == level) return info
      if (info.kind != LineKind.Item && info.kind != LineKind.More && !(info.kind == LineKind.Text && blocks[i].segments.isEmpty())) return null
    }
    return null
  }

  /**
   * The note written again from its formatting alone, as if every line had been edited. Used to check that what the
   * editor writes means the same Markdown as what it read.
   */
  fun rewrite(text: String): String {
    val blocks = parse(text).blocks.map { block ->
      block.copy(
        info =
          block.info.copy(
            source = if (block.info.kind == LineKind.Raw) block.info.source else null,
            prefix = null,
            loadedShape = null,
            indent = null,
            indentLevel = -1,
          )
      )
    }
    val infos = blocks.map { it.info }
    val lines = ArrayList<String>()
    for (i in blocks.indices) {
      val markdown = write(blocks[i].info, blocks[i].segments, blocks[i].text) { level -> parentItem(infos, blocks, i, level) }
      if (i > 0 && lines.last().isNotBlank() && markdown.isNotBlank() &&
        (needsBlank(blocks[i - 1].info, blocks[i].info, markdown) || needsBlankAbove(blocks[i - 1].info, blocks[i].info))
      ) {
        lines.add("")
      }
      lines.add(markdown)
    }
    return lines.joinToString("\n")
  }

  /**
   * True where Markdown needs a blank line that the editor doesn't show: a paragraph right after a list or quote
   * would join it, a --- rule right after text would make it a heading, and a list starting at 2 can't follow text.
   * A line right after a table or HTML would become part of it, unless it was already there when the note was read.
   */
  fun needsBlank(before: LineInfo, after: LineInfo, afterMarkdown: String): Boolean {
    if (before.kind == LineKind.Raw && after.joinsRaw != after.shape) return true
    if (after.kind == LineKind.Text && (before.kind == LineKind.Item || before.kind == LineKind.More || before.kind == LineKind.Quote)) return true
    if (after.kind == LineKind.Rule && before.kind.isTextLike && before.kind != LineKind.Heading && afterMarkdown.trimStart().startsWith('-')) return true
    return before.kind == LineKind.Text && after.kind == LineKind.Item && after.level == 0 &&
      ((after.type == ItemType.Number && after.number != 1) ||
        (itemPrefix.find(afterMarkdown)?.value?.length ?: 0) >= afterMarkdown.trimEnd().length)
  }

  /** True where a line sits right above a table or HTML that wasn't under it when the note was read. */
  fun needsBlankAbove(before: LineInfo, after: LineInfo): Boolean =
    after.kind == LineKind.Raw && before.kind != LineKind.Raw && after.rawUnder != before.shape

  // Writing

  /** The Markdown for one line or block. [parent] finds the item a nested item sits under. */
  fun write(info: LineInfo, segments: List<Segment>, text: String, parent: (Int) -> LineInfo?): String {
    when (info.kind) {
      LineKind.Raw -> return info.source ?: text
      LineKind.Rule -> return info.source ?: "---"
      LineKind.Code -> return writeCode(info, text)
      else -> Unit
    }
    val keepPrefix = info.keepsPrefix
    val moved = info.indent
    val prefix =
      if (keepPrefix) info.prefix!!
      else
        when (info.kind) {
          LineKind.Heading -> "#".repeat(info.level.coerceIn(1, 6)) + " "
          LineKind.Item -> itemIndent(info, parent) + marker(info) + " "
          LineKind.More -> if (moved != null && info.indentLevel == info.level) moved else itemIndent(maxOf(0, info.level), parent)
          LineKind.Quote -> "> "
          else -> ""
        }
    val start =
      when (info.kind) {
        LineKind.Heading -> LineStart.Heading
        LineKind.Item -> LineStart.Item
        else -> LineStart.Text
      }
    val body = writeInlines(segments, info.verbatim, start)
    if (body.isEmpty()) {
      return when {
        info.kind == LineKind.Quote -> if (keepPrefix) prefix else ">"
        info.kind == LineKind.Item && info.type == ItemType.Task -> prefix
        info.kind == LineKind.Text -> if (keepPrefix) prefix else ""
        else -> prefix.trimEnd()
      }
    }
    return prefix + body
  }

  private fun marker(info: LineInfo): String =
    when (info.type) {
      ItemType.Number -> "${info.number}${info.delimiter}"
      ItemType.Task -> "${if (info.bullet == "*" || info.bullet == "+") info.bullet else "-"} [${if (info.checked) "x" else " "}]"
      ItemType.Bullet -> if (info.bullet == "*" || info.bullet == "+") info.bullet else "-"
    }

  private fun markerWidth(info: LineInfo): Int = if (info.type == ItemType.Number) "${info.number}${info.delimiter}".length + 1 else 2

  private fun itemIndent(info: LineInfo, parent: (Int) -> LineInfo?): String {
    val known = info.indent
    if (known != null && info.indentLevel == info.level) return known
    val indent = if (info.level <= 0) "" else itemIndent(info.level - 1, parent)
    info.indent = indent
    info.indentLevel = info.level
    return indent
  }

  /** The column a line under the item at [level] starts at. */
  private fun itemIndent(level: Int, parent: (Int) -> LineInfo?): String {
    val item = parent(level) ?: return " ".repeat((level + 1) * 2)
    val known = item.indent
    val indent = if (known != null && item.indentLevel == item.level) known else " ".repeat(level * 2)
    return indent + " ".repeat(markerWidth(item))
  }

  /**
   * Moves lines of a list that would no longer be under the item they're shown under, once its marker is wider or
   * narrower ("- " is 2 characters, "1. " 3, "10. " 4) or another item is above them. Markdown goes by the column a
   * line starts at. A line that still fits stays as it is, and one that's moved keeps all but the spaces before it.
   * [lines] are a list's lines in order, each with whether it's empty. Gives each line's record back: the very same
   * one where nothing moved, and a new one for a line that did. As on the PC (MarkdownLines.KeepNested).
   */
  fun keepNested(lines: List<Pair<LineInfo, Boolean>>): List<LineInfo> = nest(lines, loading = false)

  /** A list item the next line could be under: how deep it is, and the column its text starts at. */
  private class OpenItem(val level: Int, val text: Int)

  /** With [loading], nothing moves: how each line was loaded is noted instead. */
  private fun nest(lines: List<Pair<LineInfo, Boolean>>, loading: Boolean): List<LineInfo> {
    // The items the next line could be under, outermost first.
    val open = ArrayList<OpenItem>()
    var underText = false
    val out = ArrayList<LineInfo>(lines.size)
    for ((given, empty) in lines) {
      var info = given
      // A blank line doesn't end a list.
      if (info.kind == LineKind.Text && empty) {
        underText = false
        out.add(info)
        continue
      }

      if (info.kind == LineKind.Raw && loading) {
        // Nothing says which item it's in but its column.
        val column = column(info.source ?: "")
        val inside = open.indexOfLast { it.text <= column }
        info = info.copy(level = if (inside < 0) 0 else open[inside].level + 1, inset = if (inside < 0) 0 else column - open[inside].text)
      }

      // How many items deep the line is. Anything that isn't in a list ends it.
      val depth =
        when (info.kind) {
          LineKind.Item, LineKind.Raw -> info.level
          LineKind.More -> info.level + 1
          else -> 0
        }
      if (info.kind != LineKind.Item && depth <= 0) {
        open.clear()
        underText = false
        out.add(info)
        continue
      }

      // Where the text of the item before it in the same list starts. From there on it would be under that one.
      val beside = if (info.kind == LineKind.Item) open.firstOrNull { it.level == depth }?.text else null
      open.removeAll { it.level >= depth }
      val known = info.indent
      var current =
        when {
          info.kind == LineKind.Raw -> leading(info.source ?: "")
          info.keepsPrefix -> leading(info.prefix!!)
          known != null && info.indentLevel == info.level -> known
          else -> null
        }
      if (open.isNotEmpty() || depth <= 0) {
        val least = open.lastOrNull()?.text ?: 0
        val leave = info.loose && info.keepsPrefix && (underText || !info.looseUnderText)
        val kind = info.kind
        val inset = info.inset
        val under = underText
        fun fits(spaces: String?): Boolean {
          if (spaces == null) return false
          val column = column(spaces)
          return when {
            kind == LineKind.Raw && inset > 3 -> column == least + inset
            (kind == LineKind.Item || kind == LineKind.More) && leave -> true
            kind == LineKind.More && under -> column >= least
            else -> column >= least && column <= least + 3 && !(beside != null && column >= beside)
          }
        }

        if (loading) {
          info = info.copy(loadedIndent = current, loose = !fits(current), looseUnderText = underText)
        } else {
          val wanted =
            when {
              fits(info.loadedIndent) -> info.loadedIndent!!
              fits(current) -> current!!
              else -> " ".repeat(least + if (kind == LineKind.Raw) inset else 0)
            }
          if (wanted != current) {
            info = move(info, wanted)
            current = wanted
          }
        }
      }

      if (info.kind == LineKind.Item) {
        open.add(OpenItem(depth, if (info.keepsPrefix) textColumn(info.prefix!!, empty) else column(current ?: "") + markerWidth(info)))
      }
      underText = info.kind != LineKind.Raw && !empty
      out.add(info)
    }
    return out
  }

  /** The line with other spaces before it, and the rest of what it was loaded from as it is. */
  private fun move(info: LineInfo, spaces: String): LineInfo {
    if (info.kind == LineKind.Raw) {
      val by = column(spaces) - column(info.source ?: "")
      val moved =
        (info.source ?: "").split('\n').joinToString("\n") { line ->
          if (line.isBlank()) line else " ".repeat(maxOf(0, column(line) + by)) + line.substring(leading(line).length)
        }
      return info.copy(source = moved, fresh = moved)
    }
    if (!info.keepsPrefix) return info.copy(indent = spaces, indentLevel = info.level)
    fun moved(text: String?): String? = text?.let { spaces + it.substring(leading(it).length) }
    return info.copy(indent = spaces, indentLevel = info.level, prefix = moved(info.prefix), source = moved(info.source), fresh = moved(info.fresh))
  }

  private fun leading(text: String): String = spaces.find(text)?.value ?: ""

  /** The column a line's text starts at, with a tab going on to the next multiple of 4 as in Markdown. */
  private fun column(text: String, from: Int = 0, start: Int = 0): Int {
    var column = start
    var i = from
    while (i < text.length && (text[i] == ' ' || text[i] == '\t')) {
      column = if (text[i] == '\t') column + 4 - column % 4 else column + 1
      i++
    }
    return column
  }

  /** The column an item's text starts at, from the prefix it was loaded with. More than 4 spaces after the marker count as one. */
  private fun textColumn(prefix: String, empty: Boolean): Int {
    val spaces = leading(prefix).length
    var end = spaces
    while (end < prefix.length && prefix[end] != ' ' && prefix[end] != '\t') end++
    val marker = column(prefix) + end - spaces
    val text = column(prefix, end, marker)
    return if (text == marker || text > marker + 4 || empty && prefix.trim().length == end - spaces) marker + 1 else text
  }

  private fun writeCode(info: LineInfo, text: String): String {
    var fence = info.fence ?: "```"
    val marks = fence.trimStart()
    val fenceChar = if (marks.isNotEmpty() && marks[0] == '~') '~' else '`'
    val count = marks.takeWhile { it == fenceChar }.length
    val longest = text.split('\n').maxOfOrNull { line -> line.trimStart().takeWhile { it == fenceChar }.length } ?: 0
    if (longest >= count) {
      val longer = fenceChar.toString().repeat(longest + 1)
      fence = longer + marks.substring(count)
      return "$fence\n$text\n$longer"
    }
    val close = info.closeFence ?: fenceChar.toString().repeat(maxOf(3, count))
    return "$fence\n$text\n$close"
  }

  enum class LineStart {
    None,
    Text,
    Item,
    Heading,
  }

  private enum class Mark {
    Link,
    Bold,
    Italic,
    Underline,
    Strike,
  }

  private data class OpenMark(val mark: Mark, val link: String? = null, val title: String? = null)

  /**
   * Formatted text as Markdown: ** bold, * italic, <u> underline, ~~ strikethrough, ` code, and [links](url). Marks
   * nest like tags, spaces stay outside them, and plain text is escaped only where it would otherwise mean something.
   */
  fun writeInlines(input: List<Segment>, verbatim: Boolean, lineStart: LineStart): String {
    val segments = peel(MarkdownInlines.merge(input)).toMutableList()
    if (lineStart != LineStart.None && segments.isNotEmpty() && !segments[0].style.code) {
      segments[0] = segments[0].copy(text = segments[0].text.trimStart())
    }
    if (!verbatim && segments.isNotEmpty() && !segments.last().style.code) {
      segments[segments.size - 1] = segments.last().copy(text = segments.last().text.trimEnd())
    }
    segments.removeAll { it.text.isEmpty() }
    val plain = segments.joinToString("") { it.text }
    val output = StringBuilder()
    val open = ArrayList<OpenMark>()
    var at = 0
    for (index in segments.indices) {
      val segment = segments[index]
      val style = segment.style
      val wanted = wanted(style)

      // Keep the longest run of open marks that's still wanted, in order, and close the rest.
      var keep = 0
      while (keep < open.size && wanted.contains(open[keep])) keep++
      for (i in open.size - 1 downTo keep) {
        output.append(close(open[i]))
        open.removeAt(i)
      }

      val linkText = style.link != null && open.none { it.mark == Mark.Link }
      if (linkText) {
        val bare = bare(segments, index, output, plain, at)
        if (bare != null) {
          output.append(bare)
          at += segment.text.length
          continue
        }
      }

      for (mark in wanted) {
        if (!open.contains(mark)) {
          output.append(open(mark.mark))
          open.add(mark)
        }
      }

      val before = if (at > 0) plain[at - 1] else ' '
      val after = if (at + segment.text.length < plain.length) plain[at + segment.text.length] else ' '
      when {
        style.code -> output.append(code(segment.text))
        verbatim -> output.append(segment.text)
        else -> {
          var escaped = escape(segment.text, before, after, style.link != null)
          if (output.isEmpty() && lineStart != LineStart.None) escaped = escapeLineStart(escaped, lineStart)
          output.append(escaped)
        }
      }
      at += segment.text.length
    }
    for (i in open.size - 1 downTo 0) output.append(close(open[i]))
    if (lineStart == LineStart.Heading && !verbatim && output.isNotEmpty() && output.last() == '#') output.insert(output.length - 1, '\\')
    return output.toString()
  }

  /** A link whose text is its web address is written as the bare address, as typed. */
  private fun bare(segments: List<Segment>, index: Int, output: StringBuilder, plain: String, at: Int): String? {
    val segment = segments[index]
    val style = segment.style
    if (style.hasEmphasis || style.code || style.title != null || segment.text != style.link ||
      (index + 1 < segments.size && segments[index + 1].style.link == style.link) || !bareLink.matches(segment.text)
    ) {
      return null
    }
    val before = if (output.isEmpty()) ' ' else output.last()
    val after = if (at + segment.text.length < plain.length) plain[at + segment.text.length] else ' '
    return if (before.isWhitespace() && !after.isLetterOrDigit() && after != '/') segment.text else "<${segment.text}>"
  }

  private fun wanted(style: InlineStyle): List<OpenMark> {
    val marks = ArrayList<OpenMark>()
    if (style.link != null) marks.add(OpenMark(Mark.Link, style.link, style.title))
    if (style.bold) marks.add(OpenMark(Mark.Bold))
    if (style.italic) marks.add(OpenMark(Mark.Italic))
    if (style.underline) marks.add(OpenMark(Mark.Underline))
    if (style.strike) marks.add(OpenMark(Mark.Strike))
    return marks
  }

  private fun open(mark: Mark): String =
    when (mark) {
      Mark.Link -> "["
      Mark.Bold -> "**"
      Mark.Italic -> "*"
      Mark.Underline -> "<u>"
      Mark.Strike -> "~~"
    }

  private fun close(mark: OpenMark): String =
    when (mark.mark) {
      Mark.Link -> "](${destination(mark.link ?: "")}${if (mark.title == null) "" else " \"${mark.title.replace("\"", "\\\"")}\""})"
      Mark.Underline -> "</u>"
      else -> open(mark.mark)
    }

  private fun destination(url: String): String =
    if (url.isEmpty() || url.any { it == ' ' || it == '(' || it == ')' || it == '<' || it == '>' || it.isISOControl() }) {
      "<" + url.replace("<", "%3C").replace(">", "%3E") + ">"
    } else {
      url
    }

  private fun code(text: String): String {
    var longest = 0
    var run = 0
    for (c in text) {
      run = if (c == '`') run + 1 else 0
      longest = maxOf(longest, run)
    }
    val fence = "`".repeat(longest + 1)
    val pad = if (text.startsWith('`') || text.endsWith('`') || (text.startsWith(' ') && text.endsWith(' ') && text.isNotBlank())) " " else ""
    return fence + pad + text + pad + fence
  }

  /** Spaces at the edges of bold or italic go outside the marks, since "** x**" isn't bold. */
  private fun peel(segments: List<Segment>): List<Segment> {
    val peeled = ArrayList<Segment>()
    for (segment in segments) {
      if (!segment.style.hasEmphasis || segment.style.code) {
        peeled.add(segment)
        continue
      }
      val bare = segment.style.copy(bold = false, italic = false, underline = false, strike = false)
      val text = segment.text
      val core = text.trim()
      if (core.isEmpty()) {
        peeled.add(Segment(text, bare))
        continue
      }
      val lead = text.substring(0, text.length - text.trimStart().length)
      val trail = text.substring(text.trimEnd().length)
      if (lead.isNotEmpty()) peeled.add(Segment(lead, bare))
      peeled.add(Segment(core, segment.style))
      if (trail.isNotEmpty()) peeled.add(Segment(trail, bare))
    }
    return MarkdownInlines.merge(peeled)
  }

  private fun isAsciiLetterOrDigit(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

  /** Backslashes go only before marks that would otherwise format, so "5 * 3" and snake_case stay as typed. */
  fun escape(text: String, before: Char, after: Char, inLink: Boolean): String {
    val output = StringBuilder(text.length + 4)
    var escapedOpen = 0
    for (i in text.indices) {
      val c = text[i]
      val prev = if (i > 0) text[i - 1] else before
      val next = if (i + 1 < text.length) text[i + 1] else after
      val escape =
        when (c) {
          '\\' -> i + 1 >= text.length || (!isAsciiLetterOrDigit(next) && next > ' ' && next < 127.toChar())
          '`' -> true
          '*' -> !(prev.isWhitespace() && next.isWhitespace())
          '_' -> !(prev.isWhitespace() && next.isWhitespace()) && !(prev.isLetterOrDigit() && next.isLetterOrDigit())
          '~' -> text.count { it == '~' } >= 2 || next == '~' || prev == '~'
          '^' -> text.count { it == '^' } >= 2
          '=', '+' -> next == c
          '[' -> inLink || opensLink(text, i)
          ']' -> inLink || escapedOpen > 0
          '<' -> (next in 'a'..'z' || next in 'A'..'Z') || next == '/' || next == '!' || next == '?'
          '&' -> entity.matchesAt(text, i)
          else -> false
        }
      if (c == '[' && escape) escapedOpen++
      if (escape) output.append('\\')
      output.append(c)
    }
    return output.toString()
  }

  /** A [ needs escaping only when its ] is followed by ( or [ or :, which would make a link. */
  private fun opensLink(text: String, open: Int): Boolean {
    var depth = 0
    for (i in open until text.length) {
      if (text[i] == '[') {
        depth++
      } else if (text[i] == ']' && --depth == 0) {
        return i + 1 < text.length && (text[i + 1] == '(' || text[i + 1] == '[' || text[i + 1] == ':')
      }
    }
    return false
  }

  /** Text that starts like a heading, list item, quote, rule, or code fence gets a backslash so it stays text. */
  private fun escapeLineStart(text: String, where: LineStart): String {
    if (text.startsWith('\\')) return text
    if (where != LineStart.Heading && looksLikeBlock.containsMatchIn(text)) return "\\" + text
    if (where != LineStart.Heading) {
      val ordered = orderedStart.find(text)
      if (ordered != null) return ordered.groupValues[1] + "\\" + text.substring(ordered.groupValues[1].length)
    }
    if (where != LineStart.Heading && oneMarkLine(text, "-=*_", least = 1, indent = -1)) return "\\" + text
    return if (where == LineStart.Item && taskStart.containsMatchIn(text)) "\\" + text else text
  }
}
