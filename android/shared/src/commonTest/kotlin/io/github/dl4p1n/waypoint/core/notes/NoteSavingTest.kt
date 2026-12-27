package io.github.dl4p1n.waypoint.core.notes

import kotlin.test.Test
import kotlin.test.assertEquals

/** What the open note saves over a note that changed elsewhere meanwhile, as the PC's NoteSavingTests have it. */
class NoteSavingTest {
  private fun settle(title: String, body: String, stored: Pair<String, String>, loaded: Pair<String, String> = "Shopping" to "Buy milk") =
    NoteSaving.settle(title, body, loaded.first, loaded.second, stored.first, stored.second)

  @Test
  fun a_note_nobody_else_changed_is_simply_saved() {
    assertEquals(NoteSave("Shopping", "Buy milk and eggs", copy = false), settle("Shopping", "Buy milk and eggs", "Shopping" to "Buy milk"))
  }

  @Test
  fun text_changed_in_both_places_keeps_the_stored_version_as_a_copy() {
    assertEquals(NoteSave("Shopping", "Buy milk and eggs", copy = true), settle("Shopping", "Buy milk and eggs", "Shopping" to "Buy milk and bread"))
  }

  @Test
  fun the_same_text_typed_in_both_places_needs_no_copy() {
    assertEquals(NoteSave("Shopping", "Buy milk and eggs", copy = false), settle("Shopping", "Buy milk and eggs", "Shopping" to "Buy milk and eggs"))
  }

  @Test
  fun what_changed_only_elsewhere_stays() {
    assertEquals(NoteSave("Saturday", "Buy milk and bread", copy = false), settle("Saturday", "Buy milk", "Shopping" to "Buy milk and bread"))
    assertEquals(NoteSave("Saturday", "Buy milk and eggs", copy = false), settle("Shopping", "Buy milk and eggs", "Saturday" to "Buy milk"))
    assertEquals(NoteSave("Saturday", "Buy milk and bread", copy = false), settle("Shopping", "Buy milk", "Saturday" to "Buy milk and bread"))
  }

  @Test
  fun a_title_changed_in_both_places_keeps_the_stored_version_as_a_copy() {
    assertEquals(NoteSave("Saturday", "Buy milk", copy = true), settle("Saturday", "Buy milk", "Sunday" to "Buy milk"))
    assertEquals(NoteSave("Saturday", "Buy milk", copy = false), settle("Saturday", "Buy milk", "Saturday" to "Buy milk"))
  }

  @Test
  fun a_title_that_follows_a_first_line_changed_elsewhere_did_not_change_on_its_own() {
    // No title was ever typed, so the stored title is the first line, and it moved with the text.
    val loaded = "" to "Buy milk"
    assertEquals(NoteSave("Saturday", "Buy bread", copy = false), settle("Saturday", "Buy milk", "Buy bread" to "Buy bread", loaded))
  }
}
