package io.github.dl4p1n.waypoint.core.notes

/**
 * What a list of notes shows of a note: the line under its title and the title it's saved with. Ported from the PC's
 * NoteListing.cs and WaypointDatabase.Notes.cs.
 */
object NoteListing {
  /** Long enough for a row in the list, which trims what doesn't fit. */
  const val MAX_LINE = 200

  /** A title made from a note's first line is cut here, as on the PC. */
  const val MAX_TITLE_LINE = 120

  const val UNTITLED = "Untitled note"

  /** Where escaped characters wait while a line is made plain: Unicode's private use area, never typed. */
  private const val HELD_BASE = '\uE000'

  /**
   * A link's address may hold its own balanced parentheses, as Wikipedia's do, and a "title" after it. It's taken a run
   * at a time (++), since a character at a time a long address runs the iPhone out of stack and closes the app.
   */
  private const val ADDRESS = """\((?:[^()\s]++|\([^()\s]*\))*+(?:\s+"[^"]*")?\)"""

  private val blockMark = Regex("""^(?:#{1,6}(?:\s+|$)|>\s?|[-*+]\s+|\d{1,9}[.)]\s+|\[[ xX]\]\s+)""")
  private val escaped = Regex("""\\[!-/:-@\[-`{-~]""")
  private val image = Regex("""!\[([^\]]*)\]$ADDRESS""")
  private val link = Regex("""\[([^\]]+)\]$ADDRESS""")
  private val code = Regex("""`([^`]+)`""")
  private val underline = Regex("""</?u>""", RegexOption.IGNORE_CASE)

  /** A pair that opens and closes at a word's edge, so "2**3**4" and "__init__.py" keep their marks. */
  private val paired = Regex("""(?<![\p{L}\p{N}_*_~])(\*\*|__|~~)(?=\S)(.+?)(?<=\S)\1(?![\p{L}\p{N}_*_~]|\.[\p{L}\p{N}_])""")
  private val starred = Regex("""(?<![\p{L}\p{N}_*])\*(?=\S)([^*]+?)(?<=\S)\*(?![\p{L}\p{N}_*])""")

  /**
   * The first line with words that aren't just the title again, as it's written in Markdown, or empty when there's
   * none. [preview] reads it as words.
   */
  fun firstLine(title: String, body: String): String {
    val line =
      body
        .split('\r', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .firstOrNull { text -> plain(text).let { words -> words.isNotEmpty() && !title.startsWith(words, ignoreCase = true) } } ?: ""
    return if (line.length > MAX_LINE) line.substring(0, MAX_LINE) else line
  }

  /** The line a list of notes shows under the title, as words: "\# Week 9" reads "# Week 9" and "**bold**" reads "bold". */
  fun preview(title: String, body: String): String = plain(firstLine(title, body))

  /**
   * One line of Markdown as plain words: the marks that start a heading, quote, list item, or checklist item, then
   * escapes, inline marks, and links taken out. Only real marks go, so "-5 degrees" and "2**3" stay as they are.
   */
  fun plain(line: String): String {
    // A quote can hold a list item, and a list item a checklist box, so the marks at the start go one at a time.
    var text = line.trim()
    var before = ""
    while (before != text) {
      before = text
      text = blockMark.replaceFirst(text, "")
    }

    // An escaped character waits aside, so no mark below takes it for one of its own.
    val held = ArrayList<Char>()
    text = escaped.replace(text) { match ->
      held.add(match.value[1])
      (HELD_BASE + (held.size - 1)).toString()
    }
    text = image.replace(text, "$1")
    text = link.replace(text, "$1")
    text = code.replace(text, "$1")
    text = underline.replace(text, "")
    // Both look behind each place they try, which the iPhone pays for by the line's length, so they only run on a
    // line that holds their marks.
    if ("**" in text || "__" in text || "~~" in text) text = paired.replace(text, "$2")
    if ('*' in text) text = starred.replace(text, "$1")

    val plain = StringBuilder(text.length)
    for (c in text) plain.append(if (c >= HELD_BASE && c - HELD_BASE < held.size) held[c - HELD_BASE] else c)
    return plain.toString().trim()
  }

  /** The title a note is saved with: the one given, tidied, or else its first line, or "Untitled note". */
  fun title(title: String, body: String): String {
    val clean = title.trim()
    if (clean.isNotEmpty()) return clean
    val line = body.split('\n').map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
    if (line.isEmpty()) return UNTITLED
    return if (line.length > MAX_TITLE_LINE) line.substring(0, MAX_TITLE_LINE) + "…" else line
  }
}
