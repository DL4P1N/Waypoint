package io.github.dl4p1n.waypoint.notify

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.plan.ReminderPlan
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.doses.DoseAnswer
import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/**
 * To do's side of the notifications a phone sets ahead: the reminders to set, and a reminder's buttons, writing what
 * the Android app's TodoRepository writes for them. Done is To do's own Done ([TodoStore.finish]: History, and a
 * repeating item moves on to its next date), and Not now brings the reminder back once after 10 minutes, or after the
 * item's own repeat, by moving the reminder that went off (or adding a follow-up when it's gone), as notNow does.
 * A dose's Took it, Not now and Skip are [DoseStore]'s.
 */
class PhoneReminders(
  private val db: WaypointDatabase,
  private val clock: () -> LocalDateTime,
  private val todo: TodoStore = TodoStore(db, clock),
  private val doses: DoseStore = DoseStore(db, clock, todo),
) {
  /** Doses whose day went by move on first, since nothing wakes the app at midnight to do it ([DoseStore.catchUp]). */
  suspend fun catchUp() = doses.catchUp()

  /** Open items' reminders, soonest first, and their items by id. */
  suspend fun open(): Pair<List<ReminderEntity>, Map<Long, ItemEntity>> {
    val rows = db.reminders().open()
    val items = rows.map { it.itemId }.distinct().mapNotNull { db.items().find(it) }.associateBy { it.id }
    return rows to items
  }

  /** When an open item is due, as stored, to tell whether it's still where it was; null when it's done, deleted or a dose. */
  suspend fun dueIfOpen(itemId: Long): String? =
    db.items().find(itemId)?.takeIf { !it.done && !it.canceled && !Doses.isDose(it) }?.let { "${it.dueDate.orEmpty()} ${it.dueTime.orEmpty()}" }

  /** The notifications for those reminders, and the doses' (their next days too), after now. */
  suspend fun planned(now: LocalDateTime = clock()): List<PhoneNotification> {
    val (rows, items) = open()
    return TodoNotifications.plan(rows, items, now) + DoseNotifications.plan(doses.open(), rows, now, doses.stillToAsk())
  }

  /**
   * What to show for the reminders that came after [since] and by [now], while notifications were off
   * ([MissedReminders]): each item's latest, leaving out those already [shown]. One that keeps reminding comes again by
   * itself.
   */
  suspend fun missed(since: LocalDateTime, now: LocalDateTime, shown: Collection<String>): List<PhoneNotification> {
    val (rows, items) = open()
    val came =
      (TodoNotifications.plan(rows, items.filterValues { it.repeatMinutes == null }, since) + DoseNotifications.plan(doses.open(), rows, since, doses.stillToAsk()))
        .filter { it.at <= now && it.id !in shown }
        .sortedBy { it.at }
        .associateBy { it.extras[PhoneActions.ITEM] }
        .values
        .toList()
    val (cards, note) = MissedReminders.split(came, now, { it.at }, { DoseNotifications.cardOf(it.id)?.day == now.date })
    if (note.isEmpty()) return cards
    val extras = mapOf(PhoneActions.PAGE to TodoNotifications.PAGE)
    return cards + PhoneNotification(MissedReminders.ID, now, MissedReminders.title(note.size), MissedReminders.body(note.map { it.title }), PhoneKind.Todo, extras = extras)
  }

  /**
   * A reminder's Done. Returns what to say, or null when the item was already done or gone. On a card that went out
   * before its item was marked as a dose, it's Took it.
   */
  suspend fun done(itemId: Long): String? {
    if (db.items().find(itemId)?.let(Doses::isDose) == true) {
      doses.catchUp()
      doses.take(itemId)?.let { return it.text }
    }
    return todo.finish(itemId)?.let { if (it.recurrence != null) DONE_THIS_TIME else "Done: ${it.title}" }
  }

  /**
   * An answer on a dose's card, for the day the card was for. After Not now, the reminder that went off is gone, as
   * Android drops it when it goes out, so only the one coming back is left. Returns what to say.
   */
  suspend fun answerDose(itemId: Long, day: LocalDate, answer: DoseAnswer, followUp: Boolean): String {
    doses.catchUp()
    val reply = doses.answer(itemId, day, answer, followUp)
    if (answer == DoseAnswer.NotNow && db.items().find(itemId)?.dueOn == day) {
      val now = clock()
      db.reminders().forItem(itemId).filter { row -> StoredForms.readMoment(row.remindAt)?.let { it <= now } == true }.forEach { db.reminders().delete(it.id) }
    }
    return reply
  }

  /**
   * Which [delivered] dose cards leave the phone's list: those with nothing left to answer (taken, skipped, or the
   * item done, deleted or no longer a dose, here or on another device), and those a later card of the same dose
   * replaces. One whose day went by untaken stays until the next one comes, as on Android.
   */
  suspend fun doseCardsToClear(delivered: Collection<String>): List<String> {
    val cards = delivered.distinct().mapNotNull { id -> DoseNotifications.cardOf(id)?.let { id to it } }
    if (cards.isEmpty()) return emptyList()
    val open = doses.open().associateBy { it.id }
    val answered = cards.filter { (_, card) -> open[card.itemId]?.let { doses.settled(it, card.day) } != false }.map { it.first }
    return (answered + DoseNotifications.superseded(delivered)).distinct()
  }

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
