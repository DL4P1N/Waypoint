package io.github.dl4p1n.waypoint.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.session.SpotForm
import io.github.dl4p1n.waypoint.data.FilterRepository
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.NotesRepository
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.TodoRepository
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Debug builds only. Fills To do (and, in demo, Notes) with made-up items for screenshots, or empties it:
 * adb shell am broadcast -n io.github.dl4p1n.waypoint/.debug.SeedReceiver --es mode seed|clear
 */
class SeedReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = WaypointApp.of(context)
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
      try {
        app.database.clearAllTables()
        when (intent.getStringExtra("mode")) {
          "clear" -> Unit
          "demo" -> demo(app)
          else -> seed(app)
        }
        app.alarms.rearm()
      } finally {
        pending.finish()
      }
    }
  }

  /** A made-up student's week to try the app with, and a reminder that rings two minutes from now. */
  private suspend fun demo(app: WaypointApp) {
    val repo = app.repository
    val now = repo.now()
    val today = now.toLocalDate()
    fun item(kind: ItemKind, title: String, days: Long?, time: LocalTime? = null) =
      Item(0, kind, title, days?.let { today.plusDays(it) }, time)

    val soon = now.plusMinutes(2)
    repo.add(Item(0, ItemKind.Reminder, "Stretch and get some water", soon.toLocalDate(), soon.toLocalTime().withSecond(0).withNano(0)))
    repo.add(item(ItemKind.Task, "Email the advisor about next term", -1))
    repo.add(item(ItemKind.Task, "Take out the recycling", 0).copy(recurrence = Recurrence(RecurrenceUnit.Week)))
    repo.add(item(ItemKind.Reminder, "Call the pharmacy", 0, LocalTime.of(16, 30)))
    val done = repo.add(item(ItemKind.Task, "Do the dishes", 0))
    repo.finish(done.id)
    repo.add(item(ItemKind.Deadline, "Essay draft for English 102", 1, LocalTime.of(23, 59)).copy(remindBeforeMinutes = 24 * 60))
    repo.add(item(ItemKind.Task, "Read chapter 6 for psych", 2))
    repo.add(item(ItemKind.Event, "Study group at the library", 3, LocalTime.of(18, 0)).copy(endTime = LocalTime.of(19, 30)))
    repo.add(item(ItemKind.Exam, "Statistics midterm", 8, LocalTime.of(10, 0)))
    repo.add(item(ItemKind.Reminder, "Pay the phone bill", 12, LocalTime.of(9, 0)).copy(recurrence = Recurrence(RecurrenceUnit.Month)))
    repo.add(item(ItemKind.Task, "Plan a weekend walk", null))
    repo.add(item(ItemKind.Task, "Pick up stamps", null))
    lists(app)
    todoExtras(app)
    notes(app)
    app.sessions.saveSpot(SpotForm("Made up history essay", "the second paragraph", "Find a quote for the intro", "", ""))
    history(app)
    ScheduleDemo.fill(app)
  }

  /** A few things finished on earlier days, so History has rows from more than today. */
  private suspend fun history(app: WaypointApp) {
    val repo = app.repository
    val now = repo.now()
    val log = app.database.history()
    for ((title, daysAgo) in listOf("Wash the bike" to 2L, "Pay the water bill" to 2L, "Take vitamins" to 3L, "Sort old photos" to 4L)) {
      val done = repo.add(Item(0, ItemKind.Task, title, now.toLocalDate().minusDays(daysAgo)))
      repo.finish(done.id)
      log.forItem(done.id).lastOrNull()?.let {
        log.setAction(it.id, HistoryAction.DONE, Formats.storeMoment(now.minusDays(daysAgo).withHour(18 - daysAgo.toInt()))!!)
      }
      app.database.items().find(done.id)?.let { app.database.items().update(it.copy(doneAt = Formats.storeMoment(now.minusDays(daysAgo)))) }
    }
  }

  /**
   * What the To do page shows beyond plain rows: an event and a weekly call today, an exam in two days, an essay
   * with steps, a long capture with its whole text, and a filter of the user's own with two things in it.
   */
  private suspend fun todoExtras(app: WaypointApp) {
    val repo = app.repository
    val today = repo.now().toLocalDate()
    repo.add(Item(0, ItemKind.Event, "Made up dentist appointment", today, LocalTime.of(14, 0), LocalTime.of(15, 0)))
    repo.add(Item(0, ItemKind.Reminder, "Call home", today, LocalTime.of(18, 0), recurrence = Recurrence(RecurrenceUnit.Week)))
    repo.add(Item(0, ItemKind.Exam, "Made up chemistry quiz", today.plusDays(2), LocalTime.of(9, 0)))
    val essay = repo.add(Item(0, ItemKind.Deadline, "History essay", today.plusDays(1), LocalTime.of(17, 0)))
    val outline = repo.add(Item(0, ItemKind.Task, "Make an outline", parentItemId = essay.id))
    repo.finish(outline.id)
    for (step in listOf("Write the first draft", "Find two more sources", "Read it out loud")) repo.add(Item(0, ItemKind.Task, step, parentItemId = essay.id))
    repo.add(
      Item(
        0,
        ItemKind.Task,
        "Ask the made up landlord about the sink…",
        today,
        body = "Ask the made up landlord about the sink. It drips at night, and the cabinet under it is getting damp, so it may need a plumber before the weekend.",
      )
    )
    val filters = FilterRepository(app.database, TodoRepository.systemNow)
    filters.ensurePersonal()
    val work = filters.create("Work").filter ?: return
    repo.add(Item(0, ItemKind.Task, "Send the made up weekly report", today.plusDays(1), filterId = work.id))
    repo.add(Item(0, ItemKind.Task, "Book the team room", null, filterId = work.id))
  }

  /** A few made-up notes, one in a folder inside another. */
  private suspend fun notes(app: WaypointApp) {
    val notes = NotesRepository(app.database, Now { app.repository.now() })
    val school = notes.createFolder("School", null).id
    val psych = notes.createFolder("Psych 101", school).id
    notes.create(
      "Chapter 6 reading",
      lines(
        "## Memory", "", "Three stages:", "", "1. Encoding", "2. Storage", "3. Retrieval", "",
        "> Sleep helps **storage** more than cramming.", "", "- [ ] Make flash cards", "- [ ] Ask about the *spacing effect* in class",
      ),
      psych,
    )
    notes.create("Soup to try", lines("Lentils, carrots, an onion and some cumin. Simmer about 30 minutes."), null)
    notes.create(
      "Hike packing ideas",
      lines("# Hike packing ideas", "", "- Water, two bottles", "- Trail mix", "- Rain jacket", "", "- [ ] Charge the phone", "- [x] Find the map"),
      null,
    )
  }

  private fun lines(vararg text: String) = text.joinToString("\n", postfix = "\n")

  private suspend fun seed(app: WaypointApp) {
    val repo = app.repository
    val today = repo.now().toLocalDate()
    fun item(kind: ItemKind, title: String, days: Long?, time: LocalTime? = null) =
      Item(0, kind, title, days?.let { today.plusDays(it) }, time)

    repo.add(item(ItemKind.Task, "Return the made up library book", -2))
    repo.add(item(ItemKind.Reminder, "Call the made up dentist", 0, LocalTime.of(15, 0)))
    repo.add(item(ItemKind.Task, "Water the plants", 0).copy(recurrence = Recurrence(RecurrenceUnit.Day)))
    val done = repo.add(item(ItemKind.Task, "Fold the laundry", 0))
    repo.finish(done.id)
    repo.add(item(ItemKind.Deadline, "Lab report for Chem 101", 1, LocalTime.of(23, 59)))
    repo.add(item(ItemKind.Event, "Study group at the library", 3, LocalTime.of(18, 0)).copy(endTime = LocalTime.of(19, 30)))
    repo.add(item(ItemKind.Exam, "Made up biology midterm", 9, LocalTime.of(10, 0)))
    repo.add(item(ItemKind.Task, "Plan a weekend walk", null))
    repo.add(item(ItemKind.Task, "Pick up stamps", null))
    history(app)
    lists(app)
    todoExtras(app)
  }

  /** Shopping and two made-up lists, one with things checked, so Start over shows. */
  private suspend fun lists(app: WaypointApp) {
    val lists = app.lists
    lists.addToList(Lists.SHOPPING, listOf("Oat milk", "Bananas", "Dish soap"))
    lists.addToList("Packing", listOf("Sunscreen", "Phone charger", "Rain jacket", "Water bottle"))
    lists.addToList("Morning routine", listOf("Make the bed", "Drink a glass of water", "Stretch for five minutes"))
    val packing = lists.observeOverview().first().first { it.name == "Packing" }
    packing.entries.take(2).forEach { lists.setDone(it, true) }
  }
}
