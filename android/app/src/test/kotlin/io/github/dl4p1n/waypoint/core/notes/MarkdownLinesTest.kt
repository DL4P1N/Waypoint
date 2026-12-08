package io.github.dl4p1n.waypoint.core.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading notes as editor lines and writing them back, with the PC's corpus of notes (MarkdownBoxTests.cs). */
class MarkdownLinesTest {
  companion object {
    val corpus =
      listOf(
        "Lecture 4: Enzymes\n\nEnzymes lower the **activation energy** of a reaction.\n\n## Key terms\n\n- Substrate\n- Active site\n  - Induced fit\n  - Lock and key\n- Cofactor\n\n1. Bind\n2. React\n3. Release\n",
        "# Groceries\n\n- [ ] milk\n- [x] eggs\n- [ ] bread\n  - [ ] rye\n",
        "> The only way out is through.\n\nA plain line after a quote.\n",
        "Some *italic*, some **bold**, some ~~gone~~, some `code`, and a [link](https://example.com/a?b=1&c=2).\n",
        "Text with a trailing double space  \nnext line in the same paragraph\n",
        "| Term | Meaning |\n| --- | --- |\n| ATP | energy |\n| ADP | less energy |\n\nAfter the table.\n",
        "```csharp\nvar x = 1;\n\nConsole.WriteLine(x);\n```\n\nAfter the code.\n",
        "Before.\n\n---\n\nAfter the rule.\n",
        "<details>\n<summary>More</summary>\n\nHidden text.\n\n</details>\n\nVisible.\n",
        "A claim.[^1]\n\n[^1]: The footnote text.\n",
        "# Practice\n\n1. What is osmosis?\n\n> **Answer:** Water moving across a membrane.\n\n2. Name two organelles.\n",
        "## Transcript\n\n[00:00:04] Welcome everyone to the first lecture.\n[00:00:19] Today we talk about cells.\n[00:01:02] First, the membrane.\n",
        "**[0:12]** She said the exam covers chapters 1 to 4.\n\n**[0:48]** Office hours move to Thursday.\n",
        "Notes\n\n## Sources\n\n- lecture-4.m4a\n- slides.pdf\n\nWritten from the files above.\n",
        "Line one\nLine two\nLine three\n",
        "Line one\r\n\r\nLine two\r\n- item\r\n- item two\r\n",
        "* star bullet\n* another\n\n+ plus bullet\n+ more\n",
        "1) paren list\n2) second\n\n5. starts at five\n6. six\n",
        "Escapes: 1\\. not a list, \\# not a heading, 2 \\* 3 \\* 4, snake_case_name, a_b_c\n",
        "Auto link <https://example.com> and bare https://example.com/x_y_z ok\n",
        "Heading *with* **marks**\n=========\n\nSetext two\n---------\n",
        "- item\n\n  second paragraph of the item\n- next\n",
        "    indented code block\n    more\n\nnormal\n",
        "![diagram](a.png) and a line\n",
        "Ends without a newline",
        "\n\n\nLeading blanks and many\n\n\n\nin between\n",
        "Tabs\there and trailing spaces   \n",
        "<u>underlined</u> and normal and **<u>both</u>**\n",
        "- [ ] task with **bold** and a [link](https://example.com)\n- [x] done `code`\n",
        "1. one\n   - nested bullet\n     1. deep number\n2. two\n",
        "",
      )

    val oddNotes =
      listOf(
        "a\r\nb\nc\r\n",
        "a\rb\r\nc",
        "1) one\n2) two\n\n5. five\n6. six\n",
        "﻿# Title\n",
        "  # indented heading\n",
        "# Closed heading ##\n",
        "#\n",
        "-\n",
        "1.\n",
        ">\n",
        "```\nunclosed code\n",
        "~~~\nx\n~~~~\n",
        "<!-- a comment -->\n\ntext\n",
        "***\n- - -\n___\n",
        "a\\\nb\n",
        "&nbsp;&amp; &copy;\n",
        "line with nbsp here\n",
        "\t- tab bullet\n",
        "- a\n- b\n\n\n- c\n",
        "[a]: https://example.com\n\nsee [a] and [b][a]\n",
        "Text\n- list right after text\n",
        "> quote\ncontinued lazily\n",
        "> - list in quote\n",
        "- item\n  > quote in item\n",
        "<div>\nhtml block\n</div>\n",
        "Inline <span>html</span> here\n",
        "A [<u>underlined link</u>](https://example.com) and [**bold link**](https://example.com/b)\n",
        "*a\nb*\n",
        "\\# not heading\n\\- not bullet\n",
        "- [ ] \n- [x]\n",
        "    \n\t\n",
        "word\u0000null\n",
        "Emoji 😀 and ä é 中文\n",
        "Very long line " + "x".repeat(5000) + "\n",
      )
  }

  private fun kinds(text: String) = MarkdownLines.parse(text).blocks.map { it.info.kind }

  @Test
  fun a_note_nobody_changed_comes_back_exactly_as_it_was() {
    // A list numbered 1, 1, 1 shows 1, 2, 3 but is only written that way once it's edited.
    for (note in corpus + oddNotes + "1. a\n1. b\n1. c\n") assertEquals(note, NoteDoc(note).markdown())
  }

  @Test
  fun a_note_nobody_changed_is_never_written_again() {
    for (note in corpus + oddNotes) {
      val doc = NoteDoc(note)
      doc.markdown()
      assertEquals("Lines written for: $note", 0L, doc.linesWritten)
    }
  }

  /** The meaning of a note: each line's kind and formatting, without blank lines or how the marks were written. */
  private fun meaning(text: String): List<String> =
    MarkdownLines.parse(text).blocks
      .filterNot { it.info.kind == LineKind.Text && it.segments.isEmpty() }
      .map { block ->
        val info = block.info
        when (info.kind) {
          LineKind.Raw, LineKind.Rule -> "${info.kind}"
          LineKind.Code -> "Code:${block.text}"
          else -> "${info.kind}|${info.level}|${if (info.kind == LineKind.Item) "${info.type}|${info.checked}" else ""}|${block.segments}"
        }
      }

  @Test
  fun writing_every_line_again_means_the_same_markdown_and_settles() {
    for (note in corpus + oddNotes) {
      val again = MarkdownLines.rewrite(note)
      assertEquals("Meaning of: $note", meaning(note), meaning(again))
      assertEquals("Settles: $note", again, MarkdownLines.rewrite(again))
    }
  }

  @Test
  fun typing_a_letter_and_deleting_it_on_any_line_leaves_the_note_as_it_was() {
    for (note in corpus + oddNotes) {
      val doc = NoteDoc(note)
      for (i in doc.lines.indices) {
        val line = doc.lines[i]
        if (!line.info.kind.isTextLike) continue
        val end = line.text.length
        doc.select(i, end)
        doc.replace(i, end, end, "x")
        doc.replace(i, end, end + 1, "")
        assertEquals("Line $i of: $note", note, doc.markdown())
      }
    }
  }

  @Test
  fun headings_bold_and_lists_read_as_formatting_without_their_marks() {
    val blocks = MarkdownLines.parse("# Week 9\nSome **bold** and *slanted*\n- [x] done\n1. first").blocks
    assertEquals(listOf(LineKind.Heading, LineKind.Text, LineKind.Item, LineKind.Item), blocks.map { it.info.kind })
    assertEquals("Week 9", blocks[0].segments.joinToString("") { it.text })
    assertEquals(
      listOf(Segment("Some "), Segment("bold", InlineStyle(bold = true)), Segment(" and "), Segment("slanted", InlineStyle(italic = true))),
      blocks[1].segments,
    )
    assertEquals(ItemType.Task, blocks[2].info.type)
    assertTrue(blocks[2].info.checked)
    assertEquals("done", blocks[2].segments.single().text)
    assertEquals(ItemType.Number, blocks[3].info.type)
  }

  @Test
  fun links_code_strike_and_underline_read_as_formatting() {
    val segments = MarkdownLines.parse("a [docs](https://example.com \"Docs\") `x` ~~y~~ <u>z</u> https://example.com/b").blocks[0].segments
    assertEquals(
      listOf(
        Segment("a "),
        Segment("docs", InlineStyle(link = "https://example.com", title = "Docs")),
        Segment(" "),
        Segment("x", InlineStyle(code = true)),
        Segment(" "),
        Segment("y", InlineStyle(strike = true)),
        Segment(" "),
        Segment("z", InlineStyle(underline = true)),
        Segment(" "),
        Segment("https://example.com/b", InlineStyle(link = "https://example.com/b")),
      ),
      segments,
    )
  }

  @Test
  fun what_the_editor_cant_format_is_kept_as_its_markdown() {
    assertEquals(listOf(LineKind.Raw, LineKind.Text, LineKind.Text), kinds("| a | b |\n| - | - |\n\nafter"))
    val image = MarkdownLines.parse("![diagram](a.png) and a line").blocks[0]
    assertTrue(image.info.verbatim)
    assertEquals("![diagram](a.png) and a line", image.segments.single().text)
    val across = MarkdownLines.parse("*a\nb*").blocks
    assertTrue(across.all { it.info.verbatim })
  }

  @Test
  fun a_blank_line_markdown_needs_is_hidden_and_written_back() {
    val blocks = MarkdownLines.parse("- milk\n\nbuy before noon").blocks
    assertEquals(listOf(LineKind.Item, LineKind.Text), blocks.map { it.info.kind })
    val doc = NoteDoc("- milk\n\nbuy before noon")
    doc.select(1, 15)
    doc.replace(1, 15, 15, "!")
    assertEquals("- milk\n\nbuy before noon!", doc.markdown())
  }

  @Test
  fun escapes_go_only_where_marks_would_format() {
    assertEquals("5 * 3 and snake_case", MarkdownLines.writeInlines(listOf(Segment("5 * 3 and snake_case")), false, MarkdownLines.LineStart.Text))
    assertEquals("\\# not a heading \\*\\*at all\\*\\*", MarkdownLines.writeInlines(listOf(Segment("# not a heading **at all**")), false, MarkdownLines.LineStart.Text))
    assertEquals("1\\. not a list", MarkdownLines.writeInlines(listOf(Segment("1. not a list")), false, MarkdownLines.LineStart.Text))
    assertEquals("**bold** text", MarkdownLines.writeInlines(listOf(Segment("bold", InlineStyle(bold = true)), Segment(" text")), false, MarkdownLines.LineStart.Text))
    assertEquals("a **bold** b", MarkdownLines.writeInlines(listOf(Segment("a"), Segment(" bold ", InlineStyle(bold = true)), Segment("b")), false, MarkdownLines.LineStart.Text))
  }
}
