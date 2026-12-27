package io.github.dl4p1n.waypoint.todo

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.capture.Capture
import io.github.dl4p1n.waypoint.core.capture.CaptureResult
import io.github.dl4p1n.waypoint.core.capture.QuickCapture
import io.github.dl4p1n.waypoint.core.plan.PlannedReminder
import io.github.dl4p1n.waypoint.core.plan.ReminderPlan
import io.github.dl4p1n.waypoint.core.plan.RepeatRules
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.HistoryEntity
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.data.usualOn
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.sync.engine.PooledSql
import io.github.dl4p1n.waypoint.sync.engine.SyncSettle
import io.github.dl4p1n.waypoint.sync.engine.SyncSql
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/** A deleted item, with what Undo needs to bring it back. */
data class DeletedTodo(val item: ItemEntity, val wasOpen: Boolean, val wasFinished: Boolean, val hiddenHistory: List<Long>)

/** An item and its reminders as they were, so Undo can put them back. */
data class TodoSnapshot(val item: ItemEntity, val reminders: List<ReminderEntity>)

/** What becomes of a reminder that went off: it's done with, comes back later, or its repeating item moves on as Past. */
sealed interface AfterDue {
  data object Drop : AfterDue

  data class Again(val at: LocalDateTime) : AfterDue

  data object MoveOn : AfterDue
}

/** What the Edit form's Save wrote, and the item as it was just before, which its Undo puts back. */
data class SavedEdit(val item: ItemEntity, val before: TodoSnapshot)

/**
 * To do's writes on the shared database, each as one transaction, for a phone that uses the shared code (the iPhone
 * so far). They write exactly what the Android app's TodoRepository writes for the same action, History rows and
 * reminders included, so the PC and Android read the result the same way after a sync:
 * - [add] a typed line read by the shared QuickCapture (its day, time, repeat and kind), with the reminders its kind
 *   calls for. A long line is titled by its first sentence and kept whole as the body.
 * - [finish] and [reopen]: Done, logged in History, and its undo, logged as Reopened. A repeating item moves on to its
 *   next date instead (the shared RepeatRules), and History keeps the date and reminders it had so Undo puts them back.
 * - [rename], and [delete] (an open item is canceled; a done one only leaves the list), with [undoDelete].
 * - [reschedule], the Edit form's [add] and [saveEdit], and [stopReminders], with [snapshot] and [restore] for their
 *   Undo.
 *
 * A dose's box is its Took it, kept by DoseStore, which moves the dose on through [finishIn]. [reopen] takes any close
 * back, a dose's Took it included, as Android's TodoRepository.reopen does: the dose gets back the date and reminders
 * it had, and the Took it record goes.
 *
 * [clock] is the phone's local time, passed in so nothing here reads the clock on its own.
 */
class TodoStore(private val db: WaypointDatabase, private val clock: () -> LocalDateTime) {
  private val items = db.items()
  private val history = db.history()
  private val reminders = db.reminders()

  /** The phone's local time, as this store sees it. */
  fun now(): LocalDateTime = clock()

  /** Open items and the done ones that might still show, as of [now]. TodoRows.visible picks the rows. */
  fun observe(): Flow<List<ItemEntity>> {
    val since = now().date.minus(2, DateTimeUnit.DAY)
    return items.observeList(StoredForms.storeDate(since)!!, StoredForms.storeMoment(LocalDateTime(since, LocalTime(0, 0)))!!)
  }

  suspend fun find(id: Long): ItemEntity? = items.find(id)

  /** Reads a typed line and adds it, or returns null for a blank one or one that only gets a hint. */
  suspend fun add(text: String): ItemEntity? = (QuickCapture.parseWhole(text, now()) as? CaptureResult.Added)?.let { add(it.capture) }

  /** Adds what quick capture read, with the reminders its kind and choices call for, as TodoRepository.add does. */
  suspend fun add(capture: Capture): ItemEntity = write {
    val at = now()
    val id =
      items.insert(
        ItemEntity(
          kind = capture.kind.name,
          title = capture.title,
          dueDate = StoredForms.storeDate(capture.date),
          dueTime = StoredForms.storeTime(capture.time),
          repeatMinutes = capture.repeatMinutes,
          recurrence = capture.recurrence?.format(),
          body = capture.body,
        )
      )
    val planned = ReminderPlan.build(capture.kind, capture.date, capture.time, null, capture.repeatMinutes, at)
    reminders.insertAll(planned.map { reminderRow(id, it) })
    items.find(id)!!
  }

  /** Adds the Edit form's item, or a step under one, with the reminders its kind and choices call for. */
  suspend fun add(item: ItemEntity): ItemEntity = write {
    val id = items.insert(item.copy(id = 0))
    reminders.insertAll(planFor(item, now()).map { reminderRow(id, it) })
    items.find(id)!!
  }

  /** Puts a whole row in as given, for the demo items a test launch shows. */
  suspend fun insert(item: ItemEntity): Long = items.insert(item.copy(id = 0))

  /**
   * Checks an open item off. A repeating one moves on to its next date instead, with fresh reminders. Null when it's
   * gone or already closed.
   */
  suspend fun finish(id: Long): ItemEntity? = write {
    val item = items.find(id)?.takeIf { !it.done && !it.canceled } ?: return@write null
    finishIn(item, now(), HistoryAction.DONE)
    item
  }

  /**
   * Undoes the item's latest Done. A repeating item gets back the date and reminders it had; anything else is open
   * again, with any reminder that came due meanwhile dropped. Null when there's nothing to undo. History gives the
   * row it was asked about ([close]): when that's no longer the latest close, say a later day's came by sync while
   * its menu was open, nothing is undone.
   */
  suspend fun reopen(id: Long, close: Long? = null): ItemEntity? = write {
    val item = items.find(id) ?: return@write null
    if (reopenIn(item, now(), close)) item else null
  }

  /** A new title. The body, a long capture's whole text, goes, since the title is now the user's own. */
  suspend fun rename(id: Long, title: String): ItemEntity? {
    val clean = title.trim()
    if (clean.isEmpty()) return null
    return write {
      val item = items.find(id) ?: return@write null
      val changed = item.copy(title = clean, body = null, editedAt = StoredForms.storeMoment(now()))
      items.update(changed)
      changed
    }
  }

  /**
   * Moves an item to a new day, keeping its time, or to [time] too when one is given and it doesn't repeat
   * ([Reschedule.moved]). A repeating one moves this time only, so its next date still counts from its usual one. Its
   * reminders move with it. Null when the item is gone.
   */
  suspend fun reschedule(id: Long, date: LocalDate, time: LocalTime? = null): ItemEntity? = write {
    val item = items.find(id) ?: return@write null
    val at = now()
    val usual = if (item.recurrence.isNullOrBlank()) null else item.usualDate ?: item.dueDate
    val changed = Reschedule.moved(item, date, time).copy(usualDate = usual, editedAt = StoredForms.storeMoment(at))
    items.update(changed)
    replanReminders(changed, at)
    items.find(id)
  }

  /** Puts a row back as it was before a change (a rename's Undo), body and all. */
  suspend fun restore(item: ItemEntity) {
    write { items.update(item) }
  }

  /** An item and its reminders as they are now, for Undo after the Edit form's Save or Stop reminders. */
  suspend fun snapshot(id: Long): TodoSnapshot? = items.find(id)?.let { TodoSnapshot(it, reminders.forItem(id)) }

  /** Puts an item and its reminders back the way a snapshot saw them. */
  suspend fun restore(snapshot: TodoSnapshot) {
    write {
      items.update(snapshot.item.copy(uid = "", changedAt = ""))
      reminders.deleteForItem(snapshot.item.id)
      reminders.insertAll(snapshot.reminders.map { it.copy(id = 0, uid = "", changedAt = "") })
    }
  }

  /** Saves a whole changed row, planning the item's reminders afresh. Null when the item is gone. */
  suspend fun update(changed: ItemEntity): ItemEntity? = write {
    if (items.find(changed.id) == null) return@write null
    saveIn(changed, now())
  }

  /**
   * The Edit form's Save. The row is read again in the write, and only what the user changed in the form since it
   * opened on [opened] goes onto it ([ItemForm.applyEdit]), so whatever happened meanwhile (a dose taken from its
   * notification, a task finished on the PC and synced, a dose moved on at midnight) stays. Reminders are planned
   * afresh. [SavedEdit.before] is the item and its reminders just before this save, for its Undo. Null when the item is
   * gone.
   */
  suspend fun saveEdit(id: Long, draft: ItemDraft, opened: ItemEntity): SavedEdit? = write {
    val stored = items.find(id) ?: return@write null
    val before = TodoSnapshot(stored, reminders.forItem(id))
    val at = now()
    SavedEdit(saveIn(ItemForm.applyEdit(draft, opened, stored, at.date), at), before)
  }

  private suspend fun saveIn(changed: ItemEntity, at: LocalDateTime): ItemEntity {
    // Only a repeating item can be a dose, and a dose comes back once after Not now rather than over and over.
    val dose = Doses.isDose(changed)
    val saved = changed.copy(editedAt = StoredForms.storeMoment(at), dose = dose, repeatMinutes = if (dose) null else changed.repeatMinutes, uid = "", changedAt = "")
    items.update(saved)
    replanReminders(saved, at)
    return items.find(changed.id)!!
  }

  /** Stops every reminder for the item, and for keep reminding me too. Null when the item is gone. */
  suspend fun stopReminders(id: Long): ItemEntity? = write {
    val item = items.find(id) ?: return@write null
    reminders.stopForItem(id)
    items.update(item.copy(repeatMinutes = null, remindBefore = null))
    items.find(id)
  }

  /**
   * An open item's Delete: it's canceled, so its reminders stop. A done one is only taken off the list. Either way its
   * History is hidden, and [undoDelete] puts all of it back.
   */
  suspend fun delete(id: Long): DeletedTodo? = write {
    val item = items.find(id) ?: return@write null
    val at = now()
    val wasOpen = !item.done
    var wasFinished = false
    if (wasOpen) {
      items.update(item.copy(done = true, doneAt = StoredForms.storeMoment(at), canceled = true))
      log(HistoryAction.CANCELED, item, at)
    } else if (!item.canceled) {
      items.update(item.copy(canceled = true))
      wasFinished = true
    }
    val hidden = history.shownFor(id)
    if (hidden.isNotEmpty()) history.setHidden(hidden, true)
    DeletedTodo(item, wasOpen, wasFinished, hidden)
  }

  suspend fun undoDelete(deleted: DeletedTodo) {
    write {
      if (deleted.hiddenHistory.isNotEmpty()) history.setHidden(deleted.hiddenHistory, false)
      val item = items.find(deleted.item.id) ?: return@write
      if (deleted.wasFinished) items.update(item.copy(canceled = false))
      if (deleted.wasOpen) reopenIn(item, now())
    }
  }

  /**
   * Done inside a transaction that's already open, or a repeating item on to its next date, logged in History as
   * [action]. Doses use it for Took it, Skip and a day gone past: [keepToday] as in RepeatRules.nextDate, whose next
   * date counts from [asOf] when the move is for an earlier day than [at].
   */
  internal suspend fun finishIn(item: ItemEntity, at: LocalDateTime, action: String, keepToday: Boolean = false, asOf: LocalDateTime = at) {
    val recurrence = Recurrence.parse(item.recurrence)
    if (recurrence == null) {
      items.update(item.copy(done = true, doneAt = StoredForms.storeMoment(at)))
      log(action, item, at)
      return
    }
    // History keeps the date and reminders it had, so Undo can put them back.
    val next = RepeatRules.nextDate(recurrence, item.dueOn, item.usualOn, item.dueAt, asOf, keepToday)
    log(action, item, at, next = next, reminders = HistoryReminders.encode(reminders.forItem(item.id)))
    // A dose whose day is simply over (not Took it or Skip) keeps the Not now still coming back, for its own night.
    moveTo(item, next, at, keepNotNow = item.dose && keepToday && action == HistoryAction.PAST)
  }

  /**
   * Moves on each repeating item whose only reminder was an early one, once the item's own day is over with no answer:
   * logged as Past, with the next date's reminder set. Android runs it whenever it looks for due reminders, as its
   * alarm moves on a repeating item whose reminder is at its time, so the early one keeps coming each time too.
   */
  suspend fun moveOnMissed(): List<Long> = write { sql ->
    val at = now()
    items.remindedEarly().filter { it.dueOn!! < at.date && Recurrence.parse(it.recurrence) != null }.map { item ->
      SyncSettle.quietly(sql, item.id) { finishIn(item, at, HistoryAction.PAST) }
      item.id
    }
  }

  /**
   * Settles every reminder that is due, for a phone that wakes at the time (Android). Each item's latest due one is the
   * one that goes out, and [rule] says what becomes of it. Nobody asked for any of this, so it never beats a change
   * made on another device meanwhile ([SyncSettle]). Returns each item and its reminder as they were.
   */
  suspend fun settleDue(rule: (ItemEntity, ReminderEntity) -> AfterDue): List<Pair<ItemEntity, ReminderEntity>> = write { sql ->
    val at = now()
    reminders.due(StoredForms.storeMoment(at)!!).groupBy { it.itemId }.mapNotNull { (itemId, rows) ->
      val item = items.find(itemId) ?: return@mapNotNull null
      val reminder = rows.last()
      SyncSettle.quietly(sql, itemId) {
        rows.dropLast(1).forEach { reminders.delete(it.id) }
        when (val after = rule(item, reminder)) {
          AfterDue.Drop -> reminders.delete(reminder.id)
          is AfterDue.Again -> reminders.move(reminder.id, StoredForms.storeMoment(after.at)!!)
          AfterDue.MoveOn -> finishIn(item, at, HistoryAction.PAST)
        }
      }
      item to reminder
    }
  }

  /** When the day of the next item [moveOnMissed] is waiting for is over, or null when there is none. */
  suspend fun nextMissedAt(): LocalDateTime? =
    items.remindedEarly().firstOrNull { it.dueOn!! >= now().date }?.let { LocalDateTime(it.dueOn!!.plus(1, DateTimeUnit.DAY), LocalTime(0, 0)) }

  /**
   * A repeating item on to its next date with nothing new in History, for one that was already closed elsewhere. Its
   * next date counts from [asOf], with [keepToday], as in [finishIn].
   */
  internal suspend fun moveOnQuietly(item: ItemEntity, at: LocalDateTime, asOf: LocalDateTime = at, keepToday: Boolean = false) {
    val recurrence = Recurrence.parse(item.recurrence) ?: return
    moveTo(item, RepeatRules.nextDate(recurrence, item.dueOn, item.usualOn, item.dueAt, asOf, keepToday), at)
  }

  /**
   * A repeating item on [next], with fresh reminders and its steps done. With [keepNotNow], a follow-up still to come
   * (Not now's) stays, as the PC's Finish keeps it: Doses.cardDay reads it as the night it was set, and it goes off
   * once, so it can't carry on past that.
   */
  private suspend fun moveTo(item: ItemEntity, next: LocalDate, at: LocalDateTime, keepNotNow: Boolean = false) {
    val moved = item.copy(dueDate = StoredForms.storeDate(next), usualDate = null)
    items.closeSteps(item.id, StoredForms.storeMoment(at)!!)
    items.update(moved)
    val kept = if (keepNotNow) reminders.forItem(item.id).filter { it.followUp && StoredForms.readMoment(it.remindAt)!! > at } else emptyList()
    if (kept.isEmpty()) reminders.deleteForItem(item.id)
    else reminders.forItem(item.id).filter { row -> kept.none { it.id == row.id } }.forEach { reminders.delete(it.id) }
    reminders.insertAll(planFor(moved.copy(repeatMinutes = null), at).map { reminderRow(item.id, it) })
  }

  /** The reminders an item's kind and choices call for. A kind this phone doesn't know gets none of its own, as a Task. */
  private fun planFor(item: ItemEntity, at: LocalDateTime): List<PlannedReminder> =
    ReminderPlan.build(item.itemKind ?: ItemKind.Task, item.dueOn, item.dueAt, item.remindBefore, item.repeatMinutes, at)

  /**
   * New reminders for an item's new date or choices. A Not now that's still waiting is kept. A card that was swiped
   * away and would come back once doesn't: the change answered it.
   */
  private suspend fun replanReminders(item: ItemEntity, at: LocalDateTime) {
    val kept = reminders.forItem(item.id).filter { it.followUp && !it.cameBack && StoredForms.readMoment(it.remindAt)!! > at }
    reminders.deleteForItem(item.id)
    reminders.insertAll(kept.map { it.copy(id = 0) })
    reminders.insertAll(planFor(item, at).map { reminderRow(item.id, it) })
  }

  /**
   * Opens a closed item again, or takes back a repeating item's move to its next date, logged as Reopened and undoing
   * its latest close. False when it's open and never moved on, so there's nothing to undo.
   */
  private suspend fun reopenIn(item: ItemEntity, at: LocalDateTime, close: Long? = null): Boolean {
    val entry = history.latestClose(item.id)
    if (close != null && entry?.id != close) return false
    if (!item.done && entry?.nextDueDate == null) return false

    val reopened = item.copy(done = false, doneAt = null, canceled = false)
    if (entry?.nextDueDate != null) {
      items.update(reopened.copy(dueDate = entry.dueDate, usualDate = entry.usualDate))
      reminders.deleteForItem(item.id)
      reminders.insertAll(HistoryReminders.decode(entry.reminders).map { reminderRow(item.id, it) })
      // Undoing a dose's Took it takes back the time it kept, so the record stays right. Whether it's a dose now
      // doesn't matter: the mark is that day's, and would come back as taken if it were made a dose again.
      entry.dueDate?.let { db.doses().forget(item.id, it) }
    } else {
      items.update(reopened)
      reminders.dropMissed(item.id, StoredForms.storeMoment(at)!!)
    }
    log(HistoryAction.REOPENED, item, at, undoes = entry?.id)
    return true
  }

  private fun reminderRow(itemId: Long, planned: PlannedReminder) =
    ReminderEntity(itemId = itemId, remindAt = StoredForms.storeMoment(planned.at)!!, message = planned.message)

  private suspend fun log(
    action: String,
    item: ItemEntity,
    at: LocalDateTime,
    next: LocalDate? = null,
    reminders: String? = null,
    undoes: Long? = null,
  ): Long =
    history.insert(
      HistoryEntity(
        happenedAt = StoredForms.storeMoment(at)!!,
        action = action,
        itemId = item.id,
        kind = item.kind,
        title = item.title,
        dueDate = item.dueDate,
        nextDueDate = StoredForms.storeDate(next),
        reminders = reminders,
        undoesId = undoes,
        usualDate = item.usualDate,
      )
    )

  /** One write transaction; the DAO calls inside it share its connection. */
  private suspend fun <R> write(block: suspend (SyncSql) -> R): R = db.useWriterConnection { it.immediateTransaction { block(PooledSql(this)) } }
}

/**
 * The reminders a repeating item had before it moved on, as History keeps them (the Android app's
 * HistoryEntity.encode and decode): one per line, its moment, then a tab and its message when it has one.
 */
object HistoryReminders {
  fun encode(reminders: List<ReminderEntity>): String =
    reminders.joinToString("\n") { reminder ->
      StoredForms.storeMoment(StoredForms.readMoment(reminder.remindAt)) + (reminder.message?.let { "\t" + it.replace(Regex("""\s+"""), " ") } ?: "")
    }

  fun decode(text: String?): List<PlannedReminder> =
    text.orEmpty().lines().filter { it.isNotBlank() }.map { line ->
      val parts = line.split('\t', limit = 2)
      PlannedReminder(StoredForms.readMoment(parts[0])!!, parts.getOrNull(1))
    }
}
