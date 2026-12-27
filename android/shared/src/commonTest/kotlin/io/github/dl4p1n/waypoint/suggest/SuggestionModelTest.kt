package io.github.dl4p1n.waypoint.suggest

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.RegularEntryEntity
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.evening.WorkHoursEntity
import io.github.dl4p1n.waypoint.data.extras.WaitingOnEntity
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.evening.WeeklyHours
import io.github.dl4p1n.waypoint.evening.Work
import io.github.dl4p1n.waypoint.sessions.Activation
import io.github.dl4p1n.waypoint.sessions.Session
import io.github.dl4p1n.waypoint.sessions.SessionModel
import io.github.dl4p1n.waypoint.sessions.SessionStatus
import io.github.dl4p1n.waypoint.sessions.SessionStore
import io.github.dl4p1n.waypoint.todo.TodoStore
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/**
 * The suggestion at the top of the iPhone's To do, put together as the app does: the suggestion, its store and the
 * Start session over one database. The rules themselves are in the shared cases (SuggestionVectorsTest); these are
 * what the buttons do. All made up.
 */
class SuggestionModelTest {
  private var now = LocalDateTime(2026, 11, 9, 10, 0)

  private class Parts(val db: WaypointDatabase, val todo: TodoStore, val store: SuggestionStore, val sessions: SessionModel, val sessionStore: SessionStore, val model: SuggestionModel, val said: MutableList<String>, val evening: EveningStore)

  @Test
  fun not_now_passes_the_suggestion_on_for_the_rest_of_today_and_the_next_one_shows() = withModel {
    task("Made-up essay", "2026-11-09")
    task("Made-up laundry", "2026-11-10")

    val first = shown { it.pick != null }
    assertEquals("Made-up essay", first.pick?.item?.title)
    assertEquals("Due today", first.pick?.reason)
    assertFalse(first.showsStart, "the card has its own Start")

    model.notNow()
    assertEquals("Made-up laundry", shown { it.pick?.item?.title != "Made-up essay" }.pick?.item?.title)

    // Still passed on that evening, and up for offer again the next day.
    now = LocalDateTime(2026, 11, 9, 21, 0)
    assertEquals(1, store.skipped(now).size)
    now = LocalDateTime(2026, 11, 10, 8, 0)
    assertTrue(store.skipped(now).isEmpty())
    // The laundry is today's now and comes first; with that passed on too, yesterday's essay is offered again.
    model.notNow()
    assertEquals("Made-up essay", shown { it.pick?.item?.title != "Made-up laundry" }.pick?.item?.title)
  }

  @Test
  fun start_on_the_card_begins_a_session_on_the_suggestion_and_the_card_steps_aside() = withModel {
    val essay = task("Made-up essay", "2026-11-09")
    shown { it.pick != null }

    model.start()
    val session = session { it?.status == SessionStatus.Active }!!
    assertEquals(essay, session.itemId)
    assertEquals(SuggestionCard.SUGGESTED_METHOD, session.method)
    assertEquals(Suggestion(showsStart = false), shown { !it.showsCard })
  }

  @Test
  fun pausing_a_session_leaves_its_task_out_of_the_suggestion_for_a_quarter_of_an_hour() = withModel {
    task("Made-up essay", "2026-11-09")
    shown { it.pick != null }
    model.start()
    session { it?.status == SessionStatus.Active }

    sessions.pause()
    session { it?.status == SessionStatus.Paused }
    val after = shown { it.showsStart }
    assertNull(after.pick, "the task just paused isn't offered straight back")

    now = LocalDateTime(2026, 11, 9, 10, 14)
    assertEquals(1, store.declined(now).size)

    now = LocalDateTime(2026, 11, 9, 10, 16)
    model.refresh()
    assertEquals("Made-up essay", shown { it.pick != null }.pick?.item?.title)
  }

  @Test
  fun i_have_15_minutes_and_low_energy_say_why_and_start_what_they_picked() = withModel {
    val email = task("Email the made-up club", "2026-11-09")

    model.energy(EnergyLevel.FifteenMinutes).join()
    val quick = session { it?.status == SessionStatus.Active }!!
    assertEquals(email, quick.itemId)
    assertEquals(SuggestionCard.ENERGY_METHOD, quick.method)
    val pick = EnergyPicks.pick(listOf(todo.observe().first().single().toSuggestItem()), EnergyLevel.FifteenMinutes, now.date, emptySet())!!
    assertEquals(EnergyPicks.reply(EnergyLevel.FifteenMinutes, pick), said.first())
    assertTrue(said.first().startsWith(EnergyPicks.heading(EnergyLevel.FifteenMinutes)), said.first())

    sessions.end()
    session { it == null }
    model.energy(EnergyLevel.LowEnergy).join()
    assertEquals(SuggestionCard.ENERGY_METHOD, session { it?.status == SessionStatus.Active }!!.method)
    assertTrue(said.any { it.startsWith(EnergyPicks.heading(EnergyLevel.LowEnergy)) }, said.toString())
  }

  @Test
  fun the_rows_start_begins_on_the_most_pressing_thing() = withModel {
    task("Made-up laundry", null)
    val essay = task("Made-up essay", "2026-11-12")

    model.rowStart().join()
    val session = session { it?.status == SessionStatus.Active }!!
    assertEquals(essay, session.itemId)
    assertEquals(SuggestionCard.MENU_METHOD, session.method)
  }

  @Test
  fun what_waits_on_someone_isnt_suggested_until_its_follow_up_day() = withModel {
    val refund = task("Refund for the made-up headphones", "2026-11-09")
    db.waiting().insert(WaitingOnEntity(itemId = refund, who = "the made-up shop", since = "2026-11-02T09:00:00", followUpOn = "2026-11-16"))

    assertNull(shown { true }.pick)
    model.rowStart().join()
    model.energy(EnergyLevel.FifteenMinutes).join()
    assertNull(sessionStore.current())
    assertEquals(listOf(Activation.NOTHING_TO_PICK), said)

    // The follow-up day changes, and it's back without anything else changing.
    db.waiting().update(db.waiting().find(refund)!!.copy(followUpOn = "2026-11-09"))
    assertEquals(refund, shown { it.pick != null }.pick?.item?.id)
  }

  @Test
  fun a_class_on_the_regular_schedule_holds_the_suggestion_back() = withModel {
    task("Made-up essay", "2026-11-09")
    assertNotNull(shown { true }.pick)

    db.regularSchedule().insert(
      RegularEntryEntity(name = "CS 101", type = "Class", days = "Monday", startTime = "09:00", endTime = "10:50", travelMinutes = 10, addedAt = "2026-11-01T09:00:00")
    )
    assertEquals("Class until 10:50 AM. A suggestion will be here after.", shown { it.busyLine != null }.busyLine)
  }

  @Test
  fun what_the_regular_schedule_has_going_is_called_what_it_is() = withModel {
    task("Made-up essay", "2026-11-09")
    assertNotNull(shown { true }.pick)

    var id = 0L
    for ((type, name, said) in
      listOf(
        Triple("Shift", "Library desk", "Work"),
        Triple("Appointment", "Physical therapy", "Physical therapy"),
        Triple("Event", "soccer practice", "Soccer practice"),
        Triple("Event", "Made-up club's yearly planning meeting", "Busy"),
      )) {
      if (id != 0L) db.regularSchedule().remove(id, "2026-11-01T09:00:00")
      id = db.regularSchedule().insert(RegularEntryEntity(name = name, type = type, days = "Monday", startTime = "09:00", endTime = "10:50", addedAt = "2026-11-01T09:00:00"))
      val line = "$said until 10:50 AM. A suggestion will be here after."
      assertEquals(line, shown { it.busyLine == line }.busyLine)
    }
  }

  @Test
  fun the_wind_down_holds_the_suggestion_back_as_on_the_pc() = withModel {
    task("Made-up essay", "2026-11-09")
    // Tuesday's shift puts bed at 11:00 PM on Monday, and the first stage 90 minutes before that.
    db.evening().insertWeekly(WorkHoursEntity(day = "Tuesday", startTime = "08:00", endTime = "16:00"))
    now = LocalDateTime(2026, 11, 9, 21, 29)
    model.refresh()
    shown { it.pick != null }

    now = LocalDateTime(2026, 11, 9, 21, 30)
    model.refresh()
    val hidden = shown { it.pick == null }
    assertNull(hidden.busyLine)
    assertTrue(hidden.showsStart, "the row keeps its Start, as the PC's does")

    // With Bedtime reminders off there's no wind-down to step aside for.
    evening.setReminders(false)
    model.refresh()
    assertNotNull(shown { it.pick != null }.pick)
    evening.setReminders(true)
    model.refresh()
    shown { it.pick == null }

    // An hour after bedtime it's over.
    now = LocalDateTime(2026, 11, 10, 0, 0)
    model.refresh()
    assertNotNull(shown { it.pick != null }.pick)
  }

  @Test
  fun a_work_shift_holds_the_suggestion_back() = withModel {
    task("Made-up essay", "2026-11-09")
    assertNotNull(shown { true }.pick)

    db.evening().insertWeekly(WorkHoursEntity(day = "Monday", startTime = "09:00", endTime = "12:00"))
    assertEquals("Work until 12:00 PM. A suggestion will be here after.", shown { it.busyLine != null }.busyLine)
  }

  @Test
  fun with_nothing_to_pick_it_says_so_once() = withModel {
    model.energy(EnergyLevel.FifteenMinutes).join()
    model.energy(EnergyLevel.LowEnergy).join()
    model.rowStart().join()
    assertEquals(listOf(Activation.NOTHING_TO_PICK), said.filter { it == Activation.NOTHING_TO_PICK })
    assertNull(sessionStore.current())
  }

  @Test
  fun the_sizes_are_learned_from_the_sessions_that_were_finished() = withModel {
    assertEquals(SuggestionHabits(), store.habits(now))

    // Five sittings of 25 minutes on plain tasks, one a day.
    for (day in 2..6) {
      val id = task("Made-up chore $day", null)
      now = LocalDateTime(2026, 11, day, 9, 0)
      sessionStore.start(id)
      sessionStore.didIt()
      now = LocalDateTime(2026, 11, day, 9, 25)
      var presses = 0
      while (sessionStore.active() != null && presses++ < 10) sessionStore.didIt()
      assertNull(sessionStore.active())
    }
    now = LocalDateTime(2026, 11, 9, 10, 0)
    assertEquals(25, store.habits(now).learnedTaskMinutes)
  }

  private suspend fun Parts.task(title: String, due: String?) = todo.add(ItemEntity(kind = "Task", title = title, dueDate = due)).id

  private suspend fun Parts.shown(ready: (Suggestion) -> Boolean): Suggestion = withTimeout(5_000) { model.state.first { it != null && ready(it) }!! }

  private suspend fun Parts.session(ready: (Session?) -> Boolean): Session? = withTimeout(5_000) { sessions.state.first { ready(it.session) }.session }

  private fun withModel(block: suspend Parts.() -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      runBlocking {
        val job = Job()
        val scope = CoroutineScope(coroutineContext + job)
        val todo = TodoStore(db) { now }
        val store = SuggestionStore(db, MemoryKeyValues())
        val said = mutableListOf<String>()
        val sessionStore = SessionStore(db, { now }, finish = { todo.finish(it) }, onPause = { id, at -> store.decline(ItemRefs.of(id), at) })
        val sessions = SessionModel(sessionStore, scope, { now })
        // No ticking: the clock here only moves when a test moves it.
        val evening = EveningStore(db, { now }, EveningLocal(MemoryKeyValues()), { TimeZone.UTC })
        val around =
          SuggestionAround(
            db,
            shifts = { day -> Work.shiftsOn(day, db.evening().weekly().map { WeeklyHours(Work.WEEK.first { d -> Work.dayName(d) == it.day }, LocalTime.parse(it.startTime), LocalTime.parse(it.endTime)) }, emptyList(), 0) },
            bedtime = { evening.bedtimeSchedule() },
          )
        val model = SuggestionModel(todo, store, sessions, around, scope, say = { said += it }, tickMillis = 0)
        // Something is always watching, as the page is.
        scope.launch { model.state.collect {} }
        try {
          Parts(db, todo, store, sessions, sessionStore, model, said, evening).block()
        } finally {
          job.cancelAndJoin()
        }
      }
    } finally {
      db.close()
    }
  }
}
