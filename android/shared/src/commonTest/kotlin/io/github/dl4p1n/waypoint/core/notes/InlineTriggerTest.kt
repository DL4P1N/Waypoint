package io.github.dl4p1n.waypoint.core.notes

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.time.TimeSource

/** The marks a typed character closes, read by hand where patterns with a look behind were too slow on the iPhone. */
class InlineTriggerTest {
  private val word = "\\p{L}\\p{N}_"

  /** The patterns the editor used before, kept as the answer to check against. */
  private val patterns =
    listOf(
      Triple(Regex("(?<![*\\\\])\\*\\*(?<t>[^*\\s](?:[^*]*[^*\\s])?)\\*\\*$"), InlineMark.Bold, 2),
      Triple(Regex("(?<![~\\\\])~~(?<t>[^~\\s](?:[^~]*[^~\\s])?)~~$"), InlineMark.Strike, 2),
      Triple(Regex("(?<![*\\\\$word])\\*(?<t>[^*\\s](?:[^*]*[^*\\s])?)\\*$"), InlineMark.Italic, 1),
      Triple(Regex("(?<![_\\\\$word])_(?<t>[^_\\s](?:[^_]*[^_\\s])?)_$"), InlineMark.Italic, 1),
      Triple(Regex("(?<![`\\\\])`(?<t>[^`]+)`$"), InlineMark.Code, 1),
    )

  private fun byPattern(text: String): NoteDoc.Companion.Trigger? {
    for ((pattern, mark, marks) in patterns) {
      val match = pattern.find(text) ?: continue
      return NoteDoc.Companion.Trigger(match.range.first, marks, match.groups["t"]!!.value.length, marks, mark)
    }
    return null
  }

  @Test
  fun the_usual_marks_close() {
    assertEquals(NoteDoc.Companion.Trigger(5, 2, 4, 2, InlineMark.Bold), NoteDoc.inlineTrigger("make **bold**"))
    assertEquals(NoteDoc.Companion.Trigger(0, 2, 3, 2, InlineMark.Strike), NoteDoc.inlineTrigger("~~old~~"))
    assertEquals(NoteDoc.Companion.Trigger(2, 1, 4, 1, InlineMark.Italic), NoteDoc.inlineTrigger("a *b  c*"))
    assertEquals(NoteDoc.Companion.Trigger(2, 1, 1, 1, InlineMark.Italic), NoteDoc.inlineTrigger("a _b_"))
    assertEquals(NoteDoc.Companion.Trigger(0, 1, 3, 1, InlineMark.Code), NoteDoc.inlineTrigger("` x `"))
  }

  @Test
  fun marks_in_a_word_after_a_backslash_or_around_a_space_stay_as_typed() {
    for (text in listOf("snake_case_", "2*3*", "\\*not*", "\\**not**", "* not*", "*not *", "****", "**", "*", "``", "a ***b**", "é_x_", "٣*x*")) {
      assertNull(NoteDoc.inlineTrigger(text), text)
    }
  }

  @Test
  fun every_short_line_reads_as_the_patterns_read_it() {
    val letters = "a1 *_~`\\"
    var checked = 0
    fun walk(text: String) {
      assertEquals(byPattern(text), NoteDoc.inlineTrigger(text), "\"$text\"")
      checked++
      if (text.length < 6) for (c in letters) walk(text + c)
    }
    walk("")
    assertTrue(checked > 250_000)
  }

  @Test
  fun a_mark_typed_at_the_end_of_a_very_long_paragraph_is_read_at_once() {
    // On the iPhone the patterns took the line's length squared, which is minutes here; by hand it's one pass.
    val line = "word *x ".repeat(5_000)
    val start = TimeSource.Monotonic.markNow()
    repeat(20) {
      assertNull(NoteDoc.inlineTrigger("$line*"))
      assertEquals(InlineMark.Bold, NoteDoc.inlineTrigger("$line**end**")?.mark)
      assertEquals(InlineMark.Code, NoteDoc.inlineTrigger("$line`end`")?.mark)
    }
    assertTrue(start.elapsedNow().inWholeMilliseconds < 3_000)
  }
}
