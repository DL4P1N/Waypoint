package io.github.dl4p1n.waypoint.core.notes

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

/** Rules and heading underlines, counted by hand where a pattern ran out of stack on a very long line. */
class OneMarkLineTest {
  private val rule = Regex("^ {0,3}([-*_])(?:[ \t]*\\1){2,}[ \t]*$")
  private val ruleOrUnderline = Regex("^[ \t]*([-=*_])(?:[ \t]*\\1)*[ \t]*$")

  @Test
  fun every_short_line_reads_as_the_patterns_read_it() {
    val letters = "-=*_ \ta"
    var checked = 0
    fun walk(text: String) {
      assertEquals(rule.matches(text), MarkdownLines.oneMarkLine(text, "-*_", least = 3, indent = 3), "rule \"$text\"")
      assertEquals(ruleOrUnderline.matches(text), MarkdownLines.oneMarkLine(text, "-=*_", least = 1, indent = -1), "underline \"$text\"")
      checked++
      if (text.length < 6) for (c in letters) walk(text + c)
    }
    walk("")
    assertTrue(checked > 130_000)
  }

  @Test
  fun a_rule_of_a_great_many_marks_opens_and_saves_as_it_was() {
    val rule = "-".repeat(300_000)
    val note = "above\n\n$rule\n\nbelow"
    assertEquals(note, NoteDoc(note).markdown())
  }

  @Test
  fun a_paragraph_of_a_great_many_marks_keeps_its_backslash() {
    val note = "\\" + "=".repeat(300_000)
    assertEquals(note, NoteDoc(note).markdown())
  }
}
