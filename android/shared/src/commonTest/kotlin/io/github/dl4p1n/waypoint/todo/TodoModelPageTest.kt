package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.filters.FilterSource
import io.github.dl4p1n.waypoint.filters.FilterStore
import io.github.dl4p1n.waypoint.waiting.WaitingStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/**
 * To do's page on the shared model, as the iPhone draws it: the filters and the search, picking several rows and
 * acting on them together, Reschedule and Stop reminders from a row's menu, a row's full text and its steps. Each is
 * what the Android app's To do does. All made up.
 */
class TodoModelPageTest {
  private val now = LocalDateTime(2026, 12, 8, 9, 30, 0)
  private val today = now.date

  private class Page(val db: WaypointDatabase, val store: TodoStore, val filters: FilterStore, val waiting: WaitingStore, val prefs: MemoryKeyValues, val model: TodoModel, private val job: Job) {
    /** Runs [act] and waits for the work it started. */
    suspend fun settled(act: () -> Unit) {
      val before = job.children.toSet()
      act()
      (job.children.toSet() - before).joinAll()
    }

    suspend fun state(ready: (TodoState) -> Boolean): TodoState = withTimeout(5_000) { model.state.first { it.loaded && ready(it) } }

    fun titles(state: TodoState) = state.listed.flatMap { it.rows }.map { it.title }
  }

  @Test
  fun a_search_keeps_rows_whose_title_or_a_steps_title_has_every_word() = withPage { page ->
    val essay = page.store.add(ItemEntity(kind = "Task", title = "Made-up essay"))
    page.store.add(ItemEntity(kind = "Task", title = "Find three sources", parentItemId = essay.id))
    page.store.add(ItemEntity(kind = "Task", title = "Made-up laundry"))
    page.state { page.titles(it).size == 2 }

    page.model.setSearch("ESSAY made")
    assertEquals(listOf("Made-up essay"), page.titles(page.state { it.search == "ESSAY made" }))
    page.model.setSearch("sources")
    assertEquals(listOf("Made-up essay"), page.titles(page.state { it.search == "sources" }))
    page.model.setSearch("nothing like it")
    val none = page.state { it.search == "nothing like it" }
    assertTrue(none.isEmpty)
    assertEquals("Nothing matches that search.", none.emptyText)
    // The other pages still read every row.
    assertEquals(2, none.groups.sumOf { it.rows.size })
  }

  @Test
  fun a_filter_of_your_own_holds_what_is_filed_there_and_personal_the_rest() = withPage { page ->
    val loose = page.store.add(ItemEntity(kind = "Task", title = "Made-up laundry"))
    val filed = page.store.add(ItemEntity(kind = "Task", title = "Made-up report"))
    assertNull(page.model.createFilter("Work"))
    assertEquals("The name work is already used.", page.model.createFilter(" work "))
    val made = page.state { it.filter?.name == "Work" }
    val work = made.filter!!
    assertEquals(FilterSource.Custom, work.source)
    assertEquals("Work", made.title)
    assertTrue(made.isEmpty)
    assertEquals("Nothing for Work.", made.emptyText)
    // The pick is remembered under the key Week shares.
    assertEquals(work.id, TodoPrefs.filterId(page.prefs))

    assertTrue(made.canMove(filed))
    page.settled { page.model.moveToFilter(filed, work) }
    val moved = page.state { page.titles(it) == listOf("Made-up report") }
    assertEquals("Moved Made-up report to Work", moved.bar?.text)
    assertEquals(listOf("All", "Personal  ·  1", "Work  ·  1"), moved.filters.map { it.label })

    // Something typed while Work is open is filed there.
    page.settled { page.model.add("Made-up slides") }
    assertEquals(listOf("Made-up report", "Made-up slides"), page.titles(page.state { page.titles(it).size == 2 }))

    val personal = moved.allFilters.first { it.source == FilterSource.Personal }
    page.model.pickFilter(personal)
    assertEquals(listOf("Made-up laundry"), page.titles(page.state { it.filter?.id == personal.id }))

    // Removing Work puts its rows under Personal, and Undo brings it back.
    page.settled { page.model.removeFilter(work) }
    val removed = page.state { it.allFilters.none { f -> f.id == work.id } && it.bar?.text?.startsWith("Removed") == true }
    assertEquals("Removed Work. Its items are under Personal now.", removed.bar?.text)
    assertEquals(3, page.titles(page.state { page.titles(it).size == 3 }).size)
    page.settled { page.model.undo() }
    assertEquals(listOf("Made-up laundry"), page.titles(page.state { it.allFilters.any { f -> f.id == work.id } && page.titles(it).size == 1 }))
    assertEquals(loose.id, page.state { true }.listed.single().rows.single().id)
  }

  @Test
  fun each_thing_in_a_line_that_holds_several_is_filed_under_the_filter_thats_open() = withPage { page ->
    page.store.add(ItemEntity(kind = "Task", title = "Made-up laundry"))
    assertNull(page.model.createFilter("Work"))
    page.state { it.filter?.name == "Work" }

    page.settled { page.model.add("dentist friday 3pm and gym saturday at 9am") }
    val both = page.state { page.titles(it).size == 2 }
    assertEquals(setOf("Dentist", "Gym"), page.titles(both).toSet())
  }

  @Test
  fun the_filter_picked_last_and_hide_done_come_back_on_the_next_launch() = withPage { page ->
    page.store.add(ItemEntity(kind = "Task", title = "Made-up laundry"))
    assertNull(page.model.createFilter("Work"))
    page.model.setHideDone(true)
    val work = page.state { it.filter != null }.filter!!
    val job = SupervisorJob()
    try {
      val again = TodoModel(page.store, DoseStore(page.db, { now }, page.store), CoroutineScope(Dispatchers.Default + job), filters = page.filters, prefs = page.prefs) { today }
      val state = withTimeout(5_000) { again.state.first { it.loaded && it.filter != null } }
      assertEquals(work.id, state.filter?.id)
      assertTrue(state.hideDone)
    } finally {
      job.cancelAndJoin()
    }
  }

  @Test
  fun a_row_waiting_on_someone_stays_off_until_its_day_and_waiting_on_lists_every_wait() = withPage { page ->
    val quiet = page.store.add(ItemEntity(kind = "Task", title = "Made-up refund"))
    val due = page.store.add(ItemEntity(kind = "Task", title = "Made-up reference"))
    page.store.add(ItemEntity(kind = "Task", title = "Made-up laundry"))
    assertNull(page.waiting.mark(quiet.id, "Made-up Shop", LocalDate(2026, 12, 12), null))
    // Asked three days ago to follow up today, so this one is due.
    assertNull(WaitingStore(page.db, { LocalDateTime(2026, 12, 5, 9, 0, 0) }).mark(due.id, "Prof. Made-up", today, null))

    val usual = page.state { it.waiting.size == 2 }
    assertEquals(listOf("Made-up reference", "Made-up laundry"), page.titles(usual))
    assertEquals("Waiting on  ·  2", usual.waitingLabel)
    assertTrue(usual.offersWaiting)

    page.model.pickWaiting()
    val waits = page.state { it.waitingOnly }
    assertEquals(listOf("Made-up refund", "Made-up reference"), page.titles(waits))
    assertEquals("Waiting on", waits.title)

    // A search finds the quiet one too, so it can always be found.
    page.model.pickFilter(null)
    page.model.setSearch("refund")
    assertEquals(listOf("Made-up refund"), page.titles(page.state { it.search == "refund" && !it.waitingOnly }))
  }

  @Test
  fun several_rows_are_picked_with_a_long_press_and_done_moved_or_deleted_together_with_one_undo() = withPage { page ->
    val a = page.store.add(ItemEntity(kind = "Task", title = "Made-up a", dueDate = "2026-12-08", dueTime = "10:00"))
    val b = page.store.add(ItemEntity(kind = "Task", title = "Made-up b"))
    val c = page.store.add(ItemEntity(kind = "Task", title = "Made-up c"))
    page.state { page.titles(it).size == 3 }

    page.model.longPressRow(a)
    page.model.tapRow(b)
    val picked = page.state { it.selection.count == 2 }
    assertTrue(picked.selection.picking)
    assertEquals(listOf(a.id, b.id), picked.selectedItems.map { it.id })
    assertEquals(listOf(RowAction.Done, RowAction.Reschedule, RowAction.Delete), RowActions.forSeveral(picked.selectedItems))

    // Moved together: each keeps its own time, and one Undo puts both back.
    page.settled { page.model.rescheduleSeveral(LocalDate(2026, 12, 11)) }
    assertEquals("Moved 2 to Friday, Dec 11.", page.state { it.bar != null }.bar?.text)
    assertEquals(RowSelection.None, page.state { true }.selection)
    assertEquals("2026-12-11" to "10:00", page.store.find(a.id)!!.let { it.dueDate to it.dueTime })
    assertEquals("2026-12-11", page.store.find(b.id)!!.dueDate)
    page.settled { page.model.undo() }
    assertEquals("2026-12-08", page.store.find(a.id)!!.dueDate)
    assertNull(page.store.find(b.id)!!.dueDate)

    // Done together.
    page.model.longPressRow(b)
    page.model.tapRow(c)
    page.state { it.selection.count == 2 }
    page.settled { page.model.finishSeveral() }
    assertEquals("Marked 2 done.", page.state { it.bar != null }.bar?.text)
    assertTrue(page.store.find(b.id)!!.done && page.store.find(c.id)!!.done)
    page.settled { page.model.undo() }
    assertFalse(page.store.find(b.id)!!.done || page.store.find(c.id)!!.done)

    // Deleted together.
    page.state { state -> state.listed.flatMap { it.rows }.none { it.done } }
    page.model.longPressRow(a)
    page.model.tapRow(c)
    page.state { it.selection.count == 2 }
    page.settled { page.model.deleteSeveral() }
    assertEquals("Deleted 2.", page.state { it.bar != null }.bar?.text)
    assertEquals(listOf("Made-up b"), page.titles(page.state { page.titles(it).size == 1 }))
    page.settled { page.model.undo() }
    assertEquals(3, page.titles(page.state { page.titles(it).size == 3 }).size)
  }

  @Test
  fun reschedule_moves_a_row_and_stop_reminders_stops_them_each_with_undo() = withPage { page ->
    val item = page.store.add(ItemEntity(kind = "Reminder", title = "Made-up call", dueDate = "2026-12-08", dueTime = "18:00", repeatMinutes = 30))
    assertTrue(page.db.reminders().forItem(item.id).isNotEmpty())

    page.settled { page.model.reschedule(item, LocalDate(2026, 12, 10), LocalTime(17, 0)) }
    assertEquals("Moved Made-up call to Thu, Dec 10 5:00 PM", page.state { it.bar != null }.bar?.text)
    assertEquals(listOf("2026-12-10T17:00:00"), page.db.reminders().forItem(item.id).map { it.remindAt })
    page.settled { page.model.undo() }
    assertEquals("2026-12-08" to "18:00", page.store.find(item.id)!!.let { it.dueDate to it.dueTime })
    assertEquals(listOf("2026-12-08T18:00:00"), page.db.reminders().forItem(item.id).map { it.remindAt })

    page.settled { page.model.stopReminders(item) }
    assertEquals("No more reminders for Made-up call", page.state { it.bar != null }.bar?.text)
    assertTrue(page.db.reminders().forItem(item.id).isEmpty())
    assertNull(page.store.find(item.id)!!.repeatMinutes)
    page.settled { page.model.undo() }
    assertEquals(30, page.store.find(item.id)!!.repeatMinutes)
    assertEquals(1, page.db.reminders().forItem(item.id).size)
  }

  @Test
  fun a_long_captures_whole_text_shows_while_it_is_picked_or_opened_from_the_menu() = withPage { page ->
    val long = assertNotNull(page.store.add("Made-up thought. " + "It goes on for a good while longer than a title should. ".repeat(4)))
    assertNotNull(long.body)
    val short = page.store.add(ItemEntity(kind = "Task", title = "Made-up laundry"))
    val start = page.state { page.titles(it).size == 2 }
    assertFalse(start.showsFullText(long))

    page.model.toggleFullText(long)
    assertTrue(page.state { long.id in it.expanded }.showsFullText(long))
    page.model.toggleFullText(long)
    assertFalse(page.state { it.expanded.isEmpty() }.showsFullText(long))

    page.model.tapRow(long)
    assertTrue(page.state { long.id in it.selection }.showsFullText(long))
    // One with no more to it has nothing to show.
    page.model.tapRow(short)
    assertFalse(page.state { short.id in it.selection }.showsFullText(short))
  }

  @Test
  fun a_rows_steps_show_under_it_the_next_open_one_and_the_done_ones() = withPage { page ->
    val essay = page.store.add(ItemEntity(kind = "Task", title = "Made-up essay"))
    val first = page.store.add(ItemEntity(kind = "Task", title = "Pick a topic", parentItemId = essay.id))
    page.store.add(ItemEntity(kind = "Task", title = "Find sources", parentItemId = essay.id))
    page.store.add(ItemEntity(kind = "Task", title = "Write it", parentItemId = essay.id))

    val open = page.state { it.steps[essay.id]?.size == 3 }
    assertEquals(listOf("Made-up essay"), page.titles(open))
    assertEquals(listOf("Pick a topic"), TodoRows.shownSteps(open.steps.getValue(essay.id)).map { it.title })
    assertEquals("2 more after this", TodoRows.moreSteps(open.steps.getValue(essay.id)))

    page.settled { page.model.toggleDone(first) }
    val next = page.state { state -> state.steps[essay.id]?.any { it.done } == true }
    assertEquals(listOf("Pick a topic", "Find sources"), TodoRows.shownSteps(next.steps.getValue(essay.id)).map { it.title })
    assertEquals("1 more after this", TodoRows.moreSteps(next.steps.getValue(essay.id)))
    assertEquals(listOf("Made-up essay", "Pick a topic", "Find sources"), next.shown.map { it.title })
  }

  private fun withPage(block: suspend (Page) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val job = SupervisorJob()
        val store = TodoStore(db) { now }
        val filters = FilterStore(db) { now }
        val waiting = WaitingStore(db, { now })
        val prefs = MemoryKeyValues()
        val model = TodoModel(store, DoseStore(db, { now }, store), CoroutineScope(Dispatchers.Default + job), filters = filters, waiting = waiting, prefs = prefs) { today }
        try {
          // Personal is made as the model starts.
          withTimeout(5_000) { model.state.first { state -> state.allFilters.any { it.source == FilterSource.Personal } } }
          block(Page(db, store, filters, waiting, prefs, model, job))
        } finally {
          job.cancelAndJoin()
        }
      }
    } finally {
      db.close()
    }
  }
}
