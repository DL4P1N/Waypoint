package io.github.dl4p1n.waypoint.find

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ListEntry
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.history.HistoryRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDateTime

/** Find anywhere looks through every page at once, as the PC's FindAnywhereTests and SearchIndex say. The Android app's FindAnywhereTest. */
class FindAnywhereTest {
  private fun item(id: Long, kind: ItemKind, title: String, due: String? = null, time: String? = null, done: Boolean = false) =
    ItemEntity(id = id, kind = kind.name, title = title, dueDate = due, dueTime = time, done = done)

  private val data =
    FindData(
      openItems =
        listOf(
          item(1, ItemKind.Task, "Email the made-up essay club", due = "2026-12-08"),
          item(2, ItemKind.Deadline, "Essay draft", due = "2026-12-10", time = "09:00"),
          item(3, ItemKind.Task, "Essay with no date"),
          item(4, ItemKind.Shopping, "Essay paper"),
          item(5, ItemKind.Task, "Finished essay", done = true),
        ),
      lists =
        listOf(
          ListOverview(Lists.SHOPPING, listOf(ListEntry(30, Lists.SHOPPING, "Essay paper"))),
          ListOverview("Packing", listOf(ListEntry(31, "Packing", "Essay notes", done = true), ListEntry(32, "Packing", "Essay folder")), id = 7),
        ),
      notes =
        listOf(
          FindNote(40, "Reading log", "Ideas for the essays go here", LocalDateTime(2026, 12, 1, 9, 0)),
          FindNote(41, "Essay plan", "Outline", LocalDateTime(2026, 11, 1, 9, 0)),
          FindNote(42, "Groceries", "Milk", LocalDateTime(2026, 12, 7, 9, 0)),
        ),
      history =
        listOf(
          HistoryRow(50, 9, "Done", "Old essay", LocalDateTime(2026, 12, 6, 18, 0), canReopen = true),
          HistoryRow(51, 10, "Canceled", "Essay trip", LocalDateTime(2026, 12, 5, 18, 0), canReopen = true),
        ),
    )

  @Test
  fun every_page_is_searched_in_the_pcs_order_with_where_each_thing_is() {
    val found = FindAnywhere.look("essay", data).found
    assertEquals(
      listOf(
        "Email the made-up essay club" to "To do, Dec 8",
        "Essay draft" to "To do, Dec 10",
        "Essay with no date" to "To do",
        "Essay paper" to "Lists, Shopping list",
        "Essay folder" to "Lists, Packing list",
        "Essay notes" to "Lists, Packing list, checked",
        "Reading log" to "Notes",
        "Essay plan" to "Notes",
        "Old essay" to "History, finished Dec 6",
        "Essay trip" to "History, canceled Dec 5",
      ),
      found.map { it.title to it.where },
    )
    assertEquals(FoundTarget.ListEntry(7, 32), found[4].target)
    assertEquals(FoundTarget.Note(40), found[6].target)
    assertEquals(FoundTarget.TodoItem(1), found[0].target)
    assertEquals(FoundTarget.HistoryEntry("Old essay"), found[8].target)
  }

  @Test
  fun too_short_a_search_finds_nothing_and_says_how_to_start() {
    assertTrue(FindAnywhere.look("e", data).found.isEmpty())
    assertTrue(FindAnywhere.look(null, data).searched.isEmpty())
    assertEquals("Type to look through To do, Lists, Notes and History at once.", FindAnywhere.hint("e", 0, hasBudget = false))
    assertEquals("Nothing on any page matches \"zebra\".", FindAnywhere.hint(" zebra ", 0, hasBudget = false))
    assertEquals("3 found", FindAnywhere.hint("essay", 3, hasBudget = false))
  }

  @Test
  fun each_page_shows_at_most_six() {
    val many = FindData(openItems = (1L..9L).map { item(it, ItemKind.Task, "Made-up chore $it") })
    assertEquals(FindAnywhere.PER_PAGE, FindAnywhere.look("chore", many).found.size)
    assertEquals(listOf(FoundPage.Todo), FindAnywhere.look("chore", many).searched)
  }

  @Test
  fun every_word_has_to_be_there_on_to_do_and_lists() {
    val found = FindAnywhere.look("folder essay", data).found
    assertEquals(listOf("Essay folder"), found.filter { it.page != FoundPage.Notes }.map { it.title })
  }

  @Test
  fun a_short_word_searches_notes_by_their_whole_text() {
    val found = FindAnywhere.look("mi", FindData(notes = data.notes)).found
    assertEquals(listOf("Groceries"), found.map { it.title })
  }

  @Test
  fun budget_is_searched_once_it_is_there() {
    assertEquals(4, FindAnywhere.look("essay", data).searched.size)
    val withBudget = data.copy(purchases = { words, _ -> listOf(FoundThing(FoundPage.Budget, "Made-up shop", "Dec 8, \$4.00", FoundTarget.Purchase(1))).filter { words.isNotEmpty() } })
    val result = FindAnywhere.look("essay", withBudget)
    assertEquals(FoundPage.Budget, result.searched.last())
    assertEquals("Budget, Dec 8, \$4.00", result.found.last().where)
    assertEquals("Search to-dos, lists, notes, History and purchases", FindAnywhere.boxHint(hasBudget = true))
    assertEquals("Search to-dos, lists, notes and History", FindAnywhere.boxHint(hasBudget = false))
  }

  @Test
  fun search_words_drop_small_words_and_plurals() {
    assertEquals(listOf("essay", "note"), SearchIndex.words("the essays, and notes!"))
    assertTrue(SearchIndex.mentions("Essay draft", "my essays"))
    val docs = listOf(SearchDoc(1, "Essay plan", LocalDateTime(2026, 1, 1, 0, 0)), SearchDoc(2, "Essay plan outline", LocalDateTime(2025, 1, 1, 0, 0)))
    assertEquals(listOf(2, 1), SearchIndex.find(docs, "essay outline").map { it.key })
  }

  @Test
  fun equal_matches_are_newest_first_and_undated_last() {
    val docs = listOf(SearchDoc(1, "Essay", null), SearchDoc(2, "Essay", LocalDateTime(2025, 1, 1, 0, 0)), SearchDoc(3, "Essay", LocalDateTime(2026, 1, 1, 0, 0)))
    assertEquals(listOf(3, 2, 1), SearchIndex.find(docs, "essay").map { it.key })
  }

  @Test
  fun list_names_read_as_lists() {
    assertEquals("Shopping list", FindAnywhere.listName("Shopping"))
    assertEquals("Reading list", FindAnywhere.listName("Reading list"))
  }
}
