package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.doses.DoseStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDateTime

/** Several things typed in one line on the phone, each added with its own day and time, as the PC does. All made up. */
class TodoModelSeveralTest {
  private val now = LocalDateTime(2026, 11, 2, 10, 0, 0)

  @Test
  fun two_things_that_each_say_when_are_two_rows_and_one_undo_takes_both_back() = withModel { model ->
    assertTrue(model.add("made-up dentist friday 3pm and made-up gym saturday at 9am"))

    val added = settled(model) { state -> state.groups.sumOf { it.rows.size } == 2 }
    assertEquals(listOf("Made-up dentist" to "2026-11-06", "Made-up gym" to "2026-11-07"), added.groups.flatMap { it.rows }.map { it.title to it.dueDate })

    val bar = settled(model) { it.bar != null }.bar!!
    assertEquals("Added Made-up dentist to To do, for Fri, Nov 6 at 3:00 PM. Added Made-up gym to To do, for Sat, Nov 7 at 9:00 AM", bar.text)
    bar.undo!!.invoke()
    settled(model) { state -> state.groups.sumOf { it.rows.size } == 0 }
  }

  @Test
  fun a_line_that_cannot_be_told_apart_is_still_one_row() = withModel { model ->
    assertTrue(model.add("made-up dentist friday at 3 and gym at 5"))

    val added = settled(model) { state -> state.groups.sumOf { it.rows.size } == 1 }
    assertEquals(listOf("Made-up dentist and gym at 5"), added.groups.flatMap { it.rows }.map { it.title })
  }

  private suspend fun settled(model: TodoModel, ready: (TodoState) -> Boolean): TodoState = withTimeout(5_000) { model.state.first { it.loaded && ready(it) } }

  private fun withModel(block: suspend (TodoModel) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val job = Job()
        val store = TodoStore(db) { now }
        val doses = DoseStore(db, { now }, store)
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
