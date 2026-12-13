package io.github.dl4p1n.waypoint.core.notes

/**
 * Puts back the marks the PC's note editor once wrongly kept as text, ported from TypedMarkRepair.cs. A space typed
 * after "#", "-", "1.", ">", or "[]" at the start of a line was meant to make a heading, list item, quote, or
 * checklist item, but for a while the PC saved the marks escaped, such as "\# Week 9" or "1\. Mix". Only exactly what
 * the editor would have formatted changes: escapes anywhere else, indented lines, and code stay as they are.
 *
 * The phone never saved notes that way. This is here for notes that come over from the PC.
 */
object TypedMarkRepair {
  private val fence = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")
  private val heading = Regex("^\\\\(#{1,3} )(?=\\S)")
  private val bullet = Regex("^\\\\([-*+] )(?=\\S)")
  private val number = Regex("^(1)\\\\(?=[.)] \\S)")
  private val quote = Regex("^\\\\(> )(?=\\S)")
  private val lineBox = Regex("^\\[ ?] (?=\\S)")
  private val itemBox = Regex("^( *[-*+] )(?:\\[]|\\\\\\[ ]) (?=\\S)")
  private val itemOrQuote = Regex("^ *(?:[-*+] |\\d{1,9}[.)] |>)")
  private val blockStart = Regex("^ {0,3}(?:#{1,6}(?:\\s|$)|[-*+]\\s|\\d{1,9}[.)]\\s|>|`{3,}|~{3,})")

  /** The note with its typed line starts made into marks again, and how many lines that changed. */
  fun repair(body: String): Pair<String, Int> {
    val lines = body.split('\n')
    val output = ArrayList<String>(lines.size + 4)
    var changed = 0
    var open: Char? = null
    var openLength = 0
    var blankBefore: String? = null

    for (line in lines) {
      val text = line.trimEnd('\r')
      val ending = line.substring(text.length)
      val inCode = open != null
      val found = fence.find(text)
      if (found != null) {
        val marks = found.groupValues[1]
        if (open == null) {
          open = marks[0]
          openLength = marks.length
        } else if (marks[0] == open && marks.length >= openLength && found.groupValues[2].trim().isEmpty()) {
          open = null
        }
      }

      val repaired = if (inCode || open != null) text else repairLine(text)

      // A list item or quote that was text has to end before a plain line, or Markdown reads that line as part of
      // it. The editor writes a blank line there, so the repair does too.
      val blank = blankBefore
      if (blank != null && text.trim().isNotEmpty() && !blockStart.containsMatchIn(repaired)) output.add(blank)
      blankBefore = null
      if (repaired != text) {
        changed++
        if (itemOrQuote.containsMatchIn(repaired)) blankBefore = ending
      }
      output.add(repaired + ending)
    }
    return if (changed == 0) body to 0 else output.joinToString("\n") to changed
  }

  private fun repairLine(text: String): String {
    var repaired = heading.replaceFirst(text, "$1")
    repaired = bullet.replaceFirst(repaired, "$1")
    repaired = number.replaceFirst(repaired, "$1")
    repaired = quote.replaceFirst(repaired, "$1")
    // "[] " typed on a plain line makes a checklist item, and typed in a bullet makes it one.
    repaired = lineBox.replaceFirst(repaired, "- [ ] ")
    return itemBox.replaceFirst(repaired, "$1[ ] ")
  }
}
