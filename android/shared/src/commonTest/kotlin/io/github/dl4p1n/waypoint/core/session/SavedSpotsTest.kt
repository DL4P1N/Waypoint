package io.github.dl4p1n.waypoint.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atTime
import kotlinx.datetime.minus

/** Save my spot, from the PC's TransitionAssistTests and ManualControls. */
class SavedSpotsTest {
  private val now = LocalDate(2026, 11, 10).atTime(14, 0)

  private fun spot(project: String, daysAgo: Int = 0) = SavedSpot(1, project, "page 2", "Write the next part", emptyList(), emptyList(), now.date.minus(daysAgo, DateTimeUnit.DAY).atTime(now.time))

  @Test
  fun an_empty_form_asks_for_where_you_stopped() {
    val checked = SavedSpots.check(SpotForm(" ", "", "", "\n", ""), null)

    assertEquals(SpotCheck.Problem("Write where you stopped or what's next, then save."), checked)
  }

  @Test
  fun links_and_thoughts_are_one_per_line_and_link_like_lines_are_kept_as_links() {
    val checked =
      SavedSpots.check(SpotForm("", "second paragraph", "", "https://docs.example.com/essay\n\n", "ask about the quote\nhttp://made.up/notes"), "Made up essay")

    assertEquals(
      SpotCheck.Ready(
        "Made up essay",
        "second paragraph",
        null,
        listOf("https://docs.example.com/essay", "http://made.up/notes"),
        listOf("ask about the quote"),
      ),
      checked,
    )
  }

  @Test
  fun with_no_project_and_nothing_going_it_is_my_work() {
    val checked = SavedSpots.check(SpotForm("", "", "Read the made up chapter", "", ""), null) as SpotCheck.Ready

    assertEquals("My work", checked.project)
  }

  @Test
  fun what_it_says_once_saved() {
    assertEquals("Saved your spot on Made up essay. Next time: Write the topic sentence", SavedSpots.savedReply("Made up essay", " Write the topic sentence "))
    assertEquals("Saved your spot on Made up essay. What's the next thing to do when you come back?", SavedSpots.savedReply("Made up essay", null))
    assertTrue(SavedSpots.asksForNext(null))
    assertTrue(SavedSpots.asksForNext(" "))
    assertEquals(false, SavedSpots.asksForNext("Write the topic sentence"))
    assertEquals("Saved. Next time on Made up essay: Write the topic sentence", SavedSpots.nextSavedReply("Made up essay", " Write the topic sentence "))
  }

  @Test
  fun a_spot_matches_by_whole_words_and_not_by_part_of_a_word() {
    val task = "Start the art history essay"

    assertNotNull(SavedSpots.spotFor(task, listOf(spot("Art history essay")), now))
    assertNotNull(SavedSpots.spotFor(task, listOf(spot("start the ART history essay!")), now))
    assertNotNull(SavedSpots.spotFor(task, listOf(spot("art")), now))
    assertNull(SavedSpots.spotFor(task, listOf(spot("tart")), now))
    assertNull(SavedSpots.spotFor("Calc", listOf(spot("Calculus homework")), now))
  }

  @Test
  fun a_spot_saved_more_than_a_month_ago_is_left_alone_and_the_newest_wins() {
    assertNotNull(SavedSpots.spotFor("Made up essay", listOf(spot("Made up essay", 29)), now))
    assertNull(SavedSpots.spotFor("Made up essay", listOf(spot("Made up essay", 31)), now))

    val newer = spot("Made up essay").copy(id = 2, stopped = "page 3")
    assertEquals(2L, SavedSpots.spotFor("Made up essay", listOf(newer, spot("Made up essay")), now)?.id)
  }

  @Test
  fun starting_again_says_where_it_stopped() {
    assertEquals("Last time you stopped at: page 2.", SavedSpots.describe(spot("Made up essay")))
    assertNull(SavedSpots.describe(spot("Made up essay").copy(stopped = null)))
    assertNull(SavedSpots.describe(null))
  }

  @Test
  fun lists_are_stored_as_json_arrays_like_the_pc() {
    val values = listOf("plain", "with \"quotes\"", "back\\slash", "two\nlines", "", "a\u001bb")

    val text = JsonStrings.write(values)

    assertEquals("""["plain","with \"quotes\"","back\\slash","two\nlines","","a\u001bb"]""", text)
    assertEquals(values, JsonStrings.read(text))
    assertEquals(emptyList<String>(), JsonStrings.read("[]"))
    assertEquals(listOf("é"), JsonStrings.read("""["é"]"""))
    assertTrue(JsonStrings.read(null).isEmpty())
  }
}
