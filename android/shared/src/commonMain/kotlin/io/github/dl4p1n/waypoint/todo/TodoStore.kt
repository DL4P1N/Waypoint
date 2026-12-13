package io.github.dl4p1n.waypoint.todo

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.CaptureTitle
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.HistoryEntity
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.minus

/** A deleted item, with what Undo needs to bring it back. */
data class DeletedTodo(val item: ItemEntity, val wasOpen: Boolean, val wasFinished: Boolean, val hiddenHistory: List<Long>)

/**
 * To do's writes on the shared database, each as one transaction, for a phone that uses the shared code (the iPhone
 * so far). They write exactly what the Android app's TodoRepository writes for the same action on an item that
 * doesn't repeat, History rows included, so the PC and Android read the result the same way after a sync:
 * - [add] a plain line as a Task with no date. A long line is titled by its first sentence and kept whole as the body.
 * - [finish] and [reopen]: Done, logged in History, and its undo, logged as Reopened.
 * - [rename], and [delete] (an open item is canceled; a done one only leaves the list), with [undoDelete].
 *
 * A repeating item moves on to its next date when it's done, by repeat rules that are still Android-only, so
 * [finish] leaves it alone (see TodoRows.canFinishHere). Reading a typed line for a date or time (QuickCapture) is
 * Android-only too for now, so [add] keeps the line as typed.
 *
 * [now] is the phone's local time, passed in so nothing here reads the clock on its own.
 */
class TodoStore(private val db: WaypointDatabase, private val now: () -> LocalDateTime) {
  private val items = db.items()
  private val history = db.history()
  private val reminders = db.reminders()

  /** Open items and the done ones that might still show, as of [now]. TodoRows.visible picks the rows. */
  fun observe(): Flow<List<ItemEntity>> {
    val since = now().date.minus(2, DateTimeUnit.DAY)
    return items.observeList(StoredForms.storeDate(since)!!, StoredForms.storeMoment(LocalDateTime(since, LocalTime(0, 0)))!!)
  }

  suspend fun find(id: Long): ItemEntity? = items.find(id)

  /** Adds a typed line as a Task with no date, or returns null for a blank one. */
  suspend fun add(text: String): ItemEntity? {
    if (text.isBlank()) return null
    val (title, body) = CaptureTitle.shorten(text)
    return write {
      val id = items.insert(ItemEntity(kind = ItemKind.Task.name, title = title, body = body))
      items.find(id)
    }
  }

  /** Puts a whole row in as given, for the demo items a test launch shows. */
  suspend fun insert(item: ItemEntity): Long = items.insert(item.copy(id = 0))

  /** Checks an open item off. Null when it's gone, already closed, or repeats (see the class notes). */
  suspend fun finish(id: Long): ItemEntity? = write {
    val item = items.find(id)?.takeIf { !it.done && !it.canceled && TodoRows.canFinishHere(it) } ?: return@write null
    val at = now()
    items.update(item.copy(done = true, doneAt = StoredForms.storeMoment(at)))
    log(HistoryAction.DONE, item, at)
    item
  }

  /** Undoes the item's latest Done: it's open again, with any reminder that came due meanwhile dropped. */
  suspend fun reopen(id: Long): ItemEntity? = write {
    val item = items.find(id)?.takeIf { it.done && TodoRows.canFinishHere(it.copy(done = false)) } ?: return@write null
    val at = now()
    reopenIn(item, at)
    item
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

  /** Opens a closed item again, logged as Reopened and undoing its latest close. */
  private suspend fun reopenIn(item: ItemEntity, at: LocalDateTime) {
    val entry = history.latestClose(item.id)
    items.update(item.copy(done = false, doneAt = null, canceled = false))
    reminders.dropMissed(item.id, StoredForms.storeMoment(at)!!)
    log(HistoryAction.REOPENED, item, at, undoes = entry?.id)
  }

  private suspend fun log(action: String, item: ItemEntity, at: LocalDateTime, undoes: Long? = null): Long =
    history.insert(
      HistoryEntity(
        happenedAt = StoredForms.storeMoment(at)!!,
        action = action,
        itemId = item.id,
        kind = item.kind,
        title = item.title,
        dueDate = item.dueDate,
        undoesId = undoes,
        usualDate = item.usualDate,
      )
    )

  /** One write transaction; the DAO calls inside it share its connection. */
  private suspend fun <R> write(block: suspend () -> R): R = db.useWriterConnection { it.immediateTransaction { block() } }
}
