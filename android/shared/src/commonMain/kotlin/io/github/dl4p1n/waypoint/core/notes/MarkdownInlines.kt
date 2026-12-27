package io.github.dl4p1n.waypoint.core.notes

/**
 * Reads the inline Markdown of one paragraph into formatted segments: the part of CommonMark (with the PC's Markdig
 * extras) that the editor can show as formatting. Bold, italic, ~~strikethrough~~, ++underline++ and <u>underline</u>,
 * `code`, [links](url), <autolinks> and bare web addresses, escapes and entities.
 *
 * Anything else the editor can't show, such as an image, HTML, a reference link or a subscript, gives null, and the
 * paragraph's lines are then shown and kept as their own Markdown text. So does formatting that runs across a line
 * break, since each line is its own line in the editor.
 *
 * Emphasis follows CommonMark's delimiter rules on a linked list, so a long paragraph stays quick to read.
 */
internal object MarkdownInlines {
  /** The paragraph's lines, joined with '\n', as one list of segments per line; or null when it can't be shown. */
  fun parse(text: String, references: Set<String> = emptySet()): List<List<Segment>>? = Reader(text, references).read()

  /** A link label as Markdown compares them: case folded and with runs of white space made one space. */
  fun normalizeLabel(label: String): String = label.trim().replace(Regex("[ \t\r\n]+"), " ").lowercase()

  private class Node(var kind: Int, var text: String = "") {
    var prev: Node? = null
    var next: Node? = null
    var url: String? = null
    var title: String? = null
    var delimiter: Delimiter? = null
  }

  private class Delimiter(val node: Node, val ch: Char, var count: Int, val canOpen: Boolean, val canClose: Boolean) {
    val original = count
    var prev: Delimiter? = null
    var next: Delimiter? = null
  }

  private class Bracket(val node: Node, val image: Boolean, val start: Int, val previousDelimiter: Delimiter?, val previous: Bracket?) {
    var active = true
  }

  private const val TEXT = 0
  private const val CODE = 1
  private const val SOFT = 2
  private const val HARD = 3
  private const val EMPH_OPEN = 4
  private const val EMPH_CLOSE = 5
  private const val LINK_OPEN = 6
  private const val LINK_CLOSE = 7
  private const val AUTO = 8
  private const val U_OPEN = 9
  private const val U_CLOSE = 10

  private val uriAutolink = Regex("""^<[A-Za-z][A-Za-z0-9.+-]{1,31}:[^<>\u0000- ]*>""")
  private val emailAutolink =
    Regex("""^<[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*>""")
  private const val ATTRIBUTE = """(?:\s+[A-Za-z_:][A-Za-z0-9_.:-]*(?:\s*=\s*(?:[^\s"'=<>`]+|'[^']*'|"[^"]*"))?)"""
  private val htmlTag =
    Regex(
      "^(?:<[A-Za-z][A-Za-z0-9-]*$ATTRIBUTE*\\s*/?>|</[A-Za-z][A-Za-z0-9-]*\\s*>|<!--[^\\r\\u0085\\u2028\\u2029]*?-->|<\\?[^\\r\\u0085\\u2028\\u2029]*?\\?>|<![A-Za-z][^>]*>|<!\\[CDATA\\[[^\\r\\u0085\\u2028\\u2029]*?]]>)"
    )
  private val entity = Regex("^&(?:#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{0,31});")
  private val bareStart = Regex("^(?:https?://|ftp://|mailto:|www\\.)", RegexOption.IGNORE_CASE)

  /** The named entities read as their characters. Any other name keeps the line as its own Markdown text. */
  private val named =
    mapOf(
      "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "copy" to "©",
      "reg" to "®", "trade" to "™", "hellip" to "…", "mdash" to "\u2014", "ndash" to "\u2013", "lsquo" to "‘", "rsquo" to "’",
      "ldquo" to "“", "rdquo" to "”", "bull" to "•", "middot" to "·", "deg" to "°", "times" to "×", "divide" to "÷",
      "plusmn" to "±", "frac12" to "½", "frac14" to "¼", "frac34" to "¾", "euro" to "€", "pound" to "£", "yen" to "¥",
      "cent" to "¢", "sect" to "§", "para" to "¶", "laquo" to "«", "raquo" to "»", "larr" to "←", "rarr" to "→",
      "uarr" to "↑", "darr" to "↓", "harr" to "↔", "le" to "≤", "ge" to "≥", "ne" to "≠", "micro" to "µ",
      "iexcl" to "¡", "iquest" to "¿", "shy" to "­", "ensp" to " ", "emsp" to " ", "thinsp" to " ",
    )

  fun isAsciiPunctuation(c: Char): Boolean = c in '!'..'/' || c in ':'..'@' || c in '['..'`' || c in '{'..'~'

  private fun isPunctuation(c: Char): Boolean {
    if (isAsciiPunctuation(c)) return true
    return when (c.category) {
      CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION,
      CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION, CharCategory.OTHER_PUNCTUATION,
      CharCategory.MATH_SYMBOL, CharCategory.CURRENCY_SYMBOL, CharCategory.MODIFIER_SYMBOL, CharCategory.OTHER_SYMBOL -> true
      else -> false
    }
  }

  private fun isWhite(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C' || c.category == CharCategory.SPACE_SEPARATOR

  private class Reader(private val text: String, private val references: Set<String>) {
    private val head = Node(TEXT)
    private var tail = head
    private var delimiters: Delimiter? = null
    private var brackets: Bracket? = null
    private val pending = StringBuilder()
    private var failed = false

    fun read(): List<List<Segment>>? {
      var i = 0
      while (i < text.length && !failed) i = step(i)
      if (failed) return null
      // Spaces at the very end of a paragraph aren't part of it.
      if (pending.isNotEmpty()) {
        val trimmed = pending.trimEnd(' ', '\t').toString()
        pending.setLength(0)
        pending.append(trimmed)
      } else if (tail.kind == TEXT && tail.delimiter == null) {
        tail.text = tail.text.trimEnd(' ', '\t')
      }
      flush()
      processEmphasis(null)
      return segments()
    }

    private fun append(node: Node): Node {
      node.prev = tail
      tail.next = node
      tail = node
      return node
    }

    private fun flush() {
      if (pending.isNotEmpty()) {
        append(Node(TEXT, pending.toString()))
        pending.setLength(0)
      }
    }

    private fun step(i: Int): Int {
      val c = text[i]
      when (c) {
        '\\' -> {
          val next = text.getOrNull(i + 1)
          return when {
            next == '\n' -> {
              flush()
              trimTrailing()
              append(Node(HARD))
              skipIndent(i + 2)
            }
            next != null && isAsciiPunctuation(next) -> {
              pending.append(next)
              i + 2
            }
            else -> {
              pending.append('\\')
              i + 1
            }
          }
        }
        '`' -> return codeSpan(i)
        '\n' -> {
          flush()
          val hard = trimTrailing() >= 2
          append(Node(if (hard) HARD else SOFT))
          return skipIndent(i + 1)
        }
        '<' -> return angle(i)
        '&' -> return entity(i)
        '[' -> {
          flush()
          val node = append(Node(TEXT, "["))
          brackets = Bracket(node, image = false, start = i + 1, previousDelimiter = delimiters, previous = brackets)
          return i + 1
        }
        '!' ->
          if (text.getOrNull(i + 1) == '[') {
            flush()
            val node = append(Node(TEXT, "!["))
            brackets = Bracket(node, image = true, start = i + 2, previousDelimiter = delimiters, previous = brackets)
            return i + 2
          }
        ']' -> return closeBracket(i)
        '*', '_', '~', '+', '=', '^' -> return delimiterRun(i)
        'h', 'H', 'f', 'F', 'm', 'M', 'w', 'W' -> {
          val end = bareLink(i)
          if (end > i) return end
        }
      }
      pending.append(c)
      return i + 1
    }

    /** Takes the spaces off the end of the text before a line break, and says how many there were. */
    private fun trimTrailing(): Int {
      val node = tail
      if (node.kind != TEXT) return 0
      val trimmed = node.text.trimEnd(' ', '\t')
      val removed = node.text.length - trimmed.length
      node.text = trimmed
      return removed
    }

    private fun skipIndent(from: Int): Int {
      var i = from
      while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
      return i
    }

    private fun codeSpan(i: Int): Int {
      var run = 0
      while (i + run < text.length && text[i + run] == '`') run++
      var at = i + run
      while (at < text.length) {
        if (text[at] != '`') {
          at++
          continue
        }
        var close = 0
        while (at + close < text.length && text[at + close] == '`') close++
        if (close == run) {
          var content = text.substring(i + run, at).replace('\n', ' ')
          if (content.length >= 2 && content.startsWith(' ') && content.endsWith(' ') && content.isNotBlank()) {
            content = content.substring(1, content.length - 1)
          }
          // A code span can't run across a line: each line is its own line in the editor.
          if (text.substring(i + run, at).contains('\n')) failed = true
          flush()
          append(Node(CODE, content))
          return at + close
        }
        at += close
      }
      pending.append("`".repeat(run))
      return i + run
    }

    private fun angle(i: Int): Int {
      val rest = text.substring(i, minOf(text.length, i + 2048))
      uriAutolink.find(rest)?.let { match ->
        flush()
        val address = match.value.substring(1, match.value.length - 1)
        val node = append(Node(AUTO, address))
        node.url = address
        return i + match.value.length
      }
      emailAutolink.find(rest)?.let { match ->
        flush()
        val address = match.value.substring(1, match.value.length - 1)
        val node = append(Node(AUTO, address))
        node.url = "mailto:$address"
        return i + match.value.length
      }
      htmlTag.find(rest)?.let { match ->
        when (match.value.lowercase()) {
          "<u>" -> {
            flush()
            append(Node(U_OPEN))
          }
          "</u>" -> {
            flush()
            append(Node(U_CLOSE))
          }
          else -> failed = true
        }
        return i + match.value.length
      }
      pending.append('<')
      return i + 1
    }

    private fun entity(i: Int): Int {
      val match = entity.find(text.substring(i, minOf(text.length, i + 40))) ?: run {
        pending.append('&')
        return i + 1
      }
      val body = match.value.substring(1, match.value.length - 1)
      val decoded =
        when {
          body.startsWith("#x") || body.startsWith("#X") -> codePoint(body.substring(2).toInt(16))
          body.startsWith("#") -> codePoint(body.substring(1).toInt())
          else -> named[body]
        }
      if (decoded == null) {
        failed = true
        return i + match.value.length
      }
      pending.append(decoded)
      return i + match.value.length
    }

    private fun codePoint(value: Int): String =
      when {
        value == 0 || value > 0x10FFFF || value in 0xD800..0xDFFF -> "�"
        value < 0x10000 -> value.toChar().toString()
        else -> {
          val offset = value - 0x10000
          charArrayOf((0xD800 + (offset shr 10)).toChar(), (0xDC00 + (offset and 0x3FF)).toChar()).concatToString()
        }
      }

    /** A bare web address, as Markdig's autolinks read one, or [i] when there's none here. */
    private fun bareLink(i: Int): Int {
      val before = if (pending.isNotEmpty()) pending.last() else if (i > 0) text[i - 1] else ' '
      if (!(isWhite(before) || before in "*_~(")) return i
      if (bareStart.find(text.substring(i, minOf(text.length, i + 8))) == null) return i
      var end = i
      while (end < text.length && !isWhite(text[end]) && text[end] != '<') end++
      var address = text.substring(i, end)
      // Trailing punctuation isn't part of the address, nor an unbalanced closing parenthesis.
      while (address.isNotEmpty()) {
        val last = address.last()
        if (last in "?!.,:*_~'\"") {
          address = address.dropLast(1)
        } else if (last == ')' && address.count { it == ')' } > address.count { it == '(' }) {
          address = address.dropLast(1)
        } else {
          break
        }
      }
      val lower = address.lowercase()
      val scheme = bareStart.find(lower)!!.value
      val rest = address.substring(scheme.length)
      if (rest.isEmpty() || !rest[0].isLetterOrDigit()) return i
      if (scheme == "mailto:" && !rest.contains('@')) return i
      flush()
      val node = append(Node(AUTO, address))
      node.url = if (scheme == "www.") "http://$address" else address
      return i + address.length
    }

    private fun delimiterRun(i: Int): Int {
      val c = text[i]
      var run = 0
      while (i + run < text.length && text[i + run] == c) run++
      val before = if (i == 0) '\n' else text[i - 1]
      val after = text.getOrElse(i + run) { '\n' }
      val beforeWhite = isWhite(before)
      val afterWhite = isWhite(after)
      val beforePunct = isPunctuation(before)
      val afterPunct = isPunctuation(after)
      val left = !afterWhite && (!afterPunct || beforeWhite || beforePunct)
      val right = !beforeWhite && (!beforePunct || afterWhite || afterPunct)
      val canOpen = if (c == '_') left && (!right || beforePunct) else left
      val canClose = if (c == '_') right && (!left || afterPunct) else right
      flush()
      val node = append(Node(TEXT, c.toString().repeat(run)))
      if (canOpen || canClose) {
        val delimiter = Delimiter(node, c, run, canOpen, canClose)
        node.delimiter = delimiter
        delimiter.prev = delimiters
        delimiters?.next = delimiter
        delimiters = delimiter
      }
      return i + run
    }

    private fun closeBracket(i: Int): Int {
      flush()
      val opener = brackets
      if (opener == null) {
        pending.append(']')
        return i + 1
      }
      if (!opener.active) {
        brackets = opener.previous
        pending.append(']')
        return i + 1
      }
      val link = inlineLink(i + 1)
      if (link == null) {
        // A reference link, full, collapsed or a shortcut, to a definition in the note: shown as its Markdown.
        val label = text.substring(opener.start, i)
        val after = text.getOrNull(i + 1)
        if (references.isNotEmpty() && (after == '[' || references.contains(normalizeLabel(label)))) {
          failed = true
          return i + 1
        }
        brackets = opener.previous
        pending.append(']')
        return i + 1
      }
      if (opener.image) {
        failed = true
        return i + 1
      }
      val (url, title, end) = link
      opener.node.kind = LINK_OPEN
      opener.node.text = ""
      opener.node.url = url
      opener.node.title = title
      processEmphasis(opener.previousDelimiter)
      brackets = opener.previous
      // Links can't hold links, so the "[" before this one are only text now.
      var earlier = brackets
      while (earlier != null) {
        if (!earlier.image) earlier.active = false
        earlier = earlier.previous
      }
      append(Node(LINK_CLOSE))
      return end
    }

    /** "(address "title")" right after a "]": the address, the title, and where it ends; or null. */
    private fun inlineLink(from: Int): Triple<String, String?, Int>? {
      if (text.getOrNull(from) != '(') return null
      var i = skipSpace(from + 1)
      val address = StringBuilder()
      if (text.getOrNull(i) == '<') {
        i++
        while (i < text.length && text[i] != '>') {
          if (text[i] == '\n' || text[i] == '<') return null
          if (text[i] == '\\' && i + 1 < text.length && isAsciiPunctuation(text[i + 1])) i++
          address.append(text[i])
          i++
        }
        if (i >= text.length) return null
        i++
      } else {
        var depth = 0
        while (i < text.length) {
          val c = text[i]
          if (c == '\\' && i + 1 < text.length && isAsciiPunctuation(text[i + 1])) {
            address.append(text[i + 1])
            i += 2
            continue
          }
          if (c.code <= 0x20) break
          if (c == '(') {
            depth++
            if (depth > 32) return null
          } else if (c == ')') {
            if (depth == 0) break
            depth--
          }
          address.append(c)
          i++
        }
        if (depth != 0) return null
      }
      val beforeTitle = i
      i = skipSpace(i)
      var title: String? = null
      val open = text.getOrNull(i)
      if (i > beforeTitle && (open == '"' || open == '\'' || open == '(')) {
        val close = if (open == '(') ')' else open
        val written = StringBuilder()
        var at = i + 1
        while (at < text.length && text[at] != close) {
          if (text[at] == '\\' && at + 1 < text.length && isAsciiPunctuation(text[at + 1])) at++
          written.append(text[at])
          at++
        }
        if (at >= text.length) return null
        title = written.toString()
        i = skipSpace(at + 1)
      }
      if (text.getOrNull(i) != ')') return null
      return Triple(address.toString(), title, i + 1)
    }

    private fun skipSpace(from: Int): Int {
      var i = from
      var lines = 0
      while (i < text.length && (text[i] == ' ' || text[i] == '\t' || text[i] == '\n')) {
        if (text[i] == '\n' && ++lines > 1) break
        i++
      }
      return i
    }

    private fun limits(c: Char): IntRange =
      when (c) {
        '*', '_' -> 1..2
        '~' -> 1..2
        '^' -> 1..1
        else -> 2..2
      }

    /** CommonMark's emphasis matching, for the delimiters after [bottom]. */
    private fun processEmphasis(bottom: Delimiter?) {
      val openersBottom = HashMap<String, Delimiter?>()
      // Start at the first delimiter above the bottom.
      var closer = if (bottom == null) firstDelimiter() else bottom.next
      while (closer != null) {
        if (!closer.canClose) {
          closer = closer.next
          continue
        }
        val key = "${closer.ch}${closer.canOpen}${closer.original % 3}"
        var opener = closer.prev
        var found = false
        while (opener != null && opener !== bottom && opener !== openersBottom[key]) {
          val starLike = closer.ch == '*' || closer.ch == '_'
          val odd =
            starLike && (closer.canOpen || opener.canClose) && closer.original % 3 != 0 && (opener.original + closer.original) % 3 == 0
          if (opener.ch == closer.ch && opener.canOpen && !odd) {
            val range = limits(closer.ch)
            val use = if (starLike) (if (closer.count >= 2 && opener.count >= 2) 2 else 1) else minOf(opener.count, closer.count, range.last)
            if (use >= range.first) {
              found = true
              break
            }
          }
          opener = opener.prev
        }
        if (!found || opener == null) {
          openersBottom[key] = closer.prev
          val next = closer.next
          if (!closer.canOpen) remove(closer)
          closer = next
          continue
        }
        val starLike = closer.ch == '*' || closer.ch == '_'
        val use = if (starLike) (if (closer.count >= 2 && opener.count >= 2) 2 else 1) else minOf(opener.count, closer.count, limits(closer.ch).last)
        opener.count -= use
        closer.count -= use
        opener.node.text = opener.node.text.substring(0, opener.count)
        closer.node.text = closer.node.text.substring(0, closer.count)
        val start = Node(EMPH_OPEN, closer.ch.toString().repeat(use))
        insertAfter(opener.node, start)
        val end = Node(EMPH_CLOSE, closer.ch.toString().repeat(use))
        insertBefore(closer.node, end)
        // Delimiters between them can't match anything now.
        var between = opener.next
        while (between != null && between !== closer) {
          val next = between.next
          remove(between)
          between = next
        }
        if (opener.count == 0) {
          unlink(opener.node)
          remove(opener)
        }
        if (closer.count == 0) {
          val next = closer.next
          unlink(closer.node)
          remove(closer)
          closer = next
        }
      }
      // Whatever's left above the bottom stays as text.
      while (delimiters != null && delimiters !== bottom) remove(delimiters!!)
    }

    private fun firstDelimiter(): Delimiter? {
      var first = delimiters ?: return null
      while (first.prev != null) first = first.prev!!
      return first
    }

    private fun remove(delimiter: Delimiter) {
      delimiter.prev?.next = delimiter.next
      delimiter.next?.prev = delimiter.prev
      if (delimiters === delimiter) delimiters = delimiter.prev
      delimiter.node.delimiter = null
    }

    private fun insertAfter(at: Node, node: Node) {
      node.prev = at
      node.next = at.next
      at.next?.prev = node
      at.next = node
      if (tail === at) tail = node
    }

    private fun insertBefore(at: Node, node: Node) = insertAfter(at.prev!!, node)

    private fun unlink(node: Node) {
      node.prev?.next = node.next
      node.next?.prev = node.prev
      if (tail === node) tail = node.prev!!
    }

    private fun segments(): List<List<Segment>>? {
      val lines = ArrayList<MutableList<Segment>>()
      var line = ArrayList<Segment>()
      lines.add(line)
      var bold = 0
      var italic = 0
      var strike = 0
      var underline = 0
      var link: String? = null
      var title: String? = null
      fun style() = InlineStyle(bold > 0, italic > 0, underline > 0, strike > 0, false, link, title)
      var node = head.next
      while (node != null) {
        when (node.kind) {
          TEXT -> if (node.text.isNotEmpty()) line.add(Segment(node.text, style()))
          CODE -> line.add(Segment(node.text, style().copy(code = true)))
          SOFT, HARD -> {
            if (bold + italic + strike + underline > 0 || link != null) return null
            line = ArrayList()
            lines.add(line)
          }
          EMPH_OPEN, EMPH_CLOSE -> {
            val change = if (node.kind == EMPH_OPEN) 1 else -1
            when (node.text) {
              "*", "_" -> italic += change
              "**", "__" -> bold += change
              "~~" -> strike += change
              "++" -> underline += change
              else -> return null
            }
          }
          LINK_OPEN -> {
            if (link != null) return null
            link = node.url
            title = node.title?.takeIf { it.isNotEmpty() }
          }
          LINK_CLOSE -> {
            link = null
            title = null
          }
          AUTO -> {
            if (link != null) return null
            line.add(Segment(node.text, style().copy(link = node.url, title = null)))
          }
          U_OPEN -> underline++
          U_CLOSE -> {
            if (underline == 0) return null
            underline--
          }
        }
        node = node.next
      }
      if (underline != 0) return null
      return lines.map { merge(it) }
    }
  }

  fun merge(segments: List<Segment>): List<Segment> {
    val merged = ArrayList<Segment>(segments.size)
    for (segment in segments) {
      if (segment.text.isEmpty()) continue
      if (merged.isNotEmpty() && merged.last().style == segment.style) {
        merged[merged.size - 1] = merged.last().copy(text = merged.last().text + segment.text)
      } else {
        merged.add(segment)
      }
    }
    return merged
  }
}
