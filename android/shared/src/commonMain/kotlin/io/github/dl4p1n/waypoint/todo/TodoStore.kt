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
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.minus

/** A deleted item, with what Undo needs to bring it back. */
data class DeletedTodo(val item: ItemEntity, val wasOpen: Boolean, val wasFinished: Boolean, val hiddenHistory: List<Long>)

/**
 * To do's writes on the shared database, each as one transaction, for a phone that uses the shared code (the iPhone
 * so far). They write exactly what the Android app's TodoRepository writes for the same action, History rows and
 * reminders included, so the PC and Android read the result the same way after a sync:
 * - [add] a typed line read by the shared QuickCapture (its day, time, repeat and kind), with the reminders its kind
 *   calls for. A long line is titled by its first sentence and kept whole as the body.
 * - [finish] and [reopen]: Done, logged in History, and its undo, logged as Reopened. A repeating item moves on to its
 *   next date instead (the shared RepeatRules), and History keeps the date and reminders it had so Undo puts them back.
 * - [rename], and [delete] (an open item is canceled; a done one only leaves the list), with [undoDelete].
 *
 * A dose's box is its Took it on Android, which this phone doesn't have yet, so [finish] leaves a dose alone (see
 * TodoRows.canFinishHere). [reopen] takes any close back, a dose's Took it from Android included, as Android's
 * TodoRepository.reopen does: the dose gets back the date and reminders it had, and the Took it record goes.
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
  suspend fun add(text: String): ItemEntity? = (QuickCapture.parse(text, now()) as? CaptureResult.Added)?.let { add(it.capture) }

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

  /** Puts a whole row in as given, for the demo items a test launch shows. */
  suspend fun insert(item: ItemEntity): Long = items.insert(item.copy(id = 0))

  /**
   * Checks an open item off. A repeating one moves on to its next date instead, with fresh reminders. Null when it's
   * gone, already closed, or a dose (see the class notes).
   */
  suspend fun finish(id: Long): ItemEntity? = write {
    val item = items.find(id)?.takeIf { !it.done && !it.canceled && TodoRows.canFinishHere(it) } ?: return@write null
    val at = now()
    val recurrence = Recurrence.parse(item.recurrence)
    if (recurrence == null) {
      items.update(item.copy(done = true, doneAt = StoredForms.storeMoment(at)))
      log(HistoryAction.DONE, item, at)
    } else {
      moveOn(item, recurrence, at)
    }
    item
  }

  /**
   * Undoes the item's latest Done. A repeating item gets back the date and reminders it had; anything else is open
   * again, with any reminder that came due meanwhile dropped. Null when there's nothing to undo.
   */
  suspend fun reopen(id: Long): ItemEntity? = write {
    val item = items.find(id) ?: return@write null
    if (reopenIn(item, now())) item else null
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

  /** Puts a row back as it was before a change (a rename's Undo), body and all. */
  suspend fun restore(item: ItemEntity) {
    write { items.update(item) }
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

  /** A repeating item's next date, with History keeping the date and reminders it had so Undo can put them back. */
  private suspend fun moveOn(item: ItemEntity, recurrence: Recurrence, at: LocalDateTime) {
    val next = RepeatRules.nextDate(recurrence, item.dueOn, item.usualOn, item.dueAt, at)
    // A kind this phone doesn't know gets no reminders of its own, as a Task.
    val fresh = ReminderPlan.build(item.itemKind ?: ItemKind.Task, next, item.dueAt, item.remindBefore, null, at)
    items.closeSteps(item.id, StoredForms.storeMoment(at)!!)
    val had = reminders.forItem(item.id)
    log(HistoryAction.DONE, item, at, next = next, reminders = HistoryReminders.encode(had))
    items.update(item.copy(dueDate = StoredForms.storeDate(next), usualDate = null))
    reminders.deleteForItem(item.id)
    reminders.insertAll(fresh.map { reminderRow(item.id, it) })
  }

  /**
   * Opens a closed item again, or takes back a repeating item's move to its next date, logged as Reopened and undoing
   * its latest close. False when it's open and never moved on, so there's nothing to undo.
   */
  private suspend fun reopenIn(item: ItemEntity, at: LocalDateTime): Boolean {
    val entry = history.latestClose(item.id)
    if (!item.done && entry?.nextDueDate == null) return false

    val reopened = item.copy(done = false, doneAt = null, canceled = false)
    if (entry?.nextDueDate != null) {
      items.update(reopened.copy(dueDate = entry.dueDate, usualDate = entry.usualDate))
      reminders.deleteForItem(item.id)
      reminders.insertAll(HistoryReminders.decode(entry.reminders).map { reminderRow(item.id, it) })
      // Undoing a dose's Took it takes back the time it kept, so the record stays right.
      if (item.dose) entry.dueDate?.let { db.doses().forget(item.id, it) }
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
  private suspend fun <R> write(block: suspend () -> R): R = db.useWriterConnection { it.immediateTransaction { block() } }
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
