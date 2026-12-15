package io.github.dl4p1n.waypoint.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.core.Formats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug builds only. Rings a made-up reminder card right now, to try the cards with:
 * adb shell am broadcast -n io.github.dl4p1n.waypoint/.debug.CardsDemoReceiver --es card task|exam|reminder|event|followup|dose|waiting
 * Add --ez onpc true for the quiet notice a phone posts while the reminder shows on the PC instead.
 */
class CardsDemoReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = WaypointApp.of(context)
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
      try {
        val now = app.repository.now().withSecond(0).withNano(0)
        val card = intent.getStringExtra("card")
        val (kind, title) =
          when (card) {
            "exam" -> ItemKind.Exam to "Made up statistics midterm"
            "reminder" -> ItemKind.Reminder to "Stretch and get some water"
            "event" -> ItemKind.Event to "Study group at the library"
            "dose" -> ItemKind.Reminder to "Take the made up vitamin"
            "waiting" -> ItemKind.Task to "Ask about the made up extension"
            else -> ItemKind.Task to "Email the advisor about next term"
          }
        // An exam's alert comes 45 minutes before it, so the exam is set for then.
        val due = if (kind == ItemKind.Exam) now.plusMinutes(45) else now
        val recurs = if (card == "dose") Recurrence(RecurrenceUnit.Day) else null
        val item = app.repository.add(Item(0, kind, title, due.toLocalDate(), due.toLocalTime(), recurrence = recurs))
        if (card == "dose") app.doses.setDose(item.id, true)
        val followUp = card == "followup"
        app.database.reminders().deleteForItem(item.id)
        if (card == "waiting") {
          // Waiting since a few days ago, and its follow-up day is today.
          app.waiting.mark(item.id, "Prof. Ash", null, "ash@example.edu")
          app.database.waiting().find(item.id)?.let { app.database.waiting().update(it.copy(followUpOn = now.toLocalDate().toString(), since = Formats.storeMoment(now.minusDays(3))!!)) }
          app.database.reminders().deleteForItem(item.id)
          val wait = app.waiting.find(item.id)!!
          app.database.reminders().insert(ReminderEntity(itemId = item.id, remindAt = Formats.storeMoment(now)!!, message = WaitingOn.nudgeMessage(wait)))
        } else {
          app.database.reminders().insert(ReminderEntity(itemId = item.id, remindAt = Formats.storeMoment(now)!!, followUp = followUp))
        }
        if (intent.getBooleanExtra("onpc", false)) {
          val fired = app.repository.fireDue()
          fired.forEach { app.cards.shown(it) }
          app.notifier.showOnPc(fired, now)
        } else app.catchUp()
      } finally {
        pending.finish()
      }
    }
  }
}
