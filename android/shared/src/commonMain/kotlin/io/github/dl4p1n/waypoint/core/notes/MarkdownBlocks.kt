package io.github.dl4p1n.waypoint.core.notes

/**
 * The blocks of a note, read the way CommonMark reads them: paragraphs, headings, lists, quotes, code, rules, and
 * the blocks the editor keeps as they are (tables, HTML, indented code, underlined headings, link definitions). Each
 * block knows which lines of the note it covers, so [MarkdownLines] can show each line as its own editor line.
 */
internal object MarkdownBlocks {
  sealed interface Node

  data class Paragraph(val first: Int, val last: Int) : Node

  data class Heading(val line: Int, val level: Int) : Node

  data class Fenced(val first: Int, val last: Int, val closed: Boolean) : Node

  data class Rule(val line: Int) : Node

  /** Kept exactly as written: a table, HTML, indented code, an underlined heading or a link definition. */
  data class Raw(val first: Int, val last: Int) : Node

  data class Quote(val first: Int, val last: Int, val children: List<Node>) : Node

  data class ListBlock(val ordered: Boolean, val bullet: Char, val delimiter: Char, val items: List<Item>) : Node

  data class Item(val line: Int, val last: Int, val number: Int, val children: List<Node>)

  /** A line as a block sees it: its line number in the note, and its text with the containers' marks taken off. */
  data class Line(val index: Int, val text: String)

  class Result(val blocks: List<Node>, val references: Set<String>)

  fun parse(lines: List<String>): Result {
    val parser = Parser()
    val blocks = parser.blocks(lines.mapIndexed { index, text -> Line(index, text) })
    return Result(blocks, parser.references)
  }

  private val atx = Regex("^ {0,3}(#{1,6})(?:[ \t]|$)")
  private val fence = Regex("^( {0,3})(`{3,}|~{3,})(.*)$")
  /** A rule: three or more of one of - * _, with only spaces between, up to three spaces in. */
  private fun isRule(text: String): Boolean = MarkdownLines.oneMarkLine(text, "-*_", least = 3, indent = 3)
  private val setext = Regex("^ {0,3}(?:=+|-+)[ \t]*$")
  private val item = Regex("^( {0,3})([-*+]|(\\d{1,9})([.)]))(?=[ \t]|$)")
  private val definition =
    Regex("^ {0,3}\\[((?:[^\\]\\\\]++|\\\\.)++)]:[ \t]*(<[^>\n]*>|\\S+)(?:[ \t]+(\"[^\"]*\"|'[^']*'|\\([^)]*\\)))?[ \t]*$")
  private val tableDelimiter = Regex("^ {0,3}\\|?[ \t]*:?-+:?[ \t]*(?:\\|[ \t]*:?-+:?[ \t]*)*\\|?[ \t]*$")
  private val htmlRaw = Regex("^ {0,3}<(?:script|pre|style|textarea)(?:[ \t>]|$)", RegexOption.IGNORE_CASE)
  private val htmlComment = Regex("^ {0,3}<!--")
  private val htmlProcessing = Regex("^ {0,3}<\\?")
  private val htmlDeclaration = Regex("^ {0,3}<![A-Za-z]")
  private val htmlData = Regex("^ {0,3}<!\\[CDATA\\[")
  private val htmlBlockTag =
    Regex(
      "^ {0,3}</?(?:address|article|aside|base|basefont|blockquote|body|caption|center|col|colgroup|dd|details|dialog|dir|div|dl|dt|" +
        "fieldset|figcaption|figure|footer|form|frame|frameset|h1|h2|h3|h4|h5|h6|head|header|hr|html|iframe|legend|li|link|main|menu|" +
        "menuitem|nav|noframes|ol|optgroup|option|p|param|search|section|summary|table|tbody|td|tfoot|th|thead|title|tr|track|ul)" +
        "(?:[ \t]|/?>|$)",
      RegexOption.IGNORE_CASE,
    )
  private val htmlLoneTag =
    Regex(
      "^ {0,3}(?:<[A-Za-z][A-Za-z0-9-]*(?:\\s+[A-Za-z_:][A-Za-z0-9_.:-]*(?:\\s*=\\s*(?:[^\\s\"'=<>`]+|'[^']*'|\"[^\"]*\"))?)*\\s*/?>|</[A-Za-z][A-Za-z0-9-]*\\s*>)[ \t]*$"
    )

  fun isBlank(text: String): Boolean = text.all { it == ' ' || it == '\t' }

  /** How far in a line's text starts, counting a tab to the next multiple of four. */
  fun indent(text: String): Int {
    var column = 0
    for (c in text) {
      column =
        when (c) {
          ' ' -> column + 1
          '\t' -> column + 4 - column % 4
          else -> return column
        }
    }
    return column
  }

  /** The text with its first [columns] columns of white space taken off. A tab cut in two leaves its spaces. */
  fun dropColumns(text: String, columns: Int): String {
    var column = 0
    var i = 0
    while (i < text.length && column < columns) {
      val c = text[i]
      if (c == ' ') {
        column++
        i++
      } else if (c == '\t') {
        val width = 4 - column % 4
        if (column + width > columns) return " ".repeat(column + width - columns) + text.substring(i + 1)
        column += width
        i++
      } else {
        break
      }
    }
    return text.substring(i)
  }

  private fun htmlEnd(text: String, start: String): Boolean =
    when {
      htmlRaw.containsMatchIn(start) -> Regex("</(?:script|pre|style|textarea)>", RegexOption.IGNORE_CASE).containsMatchIn(text)
      htmlComment.containsMatchIn(start) -> text.contains("-->")
      htmlProcessing.containsMatchIn(start) -> text.contains("?>")
      htmlData.containsMatchIn(start) -> text.contains("]]>")
      htmlDeclaration.containsMatchIn(start) -> text.contains(">")
      else -> false
    }

  /** 1 to 5 end at their own closing mark, 6 and 7 at a blank line. 0 is no HTML block. */
  private fun htmlKind(text: String): Int =
    when {
      htmlRaw.containsMatchIn(text) -> 1
      htmlComment.containsMatchIn(text) -> 2
      htmlProcessing.containsMatchIn(text) -> 3
      htmlDeclaration.containsMatchIn(text) -> 4
      htmlData.containsMatchIn(text) -> 5
      htmlBlockTag.containsMatchIn(text) -> 6
      htmlLoneTag.containsMatchIn(text) -> 7
      else -> 0
    }

  private class Marker(val indent: Int, val width: Int, val ordered: Boolean, val bullet: Char, val delimiter: Char, val number: Int)

  private fun marker(text: String): Marker? {
    val match = item.find(text) ?: return null
    val number = match.groupValues[3]
    return Marker(
      indent = match.groupValues[1].length,
      width = match.groupValues[2].length,
      ordered = number.isNotEmpty(),
      bullet = if (number.isEmpty()) match.groupValues[2][0] else '-',
      delimiter = if (number.isNotEmpty()) match.groupValues[4][0] else '.',
      number = number.toIntOrNull() ?: 1,
    )
  }

  private class Parser {
    val references = HashSet<String>()

    fun blocks(lines: List<Line>): List<Node> {
      val out = ArrayList<Node>()
      var i = 0
      while (i < lines.size) i = block(lines, i, out)
      return out
    }

    /** Reads the block starting at line [i], and gives the line after it. */
    private fun block(lines: List<Line>, i: Int, out: MutableList<Node>): Int {
      val text = lines[i].text
      if (isBlank(text)) return i + 1
      if (indent(text) >= 4) {
        var last = i
        var j = i + 1
        while (j < lines.size && (isBlank(lines[j].text) || indent(lines[j].text) >= 4)) {
          if (!isBlank(lines[j].text)) last = j
          j++
        }
        out.add(Raw(lines[i].index, lines[last].index))
        return last + 1
      }
      fence.find(text)?.let { open ->
        val marks = open.groupValues[2]
        if (!(marks[0] == '`' && open.groupValues[3].contains('`'))) {
          var j = i + 1
          while (j < lines.size) {
            val close = fence.find(lines[j].text)
            if (close != null && close.groupValues[2][0] == marks[0] && close.groupValues[2].length >= marks.length && isBlank(close.groupValues[3])) {
              out.add(Fenced(lines[i].index, lines[j].index, closed = true))
              return j + 1
            }
            j++
          }
          out.add(Fenced(lines[i].index, lines.last().index, closed = false))
          return lines.size
        }
      }
      atx.find(text)?.let { heading ->
        out.add(Heading(lines[i].index, heading.groupValues[1].length))
        return i + 1
      }
      if (isRule(text)) {
        out.add(Rule(lines[i].index))
        return i + 1
      }
      if (text.trimStart(' ').startsWith('>')) return quote(lines, i, out)
      marker(text)?.let { return list(lines, i, it, out) }
      val html = htmlKind(text)
      if (html != 0) {
        var j = i
        if (html <= 5) {
          while (j < lines.size && !htmlEnd(lines[j].text, text)) j++
          val last = minOf(j, lines.size - 1)
          out.add(Raw(lines[i].index, lines[last].index))
          return last + 1
        }
        while (j + 1 < lines.size && !isBlank(lines[j + 1].text)) j++
        out.add(Raw(lines[i].index, lines[j].index))
        return j + 1
      }
      definition.find(text)?.let { found ->
        references.add(MarkdownInlines.normalizeLabel(found.groupValues[1]))
        out.add(Raw(lines[i].index, lines[i].index))
        return i + 1
      }
      if (text.contains('|') && i + 1 < lines.size && tableDelimiter.matches(lines[i + 1].text) && lines[i + 1].text.contains('-') &&
        (lines[i + 1].text.contains('|') || text.trim().count { it == '|' } > 0)
      ) {
        var j = i + 2
        while (j < lines.size && !isBlank(lines[j].text) && lines[j].text.contains('|')) j++
        out.add(Raw(lines[i].index, lines[j - 1].index))
        return j
      }
      var j = i + 1
      while (j < lines.size) {
        val next = lines[j].text
        if (isBlank(next)) break
        if (setext.matches(next)) {
          out.add(Raw(lines[i].index, lines[j].index))
          return j + 1
        }
        if (interrupts(next)) break
        j++
      }
      out.add(Paragraph(lines[i].index, lines[j - 1].index))
      return j
    }

    /** True when the line starts a block that ends a paragraph above it. */
    fun interrupts(text: String): Boolean {
      if (indent(text) >= 4) return false
      if (atx.containsMatchIn(text) || isRule(text) || text.trimStart(' ').startsWith('>')) return true
      fence.find(text)?.let { if (!(it.groupValues[2][0] == '`' && it.groupValues[3].contains('`'))) return true }
      val html = htmlKind(text)
      if (html in 1..6) return true
      val found = marker(text) ?: return false
      val rest = text.substring(found.indent + found.width)
      return !isBlank(rest) && (!found.ordered || found.number == 1)
    }

    private fun quote(lines: List<Line>, start: Int, out: MutableList<Node>): Int {
      val inner = ArrayList<Line>()
      var j = start
      var paragraphOpen = false
      while (j < lines.size) {
        val text = lines[j].text
        val trimmed = text.trimStart(' ')
        if (indent(text) <= 3 && trimmed.startsWith('>')) {
          var rest = trimmed.substring(1)
          if (rest.startsWith(' ')) rest = rest.substring(1) else if (rest.startsWith('\t')) rest = dropColumns(rest, 1)
          inner.add(Line(lines[j].index, rest))
          paragraphOpen = leavesParagraphOpen(rest)
          j++
        } else if (paragraphOpen && !isBlank(text) && !interrupts(text) && !startsBlock(text)) {
          inner.add(Line(lines[j].index, text.trimStart()))
          j++
        } else {
          break
        }
      }
      out.add(Quote(lines[start].index, lines[j - 1].index, blocks(inner)))
      return j
    }

    /** A line that can't carry on a paragraph lazily, outside the container it's written in. */
    private fun startsBlock(text: String): Boolean =
      indent(text) < 4 &&
        (atx.containsMatchIn(text) || isRule(text) || fence.containsMatchIn(text) || marker(text) != null ||
          text.trimStart(' ').startsWith('>') || htmlKind(text) != 0)

    /**
     * True when the next line can carry this one's paragraph on: it's text, or text right after the marks of list
     * items and quotes ("- sub-item", "> quoted"), whose paragraph is as open as one written on its own line.
     */
    private fun leavesParagraphOpen(text: String): Boolean {
      var rest = text
      while (true) {
        if (isBlank(rest)) return false
        if (!startsBlock(rest)) return true
        if (isRule(rest)) return false
        val found = marker(rest)
        val quoted = rest.trimStart(' ')
        rest =
          when {
            // Five spaces or more after the marker are code, not text.
            found != null -> rest.substring(found.indent + found.width).also { if (indent(it) >= 5) return false }.trimStart()
            quoted.startsWith('>') -> quoted.substring(1).removePrefix(" ")
            else -> return false
          }
      }
    }

    private fun list(lines: List<Line>, start: Int, first: Marker, out: MutableList<Node>): Int {
      val items = ArrayList<Item>()
      var i = start
      var current = first
      while (true) {
        val text = lines[i].text
        val afterMarker = current.indent + current.width
        val rest = text.substring(afterMarker)
        val spaces = indent(rest)
        val empty = isBlank(rest)
        val content = if (empty || spaces >= 5) afterMarker + 1 else afterMarker + spaces
        val itemLines = ArrayList<Line>()
        itemLines.add(Line(lines[i].index, if (empty) "" else dropColumns(rest, if (spaces >= 5) 1 else spaces)))
        var last = i
        var j = i + 1
        while (j < lines.size) {
          val next = lines[j].text
          if (isBlank(next)) {
            if (empty && last == i) break
            itemLines.add(Line(lines[j].index, ""))
            j++
            continue
          }
          if (indent(next) >= content) {
            itemLines.add(Line(lines[j].index, dropColumns(next, content)))
            last = j
            j++
            continue
          }
          val lazy = last == j - 1 && !startsBlock(next) && leavesParagraphOpen(itemLines.last().text.trimStart())
          if (lazy) {
            itemLines.add(Line(lines[j].index, next.trimStart()))
            last = j
            j++
            continue
          }
          break
        }
        while (itemLines.size > 1 && isBlank(itemLines.last().text)) itemLines.removeAt(itemLines.size - 1)
        items.add(Item(lines[i].index, lines[last].index, current.number, blocks(itemLines)))
        var k = last + 1
        while (k < lines.size && isBlank(lines[k].text)) k++
        if (k >= lines.size) return finish(items, first, out, last + 1)
        val next = marker(lines[k].text)
        if (next == null || isRule(lines[k].text) || next.ordered != first.ordered ||
          (first.ordered && next.delimiter != first.delimiter) || (!first.ordered && next.bullet != first.bullet)
        ) {
          return finish(items, first, out, last + 1)
        }
        current = next
        i = k
      }
    }

    private fun finish(items: List<Item>, first: Marker, out: MutableList<Node>, next: Int): Int {
      out.add(ListBlock(first.ordered, first.bullet, first.delimiter, items))
      return next
    }
  }
}
