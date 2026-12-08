package io.github.dl4p1n.waypoint.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.data.HistoryAction
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug builds only. Fills To do with made-up items for screenshots, or empties it:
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
    history(app)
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
  }
}
