package io.github.dl4p1n.waypoint.data

import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.AfterFired
import io.github.dl4p1n.waypoint.core.FinishOutcome
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemRules
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.core.ReminderPlan
import io.github.dl4p1n.waypoint.core.StoredReminder
import io.github.dl4p1n.waypoint.data.extras.isDose
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.todo.AfterDue
import io.github.dl4p1n.waypoint.todo.ItemDraft
import io.github.dl4p1n.waypoint.todo.TodoStore
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime

/** The time now, passed in so nothing in the app's logic reads the real clock on its own. */
fun interface Now {
  fun now(): LocalDateTime
}

/** What the alarms need to hear after reminders change. */
interface ReminderSync {
  /** Sets the alarm for the next reminder, or clears it when there is none. */
  suspend fun rearm()

  /** Takes down the notifications for items that are done or deleted. */
  fun clear(itemIds: Collection<Long>)

  object None : ReminderSync {
    override suspend fun rearm() = Unit

    override fun clear(itemIds: Collection<Long>) = Unit
  }
}

/** An item and its reminders as they were, so Undo can put them back. */
data class Snapshot(val item: Item, val reminders: List<StoredReminder>)

/** What the edit screen's Save wrote, and the item as it was just before, which its Undo puts back. */
data class EditSaved(val item: Item, val before: Snapshot)

/** A deleted item, with what Undo needs to bring it back. */
data class DeletedItem(val item: Item, val wasOpen: Boolean, val wasFinished: Boolean, val hiddenHistory: List<Long>)

/** A reminder whose notification should go out now. DueOn is the date it was for, before a repeating item moved on. */
data class FiredReminder(val item: Item, val reminder: StoredReminder, val dueOn: LocalDate?)

/**
 * Every change to To do, each as one write. Ported from the PC's WaypointDatabase: Done, Reopen, Delete and Undo,
 * moving and renaming, and what happens when a reminder goes off or its notification is answered.
 */
class TodoRepository(
  private val db: WaypointDatabase,
  private val clock: Now,
  var sync: ReminderSync = ReminderSync.None,
) {
  private val items = db.items()
  private val reminders = db.reminders()
  private val history = db.history()

  /** The shared To do writes, for the edit screen's Save, which the iPhone uses too. */
  private val shared = TodoStore(db) { clock.now().toKotlinLocalDateTime() }

  fun now(): LocalDateTime = clock.now()

  /** Open items and the done ones that might still show. ItemGroups.visible picks the rows. */
  fun observeList(): Flow<List<Item>> {
    val since = clock.now().toLocalDate().minusDays(2)
    return items.observeList(since.toString(), Formats.storeMoment(since.atStartOfDay())!!).map { list -> list.map { it.toItem() } }
  }

  fun observe(id: Long): Flow<Item?> = items.observe(id).map { it?.toItem() }

  suspend fun find(id: Long): Item? = items.find(id)?.toItem()

  suspend fun remindersFor(id: Long): List<StoredReminder> = reminders.forItem(id).map { it.toReminder() }

  /** Adds an item with the reminders its kind and choices call for. */
  suspend fun add(item: Item): Item {
    val now = clock.now()
    val stored =
      db.withTransaction {
        val id = items.insert(ItemEntity.of(item.copy(id = 0)))
        reminders.insertAll(ReminderPlan.build(item, now).map { ReminderEntity.of(id, it) })
        items.find(id)!!.toItem()
      }
    sync.rearm()
    return stored
  }

  /** Checks an item off. A repeating one moves on to its next date instead, and History keeps both. */
  suspend fun finish(id: Long): Item? {
    val item =
      db.withTransaction {
        val item = items.find(id)?.toItem()?.takeIf { !it.done && !it.canceled } ?: return@withTransaction null
        finishIn(item, clock.now())
        item
      }
    afterChange(item)
    return item
  }

  /**
   * Undoes the item's latest close. A repeating item gets back the date and reminders it had. History gives the row it
   * was asked about ([close]): when that's no longer the latest close, say a later day's came by sync while its menu
   * was open, nothing is undone.
   */
  suspend fun reopen(id: Long, close: Long? = null): Boolean {
    val reopened = db.withTransaction { items.find(id)?.toItem()?.let { reopenIn(it, clock.now(), close) } ?: false }
    sync.rearm()
    return reopened
  }

  /**
   * An open item's Delete: it's canceled, so its reminders stop. A done one is only taken off the list. Either way
   * its History is hidden, and Undo puts all of it back.
   */
  suspend fun delete(id: Long): DeletedItem? {
    val now = clock.now()
    val deleted =
      db.withTransaction {
        val item = items.find(id)?.toItem() ?: return@withTransaction null
        val wasOpen = !item.done
        var wasFinished = false
        if (wasOpen) {
          items.update(ItemEntity.of(item.copy(done = true, doneAt = now, canceled = true)))
          log(HistoryAction.CANCELED, item, now)
        } else if (!item.canceled) {
          items.update(ItemEntity.of(item.copy(canceled = true)))
          wasFinished = true
        }
        val hidden = history.shownFor(id)
        if (hidden.isNotEmpty()) history.setHidden(hidden, true)
        DeletedItem(item, wasOpen, wasFinished, hidden)
      }
    afterChange(deleted?.item)
    return deleted
  }

  suspend fun undoDelete(deleted: DeletedItem) {
    val now = clock.now()
    db.withTransaction {
      if (deleted.hiddenHistory.isNotEmpty()) history.setHidden(deleted.hiddenHistory, false)
      val item = items.find(deleted.item.id)?.toItem() ?: return@withTransaction
      if (deleted.wasFinished) items.update(ItemEntity.of(item.copy(canceled = false)))
      if (deleted.wasOpen) reopenIn(item, now)
    }
    sync.rearm()
  }

  suspend fun snapshot(id: Long): Snapshot? =
    items.find(id)?.toItem()?.let { Snapshot(it, reminders.forItem(id).map(ReminderEntity::toReminder)) }

  /** Puts an item and its reminders back the way a snapshot saw them. */
  suspend fun restore(snapshot: Snapshot) {
    db.withTransaction {
      items.update(ItemEntity.of(snapshot.item))
      reminders.deleteForItem(snapshot.item.id)
      reminders.insertAll(
        snapshot.reminders.map {
          ReminderEntity(
            itemId = it.itemId,
            remindAt = Formats.storeMoment(it.at)!!,
            message = it.message,
            followUp = it.followUp,
            cameBack = it.cameBack,
            dueOn = Formats.storeDate(it.dueOn),
          )
        }
      )
    }
    sync.rearm()
  }

  /**
   * Moves an item to a new day, keeping its time. A repeating one moves this time only, so its next date still counts
   * from its usual one. Its reminders move with it.
   */
  suspend fun reschedule(id: Long, date: LocalDate): Item? {
    val now = clock.now()
    val moved =
      db.withTransaction {
        val item = items.find(id)?.toItem() ?: return@withTransaction null
        val usual = if (item.recurrence != null) item.usualDate ?: item.dueDate else null
        val changed = item.copy(dueDate = date, usualDate = usual, editedAt = now)
        items.update(ItemEntity.of(changed))
        replanReminders(changed, now)
        changed
      }
    sync.rearm()
    return moved
  }

  suspend fun rename(id: Long, title: String): Item? {
    val now = clock.now()
    val renamed =
      db.withTransaction {
        val item = items.find(id)?.toItem() ?: return@withTransaction null
        val changed = item.copy(title = title.trim(), body = null, editedAt = now)
        items.update(ItemEntity.of(changed))
        changed
      }
    return renamed
  }

  /** Stops every reminder for the item, and for keep reminding me too. */
  suspend fun stopReminders(id: Long): Item? {
    val stopped =
      db.withTransaction {
        val item = items.find(id)?.toItem() ?: return@withTransaction null
        reminders.stopForItem(id)
        val changed = item.copy(repeatMinutes = null, remindBeforeMinutes = null)
        items.update(ItemEntity.of(changed))
        changed
      }
    afterChange(stopped)
    return stopped
  }

  /**
   * The edit screen's Save, by the shared rule ([TodoStore.saveEdit]): only what was changed in the form since it opened
   * on [opened] goes onto the item as it is now, so a dose taken from its notification or a task finished on the PC
   * while the form was open stays so. [EditSaved.before] is the item just before the save, for Undo. Null when it's gone.
   */
  suspend fun saveEdit(id: Long, draft: ItemDraft, opened: ItemEntity): EditSaved? {
    val saved = shared.saveEdit(id, draft, opened) ?: return null
    sync.rearm()
    return EditSaved(saved.item.toItem(), Snapshot(saved.before.item.toItem(), saved.before.reminders.map(ReminderEntity::toReminder)))
  }

  /** Saves a whole changed row, planning the item's reminders afresh. */
  suspend fun update(changed: Item): Item {
    val now = clock.now()
    db.withTransaction {
      // Only a repeating item can be a dose, and a dose comes back once after Not now rather than over and over.
      val dose = changed.dose && changed.recurrence != null
      val stamped = changed.copy(editedAt = now, dose = dose, repeatMinutes = if (dose) null else changed.repeatMinutes)
      items.update(ItemEntity.of(stamped))
      replanReminders(stamped, now)
    }
    sync.rearm()
    return items.find(changed.id)!!.toItem()
  }

  /**
   * Sends out the reminders that are due. Each item gets one notification, for its latest due reminder, and the
   * reminder is then settled: it comes back when the item keeps reminding, a repeating item moves on to its next
   * date, and anything else is done with.
   */
  suspend fun fireDue(): List<FiredReminder> {
    val now = clock.now()
    shared.moveOnMissed()
    val settled =
      shared.settleDue { item, reminder ->
        when (val after = ItemRules.afterFired(item.toItem(), reminder.toReminder(), now)) {
          AfterFired.Dismiss -> AfterDue.Drop
          is AfterFired.Again -> AfterDue.Again(after.at.toKotlinLocalDateTime())
          is AfterFired.MoveOn -> AfterDue.MoveOn
        }
      }
    val fired =
      settled.map { (row, due) ->
        val item = row.toItem()
        val reminder = due.toReminder()
        // A dose's card is for the day of the reminder: Not now's, back just after midnight, is for the night before.
        val doseDay = if (Doses.isDose(item)) Doses.cardDay(row, due)?.toJavaLocalDate() else null
        FiredReminder(item, reminder, doseDay ?: reminder.dueOn ?: item.dueDate)
      }
    sync.rearm()
    return fired
  }

  /**
   * A notification's Done. When a repeating item already moved on as the reminder went out, that time is kept in
   * History as Done, and the item stays on its next date. Returns what to say, or null if it was already dealt with.
   */
  suspend fun doneFromNotification(itemId: Long, dueOn: LocalDate?): String? {
    val now = clock.now()
    val reply =
      db.withTransaction {
        val item = items.find(itemId)?.toItem()?.takeIf { !it.done && !it.canceled } ?: return@withTransaction null
        if (item.recurrence != null && dueOn != null && item.dueDate != dueOn) {
          history.latestPast(itemId, dueOn.toString())?.let { history.setAction(it.id, HistoryAction.DONE, Formats.storeMoment(now)!!) }
          reminders.forItem(itemId).filter { it.followUp }.forEach { reminders.delete(it.id) }
        } else {
          finishIn(item, now)
        }
        Messages.doneReply(item)
      }
    sync.rearm()
    return reply
  }

  /**
   * A notification's Not now: a plain reminder comes back once, after 10 minutes, as the follow-up (whose card has no
   * Not now); one that keeps reminding comes back after its own repeat. [dueOn] is the day the card was for: a repeating
   * item has already moved on by then, so the one that comes back keeps it, and Done on it is for that day and never
   * uses up the next.
   */
  suspend fun notNow(itemId: Long, reminderId: Long?, dueOn: LocalDate? = null): String? {
    val now = clock.now()
    val reply =
      db.withTransaction {
        val item = items.find(itemId)?.toItem()?.takeIf { !it.done && !it.canceled } ?: return@withTransaction null
        val minutes = ReminderPlan.notNowMinutes(item)
        val at = Formats.storeMoment(now.plusMinutes(minutes.toLong()))!!
        val existing = reminderId?.let { reminders.find(it) }?.takeIf { it.itemId == itemId }
        if (existing != null) {
          if (item.repeatMinutes == null) reminders.moveAsFollowUp(existing.id, at) else reminders.move(existing.id, at)
        } else {
          reminders.insert(ReminderEntity(itemId = itemId, remindAt = at, followUp = true, dueOn = Formats.storeDate(dueOn)))
        }
        Messages.backIn(minutes, item.title)
      }
    sync.rearm()
    return reply
  }

  /** Moves on repeating items whose early reminder went out and whose day is over, as [fireDue] does first. */
  suspend fun moveOnMissed() {
    if (shared.moveOnMissed().isNotEmpty()) sync.rearm()
  }

  /** When the next reminder after [now] is due, leaving out those held while they can't be shown. */
  suspend fun nextReminderAfter(now: LocalDateTime): LocalDateTime? = Formats.readMoment(reminders.nextAfter(Formats.storeMoment(now)!!))

  /** When the next reminder is due, or null when nothing is waiting. */
  suspend fun nextReminderAt(): LocalDateTime? = Formats.readMoment(reminders.next())

  /** When a repeating item reminded early moves on, its day being over, or null when none is waiting for that. */
  suspend fun nextMissedAt(): LocalDateTime? = shared.nextMissedAt()?.toJavaLocalDateTime()

  private suspend fun afterChange(item: Item?) {
    if (item != null) sync.clear(listOf(item.id))
    sync.rearm()
  }

  /** Done, or a repeating item on to its next date, logged in History. */
  private suspend fun finishIn(item: Item, now: LocalDateTime) {
    when (val outcome = ItemRules.finish(item, now)) {
      is FinishOutcome.Closed -> {
        items.update(ItemEntity.of(item.copy(done = true, doneAt = outcome.doneAt)))
        log(HistoryAction.DONE, item, now)
      }
      is FinishOutcome.MovedOn -> moveOn(item, outcome, now, HistoryAction.DONE)
    }
  }

  /** A repeating item's next date, with History keeping the date and reminders it had so Undo can put them back. */
  private suspend fun moveOn(item: Item, outcome: FinishOutcome.MovedOn, now: LocalDateTime, action: String) {
    items.closeSteps(item.id, Formats.storeMoment(now)!!)
    val had = reminders.forItem(item.id).map(ReminderEntity::toReminder)
    log(action, item, now, next = outcome.next, reminders = had)
    items.update(ItemEntity.of(item.copy(dueDate = outcome.next, usualDate = null)))
    reminders.deleteForItem(item.id)
    reminders.insertAll(outcome.reminders.map { ReminderEntity.of(item.id, it) })
  }

  private suspend fun reopenIn(item: Item, now: LocalDateTime, close: Long? = null): Boolean {
    val entry = history.latestClose(item.id)
    if (close != null && entry?.id != close) return false
    if (!item.done && entry?.nextDueDate == null) return false

    var reopened = item.copy(done = false, doneAt = null, canceled = false)
    if (entry?.nextDueDate != null) {
      reopened = reopened.copy(dueDate = Formats.readDate(entry.dueDate), usualDate = Formats.readDate(entry.usualDate))
      items.update(ItemEntity.of(reopened))
      reminders.deleteForItem(item.id)
      reminders.insertAll(HistoryEntity.decode(entry.reminders).map { ReminderEntity.of(item.id, it) })
      // Undoing a dose's Took it takes back the time it kept, so the record stays right. Whether it's a dose now
      // doesn't matter: the mark is that day's, and would come back as taken if it were made a dose again.
      entry.dueDate?.let { db.doses().forget(item.id, it) }
    } else {
      items.update(ItemEntity.of(reopened))
      reminders.dropMissed(item.id, Formats.storeMoment(now)!!)
    }
    log(HistoryAction.REOPENED, item, now, undoes = entry?.id)
    return true
  }

  /**
   * New reminders for an item's new date or choices. A Not now that's still waiting is kept. A card that was swiped
   * away and would come back once doesn't: the change answered it.
   */
  private suspend fun replanReminders(item: Item, now: LocalDateTime) {
    val kept = reminders.forItem(item.id).filter { it.followUp && !it.cameBack && Formats.readMoment(it.remindAt)!!.isAfter(now) }
    reminders.deleteForItem(item.id)
    reminders.insertAll(kept.map { it.copy(id = 0) })
    reminders.insertAll(ReminderPlan.build(item, now).map { ReminderEntity.of(item.id, it) })
  }

  private suspend fun log(
    action: String,
    item: Item,
    now: LocalDateTime,
    next: LocalDate? = null,
    reminders: List<StoredReminder>? = null,
    undoes: Long? = null,
  ): Long =
    history.insert(
      HistoryEntity(
        happenedAt = Formats.storeMoment(now)!!,
        action = action,
        itemId = item.id,
        kind = item.kind.name,
        title = item.title,
        dueDate = Formats.storeDate(item.dueDate),
        nextDueDate = Formats.storeDate(next),
        reminders = reminders?.let(HistoryEntity::encode),
        undoesId = undoes,
        usualDate = Formats.storeDate(item.usualDate),
      )
    )

  companion object {
    /** The time on the phone's clock, in whatever zone it's in right now. */
    val systemNow = Now { LocalDateTime.now() }
  }
}
