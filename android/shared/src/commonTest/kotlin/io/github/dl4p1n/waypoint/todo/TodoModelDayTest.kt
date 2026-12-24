package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.doses.DoseStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/**
 * To do's day when the app is left open or in the back overnight: no row changes, only the date. The rows are there
 * before the model is made, so nothing but a look at the clock can have it read them again. All made up.
 */
class TodoModelDayTest {
  private var now = LocalDateTime(2026, 12, 7, 21, 0, 0)

  @Test
  fun back_the_next_morning_today_is_the_new_day_though_no_row_changed() = withModel("Made-up laundry" to "2026-12-07", "Made-up essay" to "2026-12-08") { model ->
    val monday = settled(model) { state -> state.groups.sumOf { it.rows.size } == 2 }
    assertEquals(LocalDate(2026, 12, 7), monday.today)
    assertEquals(listOf("Today" to "Made-up laundry", "Tomorrow" to "Made-up essay"), rows(monday))

    // The phone sat in the back all night, and the app comes to the front on Tuesday morning.
    now = LocalDateTime(2026, 12, 8, 8, 0, 0)
    model.checkDay()
    val tuesday = settled(model) { it.today == LocalDate(2026, 12, 8) }
    assertEquals(listOf("Overdue" to "Made-up laundry", "Today" to "Made-up essay"), rows(tuesday))
    assertEquals(TodoWords.topDate(LocalDate(2026, 12, 8)), tuesday.topDate)
  }

  @Test
  fun a_look_at_the_clock_on_the_same_day_changes_nothing() = withModel("Made-up laundry" to "2026-12-07") { model ->
    val before = settled(model) { state -> state.groups.sumOf { it.rows.size } == 1 }
    now = LocalDateTime(2026, 12, 7, 23, 59, 0)
    model.checkDay()
    assertEquals(before, settled(model) { it.loaded })
    assertEquals(listOf("Today" to "Made-up laundry"), rows(model.state.value))
  }

  private fun rows(state: TodoState) = state.groups.flatMap { group -> group.rows.map { group.label to it.title } }

  private suspend fun settled(model: TodoModel, ready: (TodoState) -> Boolean): TodoState = withTimeout(5_000) { model.state.first { it.loaded && ready(it) } }

  private fun withModel(vararg rows: Pair<String, String>, block: suspend (TodoModel) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val job = Job()
        val store = TodoStore(db) { now }
        val doses = DoseStore(db, { now }, store)
        for ((title, due) in rows) store.add(ItemEntity(kind = "Task", title = title, dueDate = due))
        val model = TodoModel(store, doses, CoroutineScope(coroutineContext + job)) { now.date }
        try {
          block(model)
        } finally {
          job.cancelAndJoin()
        }
      }
    } finally {
      db.close()
    }
  }
}
