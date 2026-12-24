package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

class ItemDraftTextTest {
  private val full =
    ItemDraft(ItemKind.Event, "Made-up \"talk\"\nroom 2", LocalDate(2026, 12, 9), LocalTime(9, 0), LocalTime(10, 30), RecurrenceUnit.Week, 2, 30, keepReminding = true)

  @Test
  fun a_draft_comes_back_whole() {
    assertEquals(full, ItemDraftText.read(ItemDraftText.write(full)))
    val bare = ItemDraft(ItemKind.Task, "", null)
    assertEquals(bare, ItemDraftText.read(ItemDraftText.write(bare)))
    assertNull(ItemDraftText.read(null))
    assertNull(ItemDraftText.read("not a draft"))
  }

  @Test
  fun only_what_was_changed_in_the_form_goes_on_an_item_that_changed_meanwhile() {
    val typed = full.copy(title = "Made-up talk, moved")
    val elsewhere = full.copy(date = LocalDate(2026, 12, 11), time = LocalTime(8, 0))
    assertEquals(elsewhere.copy(title = "Made-up talk, moved"), ItemDraftText.carryOver(typed, opened = full, now = elsewhere))
  }
}
