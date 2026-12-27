package io.github.dl4p1n.waypoint.core.notes

import kotlin.test.assertEquals
import kotlin.test.Test

/** The line under a note's title, its saved title, and the PC's typed-mark repair (NoteListingTests, TypedMarkRepairTests). */
class NoteListingTest {
  @Test
  fun a_line_reads_as_its_words() {
    val cases =
      listOf(
        "\\# Week 9" to "# Week 9",
        "1\\. not a list" to "1. not a list",
        "2 \\* 3 \\* 4" to "2 * 3 * 4",
        "Some **bold**, *slanted*, ~~gone~~ and `code`" to "Some bold, slanted, gone and code",
        "see [the docs](https://example.com/a) and ![a diagram](a.png)" to "see the docs and a diagram",
        "<u>lined</u> words" to "lined words",
        "snake_case_name and a * b" to "snake_case_name and a * b",
        "a \\*\\*not bold\\*\\* line" to "a **not bold** line",
        "**Due Friday** read chapter 4" to "Due Friday read chapter 4",
        "*Slanted* start" to "Slanted start",
        "-5 degrees tonight" to "-5 degrees tonight",
        "#hashtag not a heading" to "#hashtag not a heading",
        "> - [x] quoted done item" to "quoted done item",
        "12) twelfth" to "twelfth",
        "2**3**4 is 2 to the 3 to the 4" to "2**3**4 is 2 to the 3 to the 4",
        "edit __init__.py first" to "edit __init__.py first",
        "**bold**. Then more" to "bold. Then more",
        "see [Rust](https://en.wikipedia.org/wiki/Rust_(programming_language)) now" to "see Rust now",
        "a [link](https://example.com \"Example\") here" to "a link here",
      )
    for ((markdown, plain) in cases) assertEquals(plain, NoteListing.plain(markdown), markdown)
  }

  @Test
  fun the_preview_is_the_first_line_past_the_title_as_words() {
    val cases =
      listOf(
        Triple("Week 9", "# Week 9\n\n\\# Week 9 is the hard one", "# Week 9 is the hard one"),
        Triple("Shopping", "Shopping\n- [ ] milk\n- [x] eggs", "milk"),
        Triple("Lab", "## Steps\n1. Mix", "Steps"),
        Triple("Week 9", "**Week 9**\n-5 degrees out", "-5 degrees out"),
        Triple("Lab", "- **Lab**\n1. Mix", "Mix"),
      )
    for ((title, body, preview) in cases) assertEquals(preview, NoteListing.preview(title, body))
  }

  @Test
  fun a_note_is_saved_with_its_title_or_else_its_first_line() {
    assertEquals("Hike ideas", NoteListing.title("  Hike ideas ", "body"))
    assertEquals("first words", NoteListing.title("", "\n\n first words \nmore"))
    assertEquals("Untitled note", NoteListing.title(" ", "  \n "))
    assertEquals("x".repeat(120) + "…", NoteListing.title("", "x".repeat(150)))
  }

  @Test
  fun each_typed_line_start_is_made_a_mark_again() {
    val cases =
      listOf(
        "\\# Week 9" to "# Week 9",
        "\\## Part two" to "## Part two",
        "\\### Small" to "### Small",
        "\\- milk" to "- milk",
        "\\* eggs" to "* eggs",
        "\\+ bread" to "+ bread",
        "1\\. Mix" to "1. Mix",
        "1\\) Mix" to "1) Mix",
        "\\> The only way out is through." to "> The only way out is through.",
        "[] call the dentist" to "- [ ] call the dentist",
        "[ ] call the dentist" to "- [ ] call the dentist",
        "- [] call the dentist" to "- [ ] call the dentist",
        "- \\[ ] call the dentist" to "- [ ] call the dentist",
        "  - [] nested" to "  - [ ] nested",
        "\\- [] call the dentist" to "- [ ] call the dentist",
      )
    for ((saved, repaired) in cases) assertEquals(repaired to 1, TypedMarkRepair.repair(saved), saved)
  }

  @Test
  fun lines_typing_wouldnt_have_formatted_stay_exactly_as_they_are() {
    val lines =
      listOf(
        "Costs went up \\# percent", "2 \\* 3 \\* 4 is 24", "Ends with a mark \\-", "# Already a heading", "- already a list",
        "1. already numbered", "> already a quote", "- [ ] already a checklist item", "\\#hashtag", "\\-5 degrees", "1\\.5 times",
        "\\#### four marks never made a heading", "2\\. typing never started a list at 2", "12\\. nor at 12",
        "  \\- an indented line is left alone", " \\# so is one space in", "    \\# four spaces in is code", "\\- ", "\\# ",
        "[link](https://example.com) first", "\\[1\\] a footnote-looking start",
      )
    for (line in lines) assertEquals(line to 0, TypedMarkRepair.repair(line), line)
  }

  @Test
  fun a_plain_line_right_after_a_repaired_list_item_or_quote_gets_a_blank_line() {
    val cases =
      listOf(
        "\\- milk\nbuy before noon" to "- milk\n\nbuy before noon",
        "1\\. Mix\nthen wait" to "1. Mix\n\nthen wait",
        "\\> The only way out is through.\nsaid someone" to "> The only way out is through.\n\nsaid someone",
        "[] call the dentist\nbefore Friday" to "- [ ] call the dentist\n\nbefore Friday",
        "\\- milk\r\nbuy before noon" to "- milk\r\n\r\nbuy before noon",
        "\\- milk\n2\\. not a list" to "- milk\n\n2\\. not a list",
        "\\- milk\n\\- eggs" to "- milk\n- eggs",
        "\\> one\n\\> two" to "> one\n> two",
        "\\- milk\n\nlater" to "- milk\n\nlater",
        "\\- milk\n# Next" to "- milk\n# Next",
        "\\- milk\n1. step" to "- milk\n1. step",
        "\\# Week 9\nplain under a heading" to "# Week 9\nplain under a heading",
      )
    for ((saved, repaired) in cases) assertEquals(repaired, TypedMarkRepair.repair(saved).first, saved)
  }

  @Test
  fun nothing_inside_a_code_block_changes_and_line_endings_stay() {
    val body =
      "\\# Notes\r\n```\r\n\\# not a heading in code\r\n\\- nor a list\r\n```\r\n\\# after the code\r\n~~~~\r\n\\> still code\r\n~~~\r\n\\> still code, the fence is longer\r\n~~~~\r\n\\> quote"
    val (repaired, lines) = TypedMarkRepair.repair(body)
    assertEquals(
      "# Notes\r\n```\r\n\\# not a heading in code\r\n\\- nor a list\r\n```\r\n# after the code\r\n~~~~\r\n\\> still code\r\n~~~\r\n\\> still code, the fence is longer\r\n~~~~\r\n> quote",
      repaired,
    )
    assertEquals(3, lines)
  }

  /** Each of these once ran out of stack, which on the iPhone closes the app. */
  @Test
  fun a_very_long_address_or_line_is_read_like_any_other() {
    val long = "a".repeat(100_000)
    assertEquals("See this now", NoteListing.plain("See [this](https://example.test/$long) now"))
    assertEquals("See this now", NoteListing.plain("See [this](https://example.test/${"(x)y".repeat(300)}) now"))
    assertEquals("[this](https://example.test/$long", NoteListing.plain("[this](https://example.test/$long"))
    for (line in listOf("[$long", "[$long]: https://example.test", "Words <!--$long", "Words <!-- $long --> more")) NoteDoc(line).markdown()
  }
}
