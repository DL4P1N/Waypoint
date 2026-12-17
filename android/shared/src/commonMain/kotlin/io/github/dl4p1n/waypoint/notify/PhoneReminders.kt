package io.github.dl4p1n.waypoint.notify

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.plan.ReminderPlan
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlinx.datetime.LocalDateTime

/**
 * To do's side of the notifications a phone sets ahead: the reminders to set, and a reminder's buttons, writing what
 * the Android app's TodoRepository writes for them. Done is To do's own Done ([TodoStore.finish]: History, and a
 * repeating item moves on to its next date), and Not now brings the reminder back once after 10 minutes, or after the
 * item's own repeat, by moving the reminder that went off (or adding a follow-up when it's gone), as notNow does.
 */
class PhoneReminders(private val db: WaypointDatabase, private val clock: () -> LocalDateTime, private val todo: TodoStore = TodoStore(db, clock)) {
  /** Open items' reminders, soonest first, and their items by id. */
  suspend fun open(): Pair<List<ReminderEntity>, Map<Long, ItemEntity>> {
    val rows = db.reminders().open()
    val items = rows.map { it.itemId }.distinct().mapNotNull { db.items().find(it) }.associateBy { it.id }
    return rows to items
  }

  /** The notifications for those reminders after now. */
  suspend fun planned(now: LocalDateTime = clock()): List<PhoneNotification> {
    val (rows, items) = open()
    return TodoNotifications.plan(rows, items, now)
  }

  /** A reminder's Done. Returns what to say, or null when the item was already done, gone, or a dose. */
  suspend fun done(itemId: Long): String? = todo.finish(itemId)?.let { if (it.recurrence != null) DONE_THIS_TIME else "Done: ${it.title}" }

  /** A reminder's Not now. Returns what to say, or null when the item is done or gone. */
  suspend fun notNow(itemId: Long, reminderId: Long?): String? =
    db.useWriterConnection {
      it.immediateTransaction {
        val item = db.items().find(itemId)?.takeIf { item -> !item.done && !item.canceled } ?: return@immediateTransaction null
        val minutes = TodoNotifications.notNowMinutes(item)
        val at = StoredForms.storeMoment(clock().plusMinutes(minutes.toLong()))!!
        val existing = reminderId?.let { id -> db.reminders().find(id) }?.takeIf { row -> row.itemId == itemId }
        // A plain reminder comes back once, as the follow-up with no Not now; one that keeps reminding keeps its rhythm.
        when {
          existing == null -> db.reminders().insert(ReminderEntity(itemId = itemId, remindAt = at, followUp = true))
          ReminderPlan.notNowFollowsUp(item.repeatMinutes) -> db.reminders().moveAsFollowUp(existing.id, at)
          else -> db.reminders().move(existing.id, at)
        }
        backIn(minutes, item.title)
      }
    }

  companion object {
    /** The Android app's words (Messages.DONE_THIS_TIME and backIn). */
    const val DONE_THIS_TIME = "Done for this time. It comes back on its next date."

    fun backIn(minutes: Int, title: String) = "Back in $minutes minutes: $title"
  }
}
