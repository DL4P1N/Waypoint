package io.github.dl4p1n.waypoint.core.notes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An edit changes what it was made on, and never the text around it, as the PC's MarkdownBoxUntouchedTests: Enter or
 * a paste at the start of a line leaves that line what it was, and a note with link definitions keeps every line
 * nobody typed on. Made-up notes.
 */
class NoteDocUntouchedTest {
  private fun NoteDoc.type(text: String) {
    for (c in text) {
      if (c == '\n') enter() else replace(caret.line, caret.start, caret.end, c.toString())
    }
  }

  private fun NoteDoc.paste(text: String) = replace(caret.line, caret.start, caret.end, text)

  @Test
  fun enter_at_the_start_of_a_ticked_item_adds_an_open_one_above_and_leaves_it_ticked() {
    val doc = NoteDoc("- [x] pay __rent__\n- [ ] call bank")
    doc.select(0, 0)

    doc.enter()
    assertEquals(listOf(false, true, false), doc.lines.map { it.info.checked })
    assertEquals(listOf("", "pay rent", "call bank"), doc.lines.map { it.text })
    // The caret stays with the text, and nobody has typed on the ticked line, so it's written as it was.
    assertEquals(Caret(1, 0), doc.caret)
    assertTrue(doc.markdown().endsWith("\n- [x] pay __rent__\n- [ ] call bank"), doc.markdown())

    doc.select(0, 0)
    doc.type("new")
    assertEquals("- [ ] new\n- [x] pay __rent__\n- [ ] call bank", doc.markdown())

    doc.undo()
    doc.undo()
    assertEquals("- [x] pay __rent__\n- [ ] call bank", doc.markdown())
  }

  @Test
  fun enter_or_a_paste_at_the_start_of_a_line_leaves_the_line_as_it_was_written() {
    for (line in listOf("pay __rent__", "> pay __rent__", "-   pay __rent__", "## pay __rent__", "- [x] pay __rent__")) {
      val entered = NoteDoc(line)
      entered.select(0, 0)
      entered.enter()
      assertEquals(2, entered.lines.size, line)
      assertTrue(entered.markdown().endsWith("\n$line"), "$line: Enter gave ${entered.markdown()}")

      val pasted = NoteDoc(line)
      pasted.select(0, 0)
      pasted.paste("one\ntwo\n")
      assertEquals(listOf("one", "two", "pay rent"), pasted.lines.map { it.text }, line)
      assertTrue(pasted.markdown().endsWith("\n$line"), "$line: a paste gave ${pasted.markdown()}")
    }
  }

  @Test
  fun shift_enter_and_enter_inside_a_ticked_item_leave_its_first_part_ticked() {
    val split = NoteDoc("- [x] payrent")
    split.select(0, 3)
    split.enter()
    assertEquals("- [x] pay\n- [ ] rent", split.markdown())

    val soft = NoteDoc("- [x] payrent")
    soft.select(0, 3)
    soft.enter(shift = true)
    assertEquals("- [x] pay\n  rent", soft.markdown())

    // Shift+Enter at the very start still makes a line under the item's marker, so the tick stays where it is.
    val start = NoteDoc("- [x] pay rent")
    start.select(0, 0)
    start.enter(shift = true)
    assertEquals(listOf(LineKind.Item, LineKind.More), start.lines.map { it.info.kind })
    assertTrue(start.lines[0].info.checked)
  }

  @Test
  fun pasting_lines_at_the_start_of_a_ticked_item_leaves_it_ticked() {
    fun after(pasted: String): NoteDoc {
      val doc = NoteDoc("- [ ] first\n- [x] pay rent\n- [ ] call bank")
      doc.select(1, 0)
      doc.paste(pasted)
      return doc
    }

    val two = after("one\ntwo")
    assertEquals("- [ ] first\n- [ ] one\n- [x] twopay rent\n- [ ] call bank", two.markdown())
    assertEquals(Caret(2, 3), two.caret)
    two.undo()
    assertEquals("- [ ] first\n- [x] pay rent\n- [ ] call bank", two.markdown())

    // Empty lines aren't items, and a paste that ends with a new line puts nothing in front of the task's text.
    assertEquals("- [ ] first\n- [ ] one\n- [ ] two\n- [x] pay rent\n- [ ] call bank", after("one\n\ntwo\n").markdown())
    assertEquals("- [ ] first\n- [x] pay rent\n- [ ] call bank", after("\n\n").markdown())
  }

  @Test
  fun pasting_over_the_start_of_a_ticked_item_leaves_the_rest_ticked() {
    val doc = NoteDoc("- [x] pay rent")
    doc.select(0, 0, 4)

    doc.paste("one\ntwo ")

    assertEquals("- [ ] one\n- [x] two rent", doc.markdown())
  }

  @Test
  fun a_paste_in_the_middle_of_a_ticked_item_still_splits_it_there() {
    val doc = NoteDoc("- [x] payrent")
    doc.select(0, 3)

    doc.paste("one\ntwo")

    assertEquals("- [x] payone\n- [ ] tworent", doc.markdown())
  }

  private val withLinkDefinitions =
    listOf(
      "| Term | Link |\n| --- | --- |\n| ATP | [wiki][1] |\n\nSome text.\n\n[1]: https://example.com/atp\n",
      "```\nvar first = 1;\nvar second = 2;\nvar third = 3;\n```\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n",
      "<!--\na comment that goes on\nfor more than a line\n-->\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n",
      "A longer setext title\n=====================\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n[2]: https://example.com/more \"More\"\n",
      "# Title\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n",
      "- one\n- [1]: https://example.com/docs\n- see [it][1]\n",
      "- one\n\n  [1]: https://example.com/docs\n- see [it][1]\n",
      "> [1]: https://example.com/docs\n\nsee [it][1]\n",
      "[1]: https://example.com/docs\nText right under it, see [it][1]\n",
      "Text\n\n[1]:\n  https://example.com/docs\n  \"A title\"\n\nsee [it][1]\n",
    )

  @Test
  fun a_note_with_link_definitions_comes_back_as_it_was() {
    for (note in withLinkDefinitions) assertEquals(note, NoteDoc(note).markdown(), note)
  }

  /** What's typed is on one line, and every other line is exactly as it was loaded (the PC's test of the same name). */
  @Test
  fun typing_on_a_line_of_a_note_with_link_definitions_leaves_every_other_line_as_it_was() {
    for (note in withLinkDefinitions) {
      val before = note.split('\n')
      val count = NoteDoc(note).lines.size
      for (line in 0 until count) {
        val doc = NoteDoc(note)
        if (!doc.lines[line].info.kind.isTextLike) continue
        doc.select(line, doc.lines[line].text.length)
        doc.type("x")

        // A line typed right against another block can get the blank line Markdown needs between them.
        val after = doc.markdown().split('\n')
        val same = before.zip(after).takeWhile { it.first == it.second }.size
        val rest = before.drop(same + 1)
        assertEquals(rest, after.takeLast(rest.size), "$note: typed on line $line gave ${doc.markdown()}")
        assertTrue(after.size - before.size in 0..2, "$note: typed on line $line gave ${doc.markdown()}")
      }
    }
  }

  @Test
  fun a_title_above_link_definitions_is_still_a_title() {
    val doc = NoteDoc("# Title\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n")

    assertEquals(LineKind.Heading, doc.lines[0].info.kind)
    doc.select(0, 5)
    doc.type("!")
    assertEquals("# Title!\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n", doc.markdown())
  }

  @Test
  fun a_list_item_holding_only_a_link_definition_keeps_it_when_the_list_is_typed_in() {
    val doc = NoteDoc("- one\n- [1]: https://example.com/docs")
    doc.select(0, 3)

    doc.type("x")

    assertTrue("- [1]: https://example.com/docs" in doc.markdown().split('\n'), doc.markdown())
  }
}
