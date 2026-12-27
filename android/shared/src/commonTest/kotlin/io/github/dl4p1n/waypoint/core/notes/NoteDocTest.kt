package io.github.dl4p1n.waypoint.core.notes

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.time.TimeSource

/** Editing a note the way the PC's editor does (MarkdownBoxEditingTests, PolishTests and ReviewTests). */
class NoteDocTest {
  /** Types each character as the keyboard would, Enter for a new line. */
  private fun NoteDoc.type(text: String) {
    for (c in text) {
      if (c == '\n') enter() else replace(caret.line, caret.start, caret.end, c.toString())
    }
  }

  private fun NoteDoc.atEnd() {
    select(lines.lastIndex, lines.last().text.length)
  }

  private fun NoteDoc.md() = markdown()

  @Test
  fun bold_and_italic_toggle_on_a_selection_and_save_as_markdown() {
    val doc = NoteDoc("make bold here")
    doc.select(0, 5, 9)
    doc.toggleInline(InlineMark.Bold)
    assertEquals("make **bold** here", doc.md())
    assertTrue(doc.format().bold)
    doc.toggleInline(InlineMark.Bold)
    assertEquals("make bold here", doc.md())
    doc.select(0, 0, 4)
    doc.toggleInline(InlineMark.Italic)
    assertEquals("*make* bold here", doc.md())
  }

  @Test
  fun style_commands_make_headings_lists_and_normal_text() {
    val doc = NoteDoc("alpha\nbeta")
    doc.select(0, 2)
    doc.setHeading(2)
    assertEquals("## alpha\nbeta", doc.md())
    doc.setHeading(0)
    assertEquals("alpha\nbeta", doc.md())
    doc.setHeading(1)
    assertTrue(doc.md().startsWith("# alpha"))
    doc.setHeading(3)
    assertTrue(doc.md().startsWith("### alpha"))
    doc.setHeading(0)
    doc.toggleList(ItemType.Bullet)
    assertEquals("- alpha\n\nbeta", doc.md())
    doc.toggleList(ItemType.Number)
    assertEquals("1. alpha\n\nbeta", doc.md())
    doc.toggleList(ItemType.Number)
    assertEquals("alpha\nbeta", doc.md())
  }

  @Test
  fun enter_continues_a_list_and_an_empty_item_ends_it() {
    val doc = NoteDoc("- one")
    doc.atEnd()
    doc.enter()
    doc.type("two")
    assertEquals("- one\n- two", doc.md())
    doc.enter()
    doc.enter()
    doc.type("after")
    assertEquals("- one\n- two\n\nafter", doc.md())
  }

  @Test
  fun enter_in_a_checklist_makes_another_unchecked_box() {
    val doc = NoteDoc("- [x] done")
    doc.atEnd()
    doc.enter()
    doc.type("next")
    assertEquals("- [x] done\n- [ ] next", doc.md())
  }

  @Test
  fun indent_and_outdent_and_backspace_takes_the_bullet_first() {
    val doc = NoteDoc("- one\n- two")
    doc.select(1, 3)
    doc.indent(1)
    assertEquals("- one\n  - two", doc.md())
    doc.indent(-1)
    assertEquals("- one\n- two", doc.md())
    doc.select(1, 0)
    doc.backspaceAtStart(1)
    assertEquals("- one\n\ntwo", doc.md())
  }

  @Test
  fun typing_the_usual_marks_formats_as_you_go() {
    val doc = NoteDoc("")
    doc.type("# Big")
    assertEquals("# Big", doc.md())
    doc.enter()
    doc.type("- item")
    assertEquals("# Big\n- item", doc.md())
    doc.enter()
    doc.enter()
    doc.type("1. first")
    assertTrue(doc.md().endsWith("1. first"))
    doc.enter()
    doc.enter()
    doc.type("[] todo")
    assertTrue(doc.md().endsWith("- [ ] todo"))
    doc.enter()
    doc.enter()
    doc.type("a **bold**")
    assertTrue(doc.md().endsWith("a **bold**"))
    assertEquals(listOf(Segment("a "), Segment("bold", InlineStyle(bold = true))), doc.lines.last().segments)
    assertFalse(doc.lines.joinToString("\n") { it.text }.contains("**"))
  }

  @Test
  fun one_undo_takes_back_a_typing_burst_and_redo_puts_it_back() {
    val doc = NoteDoc("start")
    doc.atEnd()
    doc.type(" one two three")
    assertEquals("start one two three", doc.md())
    doc.undo()
    assertEquals("start", doc.md())
    doc.redo()
    assertEquals("start one two three", doc.md())
    doc.toggleList(ItemType.Number)
    assertEquals("1. start one two three", doc.md())
    doc.undo()
    assertEquals("start one two three", doc.md())
  }

  @Test
  fun ticking_a_checklist_box_keeps_a_table_beside_it_whole() {
    val doc = NoteDoc("- [ ] a\n\n| A | B |\n| - | - |\n| 1 | 2 |\n\nend")
    doc.toggleCheck(0)
    assertTrue(doc.md().startsWith("- [x] a"))
    assertTrue(doc.md().contains("| A | B |\n| - | - |\n| 1 | 2 |"))
    assertTrue(doc.md().endsWith("end"))
    doc.toggleCheck(0)
    assertEquals("- [ ] a\n\n| A | B |\n| - | - |\n| 1 | 2 |\n\nend", doc.md())
  }

  @Test
  fun a_link_is_made_of_the_selection_and_only_from_a_safe_address() {
    val doc = NoteDoc("read the docs now")
    doc.select(0, 9, 13)
    doc.setLink("example.com/docs")
    assertEquals("read the [docs](https://example.com/docs) now", doc.md())
    assertEquals("read the docs now", doc.lines[0].text)

    doc.select(0, 11)
    assertTrue(doc.format().link)
    assertEquals("https://example.com/docs", doc.linkAtCaret())
    doc.setLink("")
    assertEquals("read the docs now", doc.md())

    doc.select(0, 9, 13)
    doc.setLink("javascript:alert(1)")
    assertFalse(doc.md().contains("javascript"))
  }

  @Test
  fun code_strikethrough_and_underline_save_as_markdown_and_round_trip() {
    val doc = NoteDoc("one two three four")
    doc.select(0, 0, 3)
    doc.toggleInline(InlineMark.Code)
    doc.select(0, 4, 7)
    doc.toggleInline(InlineMark.Strike)
    doc.select(0, 8, 13)
    doc.toggleInline(InlineMark.Underline)
    assertEquals("`one` ~~two~~ <u>three</u> four", doc.md())
    val again = NoteDoc(doc.md())
    assertEquals(doc.md(), again.md())
    assertEquals(Segment("one", InlineStyle(code = true)), again.lines[0].segments[0])
  }

  @Test
  fun nested_lists_checklists_and_quotes_are_made_with_commands_and_typing() {
    val doc = NoteDoc("")
    doc.type("- a")
    doc.enter()
    doc.indent(1)
    doc.type("b")
    doc.enter()
    doc.indent(1)
    doc.type("c")
    doc.enter()
    doc.indent(-1)
    doc.indent(-1)
    doc.type("d")
    assertEquals("- a\n  - b\n    - c\n- d", doc.md())
    doc.toggleList(ItemType.Task)
    assertTrue(doc.md().endsWith("- [ ] d"))
    doc.enter()
    doc.enter()
    doc.type("> quoted")
    assertTrue(doc.md().endsWith("> quoted"))
    assertEquals(LineKind.Quote, doc.lines.last().info.kind)
  }

  @Test
  fun typing_star_space_and_the_other_marks_formats() {
    val doc = NoteDoc("")
    doc.type("* item")
    assertEquals("- item", doc.md())
    doc.enter()
    doc.enter()
    doc.type("an *emphasised*")
    assertEquals("- item\n\nan *emphasised*", doc.md())
    doc.enter()
    doc.type("~~gone~~")
    doc.enter()
    doc.type("`code`")
    assertTrue(doc.md().endsWith("an *emphasised*\n~~gone~~\n`code`"))
    assertFalse(doc.lines.joinToString("") { it.text }.contains("*"))
  }

  @Test
  fun a_space_typed_formats_the_line_it_starts() {
    for ((typed, markdown) in listOf("# Week 9" to "# Week 9", "- milk" to "- milk", "1. first" to "1. first", "> quoted" to "> quoted", "[] call" to "- [ ] call")) {
      val doc = NoteDoc("")
      doc.type(typed)
      assertEquals(markdown, doc.md())
    }
  }

  @Test
  fun a_space_typed_in_plain_text_is_typed_as_a_space() {
    val doc = NoteDoc("")
    doc.type("two words # ok")
    assertEquals("two words # ok", doc.md())
  }

  @Test
  fun undo_right_after_a_typing_shortcut_gives_back_the_typed_marks_with_the_caret_after_them() {
    for ((typed, expected) in listOf("- " to "\\- x", "## " to "\\## x", "1. " to "1\\. x")) {
      val doc = NoteDoc("")
      doc.type(typed)
      doc.undo()
      assertEquals(typed, doc.lines[0].text)
      doc.type("x")
      assertEquals(expected, doc.md())
    }
  }

  @Test
  fun undo_of_a_command_puts_the_caret_back_where_it_was_before_the_command() {
    val doc = NoteDoc("- one two")
    doc.select(0, 3)
    doc.toggleList(ItemType.Bullet)
    assertEquals("one two", doc.md())
    doc.undo()
    doc.type("!")
    assertEquals("- one! two", doc.md())
  }

  @Test
  fun editing_a_numbered_list_keeps_the_numbers_of_a_list_after_it() {
    val doc = NoteDoc("1) one\n2) two\n\n5. five\n6. six")
    doc.select(1, 3)
    doc.type("!")
    assertEquals("1) one\n2) two!\n\n5. five\n6. six", doc.md())
    assertEquals(listOf(1, 2, 0, 5, 6), doc.lines.indices.map { if (doc.lines[it].info.kind == LineKind.Item) doc.shownNumber(it) else 0 })
  }

  @Test
  fun pasting_lines_into_a_list_item_makes_each_one_an_item() {
    val doc = NoteDoc("1. abc\n2. def")
    doc.select(0, 1)
    doc.replace(0, 1, 1, "one\ntwo\n\nthree")
    assertEquals("1. aone\n2. two\n3. threebc\n4. def", doc.md())
  }

  @Test
  fun pasting_lines_into_a_quote_keeps_them_in_the_quote() {
    val doc = NoteDoc("> abc")
    doc.select(0, 3)
    doc.replace(0, 3, 3, "one\ntwo")
    assertEquals("> abcone\n> two", doc.md())
  }

  @Test
  fun clear_formatting_takes_the_marks_off_and_keeps_links_and_headings() {
    val note = "## A **bold** *it* [<u>link</u>](https://example.com) `code` ~~x~~"
    val doc = NoteDoc(note)
    doc.select(0, 0, doc.lines[0].text.length)
    doc.clearFormatting()
    assertEquals("## A bold it [link](https://example.com) code x", doc.md())
    doc.undo()
    assertEquals(note, doc.md())
    doc.select(0, 2, 6)
    doc.clearFormatting()
    assertEquals("## A bold *it* [<u>link</u>](https://example.com) `code` ~~x~~", doc.md())
  }

  @Test
  fun a_line_typed_under_a_table_or_html_stays_its_own_line() {
    for (note in listOf("| t |\n| - |\n| 1 |", "<div>\nhtml\n</div>")) {
      val doc = NoteDoc(note)
      val line = doc.lineAtEnd()
      doc.select(line, 0)
      doc.type("after")
      assertEquals(note + "\n\nafter", doc.md())
      val again = NoteDoc(doc.md())
      assertEquals(LineKind.Raw, again.lines.first().info.kind)
      assertEquals("after", again.lines.last().text)
    }
  }

  @Test
  fun backspace_at_the_start_of_a_line_inside_a_list_item_joins_it_to_the_line_above() {
    val doc = NoteDoc("- a\n- b\n  more")
    doc.backspaceAtStart(2)
    doc.type("!")
    assertEquals("- a\n- b!more", doc.md())
  }

  @Test
  fun backspace_on_a_line_of_a_list_item_under_an_empty_line_takes_only_the_empty_line() {
    val doc = NoteDoc("- item\n\n  more")
    doc.backspaceAtStart(2)
    assertEquals("- item\n  more", doc.md())
  }

  @Test
  fun backspace_at_the_start_of_a_plain_line_joins_it_and_undo_splits_it_again() {
    val doc = NoteDoc("one\ntwo")
    doc.backspaceAtStart(1)
    assertEquals("onetwo", doc.md())
    assertEquals(Caret(0, 3), doc.caret)
    doc.undo()
    assertEquals("one\ntwo", doc.md())
  }

  @Test
  fun underline_comes_off_underlined_link_text_and_the_toolbar_shows_it() {
    val doc = NoteDoc("[<u>link</u>](https://example.com) and [plain](https://example.com)")
    doc.select(0, 2)
    assertTrue(doc.format().underline)
    doc.select(0, 12)
    assertFalse(doc.format().underline)
    doc.select(0, 0, 4)
    doc.toggleInline(InlineMark.Underline)
    assertEquals("[link](https://example.com) and [plain](https://example.com)", doc.md())
  }

  @Test
  fun the_caret_has_the_formatting_of_the_character_before_it_and_typing_continues_it() {
    val cases =
      listOf(
        listOf("Some **bold** text", 9, InlineMark.Bold, true, "Some **bolder** text"),
        listOf("Some *slanted* text", 12, InlineMark.Italic, true, "Some *slanteder* text"),
        listOf("Some <u>lined</u> text", 10, InlineMark.Underline, true, "Some <u>lineder</u> text"),
        listOf("Some ~~gone~~ text", 9, InlineMark.Strike, true, "Some ~~goneer~~ text"),
        listOf("plain **bold**", 6, InlineMark.Bold, false, "plain er**bold**"),
        listOf("**Bold** start", 0, InlineMark.Bold, true, "**erBold** start"),
        listOf("plain **bold**", 0, InlineMark.Bold, false, "erplain **bold**"),
      )
    for ((note, column, mark, on, typed) in cases) {
      val doc = NoteDoc(note as String)
      doc.select(0, column as Int)
      val format = doc.format()
      val shown =
        when (mark as InlineMark) {
          InlineMark.Bold -> format.bold
          InlineMark.Italic -> format.italic
          InlineMark.Underline -> format.underline
          InlineMark.Strike -> format.strike
          InlineMark.Code -> format.code
        }
      assertEquals(on, shown, note)
      doc.type("er")
      assertEquals(typed, doc.md())
    }
  }

  @Test
  fun a_typed_bold_shortcut_still_goes_back_to_plain_and_a_new_line_after_bold_starts_plain() {
    val doc = NoteDoc("")
    doc.type("**bold**")
    assertFalse(doc.format().bold)
    doc.type(" more")
    assertEquals("**bold** more", doc.md())

    val again = NoteDoc("**bold**")
    again.atEnd()
    assertTrue(again.format().bold)
    again.type("\nnext")
    assertEquals("**bold**\nnext", again.md())
  }

  @Test
  fun bold_with_nothing_selected_makes_the_next_typing_bold_after_plain_or_bold_text() {
    val doc = NoteDoc("plain **bold**")
    doc.select(0, 6)
    doc.toggleInline(InlineMark.Bold)
    assertTrue(doc.format().bold)
    doc.type("x")
    assertEquals("plain **xbold**", doc.md())
    doc.atEnd()
    doc.toggleInline(InlineMark.Bold)
    assertFalse(doc.format().bold)
    doc.type("y")
    assertEquals("plain **xbold**y", doc.md())
  }

  @Test
  fun right_after_a_link_typing_is_not_part_of_the_link() {
    val doc = NoteDoc("see [docs](https://example.com) now")
    doc.select(0, 8)
    doc.type("!")
    assertEquals("see [docs](https://example.com)! now", doc.md())
  }

  @Test
  fun enter_at_the_start_of_a_heading_leaves_a_normal_line_above_it() {
    val doc = NoteDoc("# Title")
    doc.select(0, 0)
    doc.enter()
    doc.select(0, 0)
    doc.type("above")
    assertEquals("above\n# Title", doc.md())
  }

  @Test
  fun enter_in_code_makes_a_new_line_of_code_and_twice_at_the_end_leaves_it() {
    val doc = NoteDoc("```\nx\n```")
    val code = doc.lines[0]
    assertEquals("x", code.text)
    doc.replace(0, 1, 1, "\n")
    doc.replace(0, 2, 2, "y")
    assertEquals("```\nx\ny\n```", doc.md())
    doc.replace(0, 3, 3, "\n")
    doc.replace(0, 4, 4, "\n")
    doc.type("after")
    assertEquals("```\nx\ny\n```\nafter", doc.md())
  }

  @Test
  fun a_rule_above_goes_with_backspace_and_a_table_above_stays() {
    val doc = NoteDoc("one\n\n---\n\ntwo")
    val two = doc.lines.indexOfFirst { it.text == "two" }
    doc.backspaceAtStart(two)
    doc.backspaceAtStart(doc.lines.indexOfFirst { it.text == "two" })
    assertFalse(doc.md().contains("---"))

    val table = NoteDoc("| t |\n| - |\n| 1 |\nafter")
    table.backspaceAtStart(1)
    assertEquals("| t |\n| - |\n| 1 |\nafter", table.md())
  }

  @Test
  fun a_pc_note_with_windows_line_endings_keeps_them_for_new_lines() {
    val doc = NoteDoc("- one\r\n- two\r\n")
    doc.select(1, 3)
    doc.enter()
    doc.type("three")
    assertEquals("- one\r\n- two\r\n- three\r\n", doc.md())
  }

  @Test
  fun web_addresses_get_a_scheme_and_only_safe_ones_are_links() {
    assertEquals("https://example.com/docs", NoteDoc.webAddress("example.com/docs"))
    assertEquals("mailto:me@example.com", NoteDoc.webAddress("me@example.com"))
    assertEquals("https://example.com", NoteDoc.webAddress(" https://example.com "))
    assertTrue(NoteDoc.isSafeLink("https://example.com"))
    assertTrue(NoteDoc.isSafeLink("mailto:me@example.com"))
    assertFalse(NoteDoc.isSafeLink("javascript:alert(1)"))
    assertFalse(NoteDoc.isSafeLink("file:///C:/a.pdf"))
  }

  /** The PC's check (A_big_transcript_note_stays_quick_to_edit): a key on a 10,000 line note writes only its line. */
  @Test
  fun a_big_transcript_note_stays_quick_to_edit() {
    fun two(value: Int) = value.toString().padStart(2, '0')
    fun transcript(count: Int) =
      (0 until count).joinToString("\r\n") { i ->
        "[${two(i / 3600)}:${two(i / 60 % 60)}:${two(i % 60)}] This is line $i of the lecture, about **cells** and membranes."
      }
    val small = NoteDoc(transcript(100))
    val big = NoteDoc(transcript(10_000))
    for (doc in listOf(small, big)) {
      doc.atEnd()
      repeat(10) { doc.type("x") }
      doc.markdown()
    }
    val typed = 41
    val writtenBefore = big.linesWritten
    val smallCost = ArrayList<Long>()
    val bigCost = ArrayList<Long>()
    repeat(typed) {
      var start = TimeSource.Monotonic.markNow()
      small.type("x")
      small.markdown()
      smallCost.add(start.elapsedNow().inWholeNanoseconds)
      start = TimeSource.Monotonic.markNow()
      big.type("x")
      big.markdown()
      bigCost.add(start.elapsedNow().inWholeNanoseconds)
    }
    fun median(values: List<Long>) = values.sorted()[values.size / 2]
    val written = (big.linesWritten - writtenBefore) / typed.toDouble()
    assertTrue(big.markdown().endsWith("x".repeat(typed + 10)))
    // A key writes again only the line it's on. Reading the whole note again for each key would write all 10,000.
    assertTrue(written <= 2, "Typing wrote $written lines a key on a 10,000 line note")
    // Only a loose check that nothing is badly slow, wide enough for a busy machine.
    assertTrue(median(bigCost) < 200_000_000, "Typing and saving took ${median(bigCost) / 1e6} ms a key on a 10,000 line note")
  }

  @Test
  fun the_iphone_keyboards_curly_quotes_and_long_dash_stay_as_typed_in_code_and_in_show_markdown() {
    // Prose keeps the keyboard's quotes and dashes.
    val prose = NoteDoc("")
    prose.type("Mom\u2019s list -")
    prose.replace(0, 11, 12, "\u2014")
    assertEquals("Mom\u2019s list \u2014", prose.md())

    // Hyphens on a line of their own are a rule in the making: the keyboard's long dash is the two that were typed.
    val rule = NoteDoc("above\n\n")
    rule.atEnd()
    rule.type("-")
    rule.replace(rule.caret.line, 0, 1, "\u2014")
    rule.type("-")
    assertEquals("---", rule.lines.last().text)

    val code = NoteDoc("```\nx\n```")
    val block = code.lines.indexOfFirst { it.info.kind == LineKind.Code }
    code.select(block, 1)
    code.type(" = \u201Ca\u2019s\u201D -")
    code.replace(block, code.caret.start - 1, code.caret.start, "\u2014")
    assertEquals("```\nx = \"a's\" --\n```", code.md())

    val inline = NoteDoc("say `it`")
    inline.select(0, 6)
    inline.type("\u2019")
    assertEquals("say `it'`", inline.md())

    val raw = NoteDoc("", raw = true)
    raw.type("[a](b \u201Cc\u201D)")
    assertEquals("[a](b \"c\")", raw.md())

    // A paste is left alone, even in Show Markdown.
    val pasted = NoteDoc("", raw = true)
    pasted.replace(0, 0, 0, "\u201Cquoted\u201D \u2014 pasted")
    assertEquals("\u201Cquoted\u201D \u2014 pasted", pasted.md())
  }
}
