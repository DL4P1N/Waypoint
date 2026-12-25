package io.github.dl4p1n.waypoint.core.notes

import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Lists edited in the formatted editor against the cases the PC's editor runs too (MarkdownBoxListVectorsTests.cs):
 * a line under a list item is still under it once the note is written and read again.
 */
class ListVectorsTest {
  private fun JsonObject.text(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull

  /** The lines of lists and what the editor keeps as it is, each with how deep it's shown. */
  private fun levels(doc: NoteDoc): String =
    doc.lines.map { it.info }.filter { it.kind == LineKind.Item || it.kind == LineKind.More || it.kind == LineKind.Raw }
      .joinToString(" ") { if (it.kind == LineKind.Raw) "Raw" else "${it.kind}${it.level}" }

  private fun run(doc: NoteDoc, step: JsonObject, name: String) {
    step["caret"]?.jsonArray?.let { doc.select(it[0].jsonPrimitive.int, it[1].jsonPrimitive.int) }
    step.text("type")?.let { typed ->
      for (c in typed) if (c == '\n') doc.enter() else doc.replace(doc.caret.line, doc.caret.start, doc.caret.end, c.toString())
    }
    step.text("paste")?.let { doc.replace(doc.caret.line, doc.caret.start, doc.caret.end, it) }
    when (val command = step.text("do")) {
      null -> Unit
      "number" -> doc.toggleList(ItemType.Number)
      "bullet" -> doc.toggleList(ItemType.Bullet)
      "indent" -> doc.indent(1)
      "outdent" -> doc.indent(-1)
      "soft-enter" -> doc.enter(shift = true)
      else -> error("$name: $command isn't a step")
    }
  }

  @Test
  fun every_shared_case_is_written_as_expected_and_reads_as_shown() {
    val cases = Json.parseToJsonElement(RepoFiles.text("shared/notes/list-vectors.json")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    assertTrue(cases.size >= 12, "The shared file should hold at least 12 cases, has ${cases.size}")

    for (case in cases) {
      val name = case.text("name")!!
      val doc = NoteDoc(case.text("note")!!)
      for (step in case.getValue("steps").jsonArray) run(doc, step.jsonObject, name)

      assertEquals(case.text("expected"), doc.markdown(), name)
      assertEquals(levels(doc), levels(NoteDoc(doc.markdown())), "$name: read again")
    }
  }

  @Test
  fun undo_puts_the_sub_items_back_where_they_were() {
    val note = "- Fruit\n  - Apple\n    - __Red__\n  - Pear\n- Veg"
    val doc = NoteDoc(note)
    doc.select(0, 2)

    doc.toggleList(ItemType.Number)
    assertEquals("1. Fruit\n   - Apple\n     - __Red__\n   - Pear\n- Veg", doc.markdown())

    doc.undo()
    assertEquals(note, doc.markdown())
    doc.redo()
    assertEquals("1. Fruit\n   - Apple\n     - __Red__\n   - Pear\n- Veg", doc.markdown())
  }

  @Test
  fun the_screen_is_told_which_lines_moved() {
    val doc = NoteDoc("- Fruit\n  - Apple\n  - Pear\n- Veg")
    val changed = ArrayList<IntRange>()
    doc.onChange { changed.add(it.start until it.start + it.inserted.size) }
    doc.select(0, 2)

    doc.toggleList(ItemType.Number)

    assertEquals(listOf(0..2), changed)
  }

  @Test
  fun a_line_that_is_still_under_its_item_stays_as_it_was() {
    for (note in listOf("-\ttabbed\n\t- under it", "-   wide\n    - under it", "10. ten\n    - under it", " - odd\n    - under it")) {
      val doc = NoteDoc(note)
      doc.select(0, 2)

      doc.toggleList(ItemType.Bullet)
      doc.toggleList(ItemType.Number)

      assertEquals(note.split('\n')[1], doc.markdown().split('\n')[1], note)
      assertEquals(levels(doc), levels(NoteDoc(doc.markdown())), "$note: read again")
    }
  }

  @Test
  fun a_note_with_odd_lists_that_nobody_changed_comes_back_exactly_as_it_was() {
    val notes =
      listOf(
        "- a\n  ```\n  x\n  ```\n  <div>\n  y\n  </div>\n- b\n",
        "-   wide\n\n      still its text\n    - under\nlazy\n\n        code\n-\n  - under an empty one\n",
        "-\ttab\n\t- under\n\t\t1. deeper\n\n\t\t   text\n",
        "9. nine\n   - under\n10. ten\n    - under\n\n    > quote\n",
      )
    for (note in notes) {
      assertEquals(note, NoteDoc(note).markdown(), note)
      // Typing on a line and taking it back leaves the lines under it alone.
      val doc = NoteDoc(note)
      doc.select(0, doc.lines[0].text.length)
      doc.replace(0, doc.caret.start, doc.caret.end, "x")
      doc.replace(0, doc.caret.start - 1, doc.caret.start, "")
      assertEquals(note, doc.markdown(), "$note: typed and taken back")
    }
  }
}
