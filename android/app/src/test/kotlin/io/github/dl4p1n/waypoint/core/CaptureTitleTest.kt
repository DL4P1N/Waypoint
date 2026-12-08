package io.github.dl4p1n.waypoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ported from the PC's CaptureTitleTests. */
class CaptureTitleTest {
  private val long =
    "Prof. Quill said the lab report needs a proper discussion section before Friday. Also the graphs should use the same axis scale, and I still need to ask Sam for the raw data from week three."

  @Test
  fun a_long_capture_is_titled_by_its_first_sentence() {
    val (title, full) = CaptureTitle.shorten(long)

    assertEquals("Prof. Quill said the lab report needs a proper discussion section before Friday.", title)
    assertEquals(long, full)
  }

  @Test
  fun a_long_first_sentence_is_cut_between_words_at_about_120_characters() {
    val text = List(40) { "remember" }.joinToString(" ")

    val (title, full) = CaptureTitle.shorten(text)

    assertTrue(title, title.length <= CaptureTitle.MAX_LENGTH)
    assertTrue(title, title.endsWith("remember…"))
    assertEquals(text, full)
  }

  @Test
  fun a_short_capture_is_left_as_it_is() {
    assertEquals("Email advisor about the extension. Then lunch." to null, CaptureTitle.shorten("Email advisor about the extension. Then lunch."))
  }

  @Test
  fun a_capture_with_more_lines_is_titled_by_its_first_line() {
    val (title, full) = CaptureTitle.shorten("Pack for the made up trip\nsocks\ncharger")

    assertEquals("Pack for the made up trip", title)
    assertEquals("Pack for the made up trip\nsocks\ncharger", full)
  }
}
