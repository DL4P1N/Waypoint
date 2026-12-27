package io.github.dl4p1n.waypoint.find

import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ListEntry
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.history.HistoryRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone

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

  private val today = LocalDate(2026, 12, 8)

  /** A made-up calendar event: timed when [start] (an hour of the day, UTC) is given, else all day until [until]. */
  private fun event(
    id: Long,
    uid: String,
    title: String,
    day: String,
    type: EventType,
    start: Int? = null,
    until: String? = null,
    group: String? = null,
    done: Boolean = false,
    hidden: Boolean = false,
    item: Long? = null,
  ): StoredOccurrence {
    fun at(hour: Int) = Instant.parse("${day}T${hour.toString().padStart(2, '0')}:00:00Z")
    return StoredOccurrence(
      id = id, calendarId = 1, eventUid = uid, occurrence = day, title = title, group = group, allDay = start == null, start = start?.let(::at), end = start?.let { at(it + 1) },
      date = LocalDate.parse(day), endDate = until?.let(LocalDate::parse), location = null, repeats = false, type = type, done = done, hidden = hidden, matchedItemId = item,
    )
  }

  private fun events(vararg occurrences: StoredOccurrence) = FindEvents(occurrences.toList(), today, TimeZone.UTC)

  // The PC's FindAnywhereTests has the same cases.
  @Test
  fun a_calendar_event_is_found_once_under_to_do_when_to_do_lists_it_and_under_week_when_it_doesnt() {
    val calendar =
      events(
        event(1, "review", "Made-up review session", "2026-12-08", EventType.Appointment, start = 20),
        event(2, "seminar", "Made-up review seminar", "2026-12-09", EventType.Class, start = 16),
        event(3, "seminar", "Made-up review seminar", "2026-12-16", EventType.Class, start = 16),
        event(4, "seminar", "Made-up review seminar", "2026-12-23", EventType.Class, start = 16),
        event(5, "concert", "Made-up review concert", "2026-12-20", EventType.Event),
        event(6, "old", "Made-up review last week", "2026-12-01", EventType.Event),
      )
    val result = FindAnywhere.look("review", FindData(openItems = emptyList(), events = calendar))
    assertEquals(listOf(FoundPage.Todo, FoundPage.Week), result.searched)
    assertEquals(
      listOf(
        "Made-up review session" to "To do, Dec 8",
        "Made-up review seminar" to "Week, Dec 9, 4:00 PM",
        "Made-up review concert" to "Week, Dec 20",
      ),
      result.found.map { it.title to it.where },
    )
    // Each opens Week on its day.
    assertEquals(
      listOf(FoundTarget.Event(1, today), FoundTarget.Event(2, LocalDate(2026, 12, 9)), FoundTarget.Event(5, LocalDate(2026, 12, 20))),
      result.found.map { it.target },
    )
    // With no calendars, Week isn't a page that was searched.
    assertEquals(listOf(FoundPage.Todo), FindAnywhere.look("review", FindData(openItems = emptyList())).searched)
  }

  @Test
  fun a_weekly_event_on_to_do_now_isnt_under_week_as_well_and_two_courses_with_one_title_are_two() {
    val calendar =
      events(
        // Tomorrow's is on To do, so next week's isn't found again.
        event(1, "checkup", "Made-up checkup", "2026-12-09", EventType.Appointment, start = 9),
        event(2, "checkup", "Made-up checkup", "2026-12-16", EventType.Appointment, start = 9),
        event(3, "lab-a", "Made-up lab", "2026-12-10", EventType.Class, start = 14, group = "CS 220"),
        event(4, "lab-a", "Made-up lab", "2026-12-17", EventType.Class, start = 14, group = "CS 220"),
        event(5, "lab-b", "Made-up lab", "2026-12-11", EventType.Class, start = 10, group = "CHEM 101"),
      )
    val data = FindData(openItems = emptyList(), events = calendar)
    assertEquals(listOf("Made-up checkup" to "To do, Dec 9"), FindAnywhere.look("checkup", data).found.map { it.title to it.where })
    assertEquals(listOf("Week, Dec 10, 2:00 PM", "Week, Dec 11, 10:00 AM"), FindAnywhere.look("lab", data).found.map { it.where })
  }

  @Test
  fun an_event_that_shows_as_a_typed_item_is_hidden_or_done_isnt_found_as_an_event() {
    val calendar =
      events(
        event(1, "paper", "Made-up paper", "2026-12-30", EventType.Deadline, item = 7),
        event(2, "club", "Made-up paper club", "2026-12-30", EventType.Event, hidden = true),
        event(3, "talk", "Made-up paper talk", "2026-12-30", EventType.Event, done = true),
        // One of several days that began before today is found on today while it goes on.
        event(4, "fair", "Made-up paper fair", "2026-12-06", EventType.Class, until = "2026-12-11"),
      )
    val data = FindData(openItems = listOf(item(7, ItemKind.Deadline, "Made-up paper", due = "2026-12-30")), events = calendar)
    val found = FindAnywhere.look("paper", data).found
    assertEquals(listOf("Made-up paper" to "To do, Dec 30", "Made-up paper fair" to "Week, Dec 8"), found.map { it.title to it.where })
    assertEquals(FoundTarget.TodoItem(7), found[0].target)
  }

  @Test
  fun week_shows_at_most_six_events() {
    val many = events(*(1L..9L).map { event(it, "talk-$it", "Made-up talk $it", "2026-12-2$it", EventType.Event) }.toTypedArray())
    assertEquals(FindAnywhere.PER_PAGE, FindAnywhere.look("talk", FindData(events = many)).found.count { it.page == FoundPage.Week })
  }

  @Test
  fun too_short_a_search_finds_nothing_and_says_how_to_start() {
    assertTrue(FindAnywhere.look("e", data).found.isEmpty())
    assertTrue(FindAnywhere.look(null, data).searched.isEmpty())
    assertEquals("Type to look through To do, Week, Lists, Notes and History at once.", FindAnywhere.hint("e", 0, hasBudget = false))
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
