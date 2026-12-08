package io.github.dl4p1n.waypoint.core.notes

import org.junit.Assert.assertEquals
import org.junit.Test

/** Show Markdown: the note as plain lines of text, typed and kept exactly as they are. */
class NoteDocRawTest {
  @Test
  fun an_unchanged_note_is_written_back_byte_for_byte() {
    for (text in listOf("# Trip\r\n\r\n- Water\r\n", "a\nb\n\n\nc", "", "**odd ** marks\n> quote")) {
      assertEquals(text, NoteDoc(text, raw = true).markdown())
    }
  }

  @Test
  fun marks_typed_in_markdown_stay_as_typed() {
    val doc = NoteDoc("plain", raw = true)
    doc.select(0, 5)
    doc.replace(0, 5, 5, " **bold**")
    assertEquals("plain **bold**", doc.markdown())
    assertEquals(1, doc.lines.size)
  }

  @Test
  fun enter_splits_a_line_and_backspace_at_the_start_joins_it_again() {
    val doc = NoteDoc("onetwo\r\nthree", raw = true)
    doc.select(0, 3)
    doc.enter()
    assertEquals("one\r\ntwo\r\nthree", doc.markdown())
    doc.backspaceAtStart(1)
    assertEquals("onetwo\r\nthree", doc.markdown())
  }

  @Test
  fun pasted_lines_become_lines() {
    val doc = NoteDoc("ab", raw = true)
    doc.replace(0, 1, 1, "1\n2\n3")
    assertEquals("a1\n2\n3b", doc.markdown())
    assertEquals(3, doc.lines.size)
  }

  @Test
  fun the_toolbar_leaves_plain_text_alone() {
    val doc = NoteDoc("words", raw = true)
    doc.select(0, 0, 5)
    doc.setHeading(1)
    assertEquals("words", doc.markdown())
  }
}
