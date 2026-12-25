package io.github.dl4p1n.waypoint.spots

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.session.JsonStrings
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.core.session.SpotCheck
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.data.session.SessionEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDateTime

/**
 * Save my spot on the database as the iPhone opens it, and its form: the handoffs row, the next step asked for after,
 * and the task the project comes from, as the Android app's. All the data is made up.
 */
class SpotStoreTest {
  private var now = LocalDateTime(2026, 12, 9, 22, 30, 0)

  @Test
  fun a_spot_is_kept_as_the_pc_keeps_it() = withStore { db, store ->
    val saved = store.save(SpotForm(" Made up essay ", "page 2", " ", "https://docs.example.com/essay\n\n", "ask about the quote\nhttp://made.up/notes"))

    assertIs<SpotCheck.Ready>(saved)
    val row = db.savedSpots().newestFirst().single()
    assertEquals("Made up essay", row.project)
    assertEquals("page 2", row.stopped)
    assertNull(row.next)
    assertEquals(listOf("https://docs.example.com/essay", "http://made.up/notes"), JsonStrings.read(row.links))
    assertEquals(listOf("ask about the quote"), JsonStrings.read(row.thoughts))
    assertEquals("2026-12-09T22:30:00", row.createdAt)
    assertEquals(now, store.lastSaved())
  }

  @Test
  fun an_empty_form_saves_nothing() = withStore { db, store ->
    assertEquals(SpotCheck.Problem(SavedSpots.EMPTY), store.save(SpotForm("", " ", "", "", "")))
    assertTrue(db.savedSpots().newestFirst().isEmpty())
    assertNull(store.lastSaved())
  }

  @Test
  fun the_next_step_goes_on_the_spot_that_asked_within_the_hour() = withStore { db, store ->
    store.save(SpotForm("Made up essay", "page 2", "", "", ""))
    assertNull(store.setNext("  "))
    assertEquals("Saved. Next time on Made up essay: Write the topic sentence", store.setNext(" Write the topic sentence "))
    assertEquals("Write the topic sentence", db.savedSpots().newestFirst().single().next)
    // It has one now, so nothing is waiting.
    assertNull(store.setNext("Something else"))

    store.save(SpotForm("Made up lab report", "the graph", "", "", ""))
    now = LocalDateTime(2026, 12, 9, 23, 31, 0)
    assertNull(store.setNext("Label the graph"))
  }

  @Test
  fun the_project_left_empty_is_the_task_a_session_is_on() = withStore { db, store ->
    assertNull(store.workingOn())
    val item = db.items().insert(ItemEntity(kind = ItemKind.Task.name, title = "Made up essay"))
    db.sessions().insert(session(item, "2026-12-09T22:00:00"))
    assertEquals("Made up essay", store.workingOn())
    assertEquals("Made up essay", assertIs<SpotCheck.Ready>(store.save(SpotForm("", "page 2", "", "", ""))).project)

    // Its task finished elsewhere: the session is over.
    db.items().update(db.items().find(item)!!.copy(done = true))
    assertNull(store.workingOn())
  }

  @Test
  fun a_session_left_alone_too_long_is_not_what_is_being_worked_on() = withStore { db, store ->
    val item = db.items().insert(ItemEntity(kind = ItemKind.Task.name, title = "Made up essay"))
    db.sessions().insert(session(item, "2026-12-09T09:00:00", touched = "2026-12-09T10:31:00"))
    assertEquals("Made up essay", store.workingOn())
    now = LocalDateTime(2026, 12, 9, 22, 32, 0)
    assertNull(store.workingOn())
  }

  @Test
  fun the_form_saves_and_then_asks_for_the_next_step() = withStore { db, store ->
    val said = ArrayList<String>()
    var saves = 0
    val model = SpotModel(store, CoroutineScope(Dispatchers.Unconfined)) { saves++ }

    model.open { said += it }
    model.until { it.open }
    model.save()
    assertEquals(SavedSpots.EMPTY, model.until { it.problem != null }.problem)
    assertEquals(0, saves)

    model.edit(SpotForm("Made up essay", "page 2", "", "", ""))
    // Typing answers the problem.
    assertNull(model.state.value.problem)
    model.save()
    val asked = model.until { it.question != null }
    assertEquals("Saved your spot on Made up essay. What's the next thing to do when you come back?", asked.question)
    assertTrue(asked.open)
    assertEquals(1, saves)
    assertTrue(said.isEmpty())

    model.editNext("Write the topic sentence")
    model.saveNext()
    model.until { !it.open }
    assertEquals(listOf("Saved. Next time on Made up essay: Write the topic sentence"), said)
    assertEquals("Write the topic sentence", db.savedSpots().newestFirst().single().next)
  }

  @Test
  fun a_spot_saved_with_its_next_step_closes_the_form_and_says_so() = withStore { _, store ->
    val said = CompletableDeferred<String>()
    val model = SpotModel(store, CoroutineScope(Dispatchers.Unconfined))
    model.open { said.complete(it) }
    model.edit(SpotForm("Made up essay", "", "Write the topic sentence", "", ""))
    model.save()
    model.until { !it.open }
    assertEquals("Saved your spot on Made up essay. Next time: Write the topic sentence", said.await())
  }

  @Test
  fun opened_again_while_open_keeps_what_is_typed_and_closing_it_forgets() = withStore { db, store ->
    val item = db.items().insert(ItemEntity(kind = ItemKind.Task.name, title = "Made up essay"))
    db.sessions().insert(session(item, "2026-12-09T22:00:00"))
    val model = SpotModel(store, CoroutineScope(Dispatchers.Unconfined))
    model.open {}
    // The task being worked on is filled in.
    val filled = model.until { it.form.project == "Made up essay" }
    model.edit(filled.form.copy(stopped = "page 2"))
    model.open {}
    assertEquals("page 2", model.state.value.form.stopped)

    model.close()
    assertEquals(false, model.state.value.open)
    model.open {}
    assertEquals("", model.until { it.form.project == "Made up essay" }.form.stopped)
    assertTrue(db.savedSpots().newestFirst().isEmpty())
  }

  private suspend fun SpotModel.until(ready: (SpotUi) -> Boolean): SpotUi = withTimeout(30_000) { state.first(ready) }

  private fun session(item: Long, started: String, touched: String? = null) =
    SessionEntity(
      itemId = item,
      taskTitle = "Made up essay",
      action = "Open it",
      status = "Active",
      startedAt = started,
      begunAt = null,
      endedAt = null,
      stoppingNote = null,
      resource = null,
      method = "todo",
      stepId = null,
      queue = "[]",
      promptAt = null,
      promptKind = null,
      smallerCount = 0,
      touchedAt = touched,
      wentStale = false,
    )

  @Test
  fun saved_spots_are_listed_newest_first_with_the_day_and_where_it_stopped() = withStore { _, store ->
    assertTrue(store.observeRows().first().isEmpty())
    store.save(SpotForm("Made up essay", "page 2", "Write the topic sentence", "", ""))
    now = LocalDateTime(2026, 12, 10, 9, 0, 0)
    store.save(SpotForm("Lab report", "", "Label the graph", "", ""))
    assertEquals(listOf("Lab report" to "Dec 10", "Made up essay" to "Dec 9  ·  page 2"), store.observeRows().first().map { it.project to it.line })
    assertEquals("Dec 8", SavedSpotRow.line(LocalDateTime(2026, 12, 8, 14, 5), ""))
  }

  private fun withStore(block: suspend (WaypointDatabase, SpotStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking { block(db, SpotStore(db, { now })) }
    } finally {
      db.close()
    }
  }
}
