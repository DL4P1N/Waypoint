package io.github.dl4p1n.waypoint.ui.notes

import io.github.dl4p1n.waypoint.spots.SavedSpotRow
import kotlinx.datetime.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Saved spots rows read from Save my spot, in the PC's words. */
class NotesSourcesTest {
  private val saved = LocalDateTime(2026, 12, 8, 14, 5)

  @Test
  fun a_saved_spot_shows_its_day_and_where_it_stopped_as_on_the_pc() {
    assertEquals("Dec 8  ·  page 2", SavedSpotRow.line(saved, "page 2"))
  }

  @Test
  fun a_saved_spot_with_nothing_written_for_where_it_stopped_shows_just_the_day() {
    assertEquals("Dec 8", SavedSpotRow.line(saved, null))
    assertEquals("Dec 8", SavedSpotRow.line(saved, ""))
  }
}
