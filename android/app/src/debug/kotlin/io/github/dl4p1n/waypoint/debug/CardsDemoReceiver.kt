package io.github.dl4p1n.waypoint.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.core.Formats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug builds only. Rings a made-up reminder card right now, to try the cards with:
 * adb shell am broadcast -n io.github.dl4p1n.waypoint/.debug.CardsDemoReceiver --es card task|exam|reminder|event|followup
 * Add --ez onpc true for the quiet notice a phone posts while the reminder shows on the PC instead.
 */
class CardsDemoReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = WaypointApp.of(context)
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
      try {
        val now = app.repository.now().withSecond(0).withNano(0)
        val (kind, title) =
          when (intent.getStringExtra("card")) {
            "exam" -> ItemKind.Exam to "Made up statistics midterm"
            "reminder" -> ItemKind.Reminder to "Stretch and get some water"
            "event" -> ItemKind.Event to "Study group at the library"
            else -> ItemKind.Task to "Email the advisor about next term"
          }
        // An exam's alert comes 45 minutes before it, so the exam is set for then.
        val due = if (kind == ItemKind.Exam) now.plusMinutes(45) else now
        val item = app.repository.add(Item(0, kind, title, due.toLocalDate(), due.toLocalTime()))
        val followUp = intent.getStringExtra("card") == "followup"
        app.database.reminders().deleteForItem(item.id)
        app.database.reminders().insert(ReminderEntity(itemId = item.id, remindAt = Formats.storeMoment(now)!!, followUp = followUp))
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
