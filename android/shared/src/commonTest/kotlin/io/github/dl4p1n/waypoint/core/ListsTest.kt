package io.github.dl4p1n.waypoint.core

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

/** The Lists page's rules and words, as the PC's (WaypointDatabase.Lists.cs, ListsView, NotesView.Folders.cs). */
class ListsTest {
  @Test
  fun a_list_name_drops_my_the_and_list() {
    assertEquals("packing", Lists.cleanName("my packing list"))
    assertEquals("Packing", Lists.cleanName("  the Packing  "))
    assertEquals("Morning routine", Lists.cleanName("Morning routine"))
    assertEquals("list", Lists.cleanName("my list"))
  }

  @Test
  fun shopping_is_shopping_whatever_it_is_called() {
    assertTrue(Lists.isShopping("shopping"))
    assertTrue(Lists.isShopping("my shopping list"))
    assertTrue(Lists.isShopping("The Shopping List"))
    assertFalse(Lists.isShopping("Shopping trip"))
  }

  @Test
  fun the_summary_says_how_many_are_left_as_the_pc_column_does() {
    assertEquals("Packing  ·  2 left", Lists.summaryLabel("Packing", 2, 4))
    assertEquals("Packing  ·  0 left", Lists.summaryLabel("Packing", 0, 3))
    assertEquals("Packing", Lists.summaryLabel("Packing", 0, 0))

    val overview = ListOverview("Packing", listOf(ListEntry(1, "Packing", "Sunscreen"), ListEntry(2, "Packing", "Hat", done = true)), id = 7)
    val summary = ListSummary.of(overview)
    assertEquals(ListSummary("Packing", 1, 2, 7), summary)
    assertEquals("Packing  ·  1 left", summary.label)
  }

  @Test
  fun only_a_list_with_something_checked_can_start_over_and_never_shopping() {
    val checked = listOf(ListEntry(1, "Packing", "Hat", done = true))
    assertTrue(ListOverview("Packing", checked, 3).canStartOver)
    assertFalse(ListOverview("Packing", listOf(ListEntry(1, "Packing", "Hat")), 3).canStartOver)
    assertFalse(ListOverview(Lists.SHOPPING, listOf(ListEntry(1, Lists.SHOPPING, "Milk", done = true))).canStartOver)
  }

  @Test
  fun new_entries_skip_blanks_repeats_and_whats_already_there() {
    assertEquals(listOf("Eggs", "bread"), Lists.newEntries(listOf(" Eggs ", "", "milk", "bread", "EGGS"), existing = listOf("Milk")))
  }

  @Test
  fun the_pc_words() {
    assertEquals("Checked off Oat milk", Lists.checkedOff("Oat milk"))
    assertEquals("Deleted Oat milk", Lists.deleted("Oat milk"))
    assertEquals("Removed Packing", Lists.removed("Packing"))
    assertEquals("Renamed to Trip", Lists.renamed("Trip"))
    assertEquals("Packing is ready. Start with: Sunscreen", Lists.ready("Packing", "Sunscreen"))
    assertEquals("Packing is empty.", Lists.ready("Packing", null))
    assertEquals("Added milk, eggs to Shopping", Lists.added("Shopping", listOf("milk", "eggs")))
    assertEquals("Packing is ready", Lists.added("Packing", emptyList()))
    assertEquals("eggs is back on Costco", Lists.added("Costco", emptyList(), listOf("eggs")))
    assertEquals("Added milk to Costco. eggs, bread are back on Costco", Lists.added("Costco", listOf("milk"), listOf("eggs", "bread")))
    assertEquals("Added milk and eggs to Shopping", Lists.addedToShopping(listOf("milk", "eggs")))
    assertEquals("Added milk, eggs, and bread to Shopping", Lists.addedToShopping(listOf("milk", "eggs", "bread")))
    assertEquals("The name Packing is already used.", Lists.nameTaken("Packing"))
    assertEquals(
      "Nothing on this list yet. Type below to add something, or type \"add milk to shopping\" on To do.",
      Lists.emptyText(Lists.SHOPPING),
    )
    assertEquals(
      "Nothing on this list yet. Type below to add something, or type \"add something to packing\" on To do.",
      Lists.emptyText("Packing"),
    )
  }

  @Test
  fun moving_a_row_keeps_it_among_rows_like_it() {
    val rows = listOf("a" to false, "b" to false, "c" to true)
    val same = { x: Pair<String, Boolean>, y: Pair<String, Boolean> -> x.second == y.second }

    assertEquals(listOf("b", "a", "c"), Lists.moved(rows, 0, 1, same)!!.map { it.first })
    assertEquals(listOf("b", "a", "c"), Lists.moved(rows, 1, -1, same)!!.map { it.first })
    assertNull(Lists.moved(rows, 1, 1, same), "an open entry doesn't go below a checked one")
    assertNull(Lists.moved(rows, 0, -1, same))
    assertNull(Lists.moved(rows, 2, 1, same))
  }
}
