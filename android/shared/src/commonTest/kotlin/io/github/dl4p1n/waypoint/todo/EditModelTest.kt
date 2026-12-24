package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.doses.DoseStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** The add and edit form on the shared database: Save, its guard against a second tap, and Undo. All made up. */
class EditModelTest {
  private val now = LocalDateTime(2026, 12, 8, 9, 30, 0)

  @Test
  fun a_double_tap_on_add_makes_one_item_and_undo_takes_it_off() = withModel { store, model ->
    model.openEdit()
    val form = model.edit.value!!
    assertTrue(form.state.value.loaded && form.state.value.isNew)
    form.save()
    assertEquals("It needs a title.", form.state.value.problem)

    form.edit { it.copy(title = "Made-up dentist") }
    assertNull(form.state.value.problem)
    form.setKind(ItemKind.Reminder)
    assertEquals(now.date, form.state.value.draft.date)
    form.setDate(LocalDate(2026, 12, 11))
    form.save()
    assertTrue(form.state.value.saving)
    form.save()
    closed(model)
    assertEquals(listOf("Made-up dentist"), titles(store))
    val bar = bar(model)
    assertEquals("Added Made-up dentist to To do, for Fri, Dec 11", bar.text)
    bar.undo!!()
    assertTrue(titles(store).isEmpty())
  }

  @Test
  fun a_save_is_undone_and_a_typo_leaves_the_monthly_day() = withModel { store, model ->
    // The 31st, on Feb 28 this month: the repeat still means the 31st.
    val id = store.add(ItemEntity(kind = "Reminder", title = "Made-up rnet", dueDate = "2027-02-28", recurrence = "Month/1/31")).id
    val form = open(model, id)
    assertEquals(RecurrenceUnit.Month, form.state.value.draft.repeatUnit)
    form.edit { it.copy(title = "Made-up rent") }
    form.save()
    closed(model)
    assertEquals("Made-up rent" to "Month/1/31", store.find(id)!!.let { it.title to it.recurrence })
    val bar = bar(model)
    assertEquals("Saved Made-up rent", bar.text)
    bar.undo!!()
    assertEquals("Made-up rnet", store.find(id)!!.title)
  }

  @Test
  fun the_forms_menu_stops_reminders_finishes_and_deletes() = withModel { store, model ->
    val id = store.add(ItemEntity(kind = "Reminder", title = "Made-up call", dueDate = "2026-12-09")).id
    var form = open(model, id)
    assertTrue(form.state.value.mayHaveReminders)
    form.stopReminders()
    closed(model)
    assertEquals("No more reminders for Made-up call", bar(model).text)
    assertTrue(store.snapshot(id)!!.reminders.isEmpty())

    form = open(model, id)
    assertEquals("Mark done", form.finishLabel())
    form.finishOrReopen()
    closed(model)
    assertTrue(store.find(id)!!.done)

    form = open(model, id)
    assertEquals("Reopen", form.finishLabel())
    form.delete()
    closed(model)
    assertTrue(store.find(id)!!.canceled)
  }

  @Test
  fun steps_are_kept_as_they_are_added() = withModel { store, model ->
    val id = store.add(ItemEntity(kind = "Task", title = "Made-up project")).id
    val form = open(model, id)
    assertTrue(form.state.value.canHaveSteps)
    form.addStep("  ")
    form.addStep(" First made-up part ")
    val steps = withTimeout(5_000) { form.steps.first { it.isNotEmpty() } }
    assertEquals(listOf("First made-up part"), steps.map { it.title })
    assertFalse(open(model, steps.single().id).state.value.canHaveSteps)
    // One that's gone closes by itself.
    model.openEdit(999)
    closed(model)
  }

  @Test
  fun a_doses_box_is_its_took_it() = withModel { store, model ->
    val id = store.add(ItemEntity(kind = "Reminder", title = "Made-up vitamin", dueDate = "2026-12-08", dueTime = "08:00", recurrence = "Day/1/", dose = true)).id
    assertEquals("Took it", open(model, id).finishLabel())
    model.toggleDone(store.find(id)!!)
    val bar = bar(model)
    assertEquals("Made-up vitamin: marked taken at 9:30 AM.", bar.text)
    assertNull(bar.undo)
    assertEquals("2026-12-09", store.find(id)!!.dueDate)

    clearBar(model)
    assertTrue(model.add("did I take my vitamin?"))
    assertEquals("Yes, at 9:30 AM today.", bar(model).text)
    clearBar(model)
    model.setDose(store.find(id)!!, false)
    assertEquals("Made-up vitamin is a plain reminder again.", bar(model).text)
  }

  @Test
  fun a_dose_taken_while_the_form_is_open_stays_taken_after_save_and_undo_goes_back_to_just_before() = withModel { store, model ->
    val id = store.add(ItemEntity(kind = "Reminder", title = "Made-up vitamin", dueDate = "2026-12-08", dueTime = "08:00", recurrence = "Day/1/", dose = true)).id
    val form = open(model, id)
    // Took it from its notification while the form is open.
    assertTrue(doses(store).take(id)!!.recorded)
    assertEquals("2026-12-09", store.find(id)!!.dueDate)

    form.edit { it.copy(title = "Made-up vitamin D") }
    form.save()
    closed(model)
    val saved = store.find(id)!!
    assertEquals("Made-up vitamin D" to "2026-12-09", saved.title to saved.dueDate)
    assertEquals(listOf("2026-12-09T08:00:00"), store.snapshot(id)!!.reminders.map { it.remindAt })

    // Undo puts back the title, and keeps the dose as taken.
    bar(model).undo!!()
    withTimeout(5_000) { while (store.find(id)!!.title != "Made-up vitamin") kotlinx.coroutines.delay(10) }
    assertEquals("2026-12-09", store.find(id)!!.dueDate)
  }

  @Test
  fun a_task_finished_elsewhere_while_the_form_is_open_stays_finished() = withModel { store, model ->
    val id = store.add(ItemEntity(kind = "Task", title = "Made-up form", dueDate = "2026-12-09", dueTime = "15:00")).id
    val form = open(model, id)
    // Finished on the PC, and the sync brings it in.
    store.finish(id)

    form.edit { it.copy(time = kotlinx.datetime.LocalTime(16, 0)) }
    form.save()
    closed(model)
    val saved = store.find(id)!!
    assertTrue(saved.done)
    assertEquals("16:00" to "Made-up form", saved.dueTime to saved.title)
  }

  @Test
  fun a_date_picked_in_the_form_is_saved_over_one_that_moved_elsewhere() = withModel { store, model ->
    val id = store.add(ItemEntity(kind = "Reminder", title = "Made-up bins", dueDate = "2026-12-09", recurrence = "Week/1/")).id
    val form = open(model, id)
    store.finish(id)
    assertEquals("2026-12-16", store.find(id)!!.dueDate)

    form.setDate(LocalDate(2026, 12, 11))
    form.save()
    closed(model)
    assertEquals("2026-12-11", store.find(id)!!.dueDate)
  }

  private suspend fun open(model: TodoModel, id: Long): EditModel {
    clearBar(model)
    model.openEdit(id)
    return assertNotNull(model.edit.value).also { form -> withTimeout(5_000) { form.state.first { it.loaded } } }
  }

  private suspend fun clearBar(model: TodoModel) {
    model.closeBar()
    withTimeout(5_000) { model.state.first { it.bar == null } }
  }

  /** The next thing the bar says. The state follows a change a moment later, so it's waited for. */
  private suspend fun bar(model: TodoModel): TodoBar = withTimeout(5_000) { model.state.first { it.bar != null }.bar!! }

  private suspend fun closed(model: TodoModel) = withTimeout(5_000) { model.edit.first { it == null } }

  private suspend fun titles(store: TodoStore) = TodoRows.visible(store.observe().first(), now.date, hideDone = false).map { it.title }

  private var doseStore: DoseStore? = null

  private fun doses(store: TodoStore) = doseStore!!

  private fun withModel(block: suspend (TodoStore, TodoModel) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val job = Job()
        val store = TodoStore(db) { now }
        val doses = DoseStore(db, { now }, store).also { doseStore = it }
        val model = TodoModel(store, doses, CoroutineScope(coroutineContext + job)) { now.date }
        try {
          block(store, model)
        } finally {
          job.cancelAndJoin()
        }
      }
    } finally {
      db.close()
    }
  }
}
