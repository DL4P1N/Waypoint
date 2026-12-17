package io.github.dl4p1n.waypoint.data.extras

import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.DoseAnswer
import io.github.dl4p1n.waypoint.core.DoseRecord
import io.github.dl4p1n.waypoint.core.DoseReply
import io.github.dl4p1n.waypoint.core.Doses
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.cards.TransitionAssist
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.Now
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.ReminderSync
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.toItem
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Doses, ported from the PC's WaypointDatabase.Doses: repeating reminders marked as doses, answered with Took it. Each
 * Took it keeps one dose_taken row for the day of the reminder it answered, so a second Took it for that day, from any
 * card or the list, is turned down instead of kept twice. Rows are pruned after 30 days, and nothing counts missed days.
 */
class DoseRepository(
  private val db: WaypointDatabase,
  private val clock: Now,
  private val todo: TodoRepository,
  var sync: ReminderSync = ReminderSync.None,
) {
  private val doses = db.doses()
  private val items = db.items()
  private val reminders = db.reminders()
  private val history = db.history()

  /** Mark as a dose, or Not a dose. Returns what to say, the PC's words. */
  suspend fun setDose(itemId: Long, dose: Boolean): String {
    val item = items.find(itemId)?.toItem() ?: return Doses.ONLY_REPEATING
    if (doses.setDose(itemId, dose) != 1) return Doses.ONLY_REPEATING
    sync.rearm()
    return if (dose) Doses.nowADose(item.title) else Doses.plainAgain(item.title)
  }

  /** Took it from To do, the row's box or its menu: it counts for the dose's day, and only once. Null when it isn't a dose. */
  suspend fun take(itemId: Long): DoseReply? {
    val now = clock.now()
    val reply = db.withTransaction { items.find(itemId)?.toItem()?.let { takeIn(it, null, now) } }
    afterChange(itemId)
    return reply
  }

  /**
   * An answer on a dose's card, for the day the card was for. [followUp] is set on the card Not now brought back,
   * which has no Not now of its own.
   */
  suspend fun answer(itemId: Long, dueOn: LocalDate, answer: DoseAnswer, followUp: Boolean): String {
    val now = clock.now()
    val reply =
      db.withTransaction {
        val item = items.find(itemId)?.toItem()?.takeIf { !it.canceled } ?: return@withTransaction "That reminder is gone."
        answerIn(item, dueOn, answer, now, followUp)
      }
    afterChange(itemId)
    return reply
  }

  /** Every dose still kept, with its taken times from the last month, newest first. */
  suspend fun all(): List<DoseRecord> = doses.doses().map { e -> DoseRecord(e.toItem(), doses.forItem(e.id).map { it.toTaken() }) }

  /** The answer to "did I take my meds?" typed in the box, or null when it isn't one about a dose. */
  suspend fun reply(text: String): String? {
    if (Doses.parseQuestion(text) == null) return null
    return Doses.reply(text, all(), clock.now())
  }

  /**
   * A dose left unanswered moves on once its day is over, the same as a repeating reminder that went past, so a missed
   * day is simply gone. Today's still comes if today has one. Old taken times are pruned here too. Returns whether any moved.
   */
  suspend fun moveOnPast(): Boolean {
    val now = clock.now()
    val moved =
      db.withTransaction {
        val past = doses.past(now.toLocalDate().toString()).map { it.toItem() }
        for (item in past) todo.finishIn(item, now, HistoryAction.PAST, keepToday = true)
        doses.prune(Formats.storeMoment(Doses.keptSince(now))!!)
        past.isNotEmpty()
      }
    if (moved) sync.rearm()
    return moved
  }

  /** When the day of an open dose is over, so the alarm wakes to move it on, or null when none is waiting for that. */
  suspend fun nextMoveOnAt(): LocalDateTime? {
    val today = clock.now().toLocalDate()
    return if (doses.anyOpenThrough(today.toString())) today.plusDays(1).atStartOfDay() else null
  }

  /** The times kept for one dose, newest first, for its log. */
  suspend fun taken(itemId: Long) = doses.forItem(itemId).map { it.toTaken() }

  private suspend fun afterChange(itemId: Long) {
    sync.clear(listOf(itemId))
    sync.rearm()
  }

  /** Took it, kept once for [dueOn]. Null when the item isn't a dose, so the caller finishes it as usual. */
  private suspend fun takeIn(item: Item, dueOn: LocalDate?, now: LocalDateTime): DoseReply? {
    val current = item.dueDate
    if (!Doses.isDose(item) || item.done || current == null) return null
    val today = now.toLocalDate()
    // Just after midnight, with last night's gone past untaken, it's last night's that was taken.
    val late = if (dueOn == null) Doses.lateDay(item, now)?.takeIf { missedUntaken(item.id, it) } else null
    val day = dueOn ?: late ?: if (!current.isAfter(today)) current else today
    if (dueOn == null && current.isAfter(today)) {
      val latest = doses.forItem(item.id).firstOrNull()?.toTaken()
      // Already taken today, and the reminder has moved on to the next one.
      if (latest != null && latest.takenAt.toLocalDate() == today) return DoseReply(Doses.alreadyTaken(latest.takenAt, now), false)
    }
    doses.on(item.id, day.toString())?.let { return DoseReply(Doses.alreadyTaken(it.toTaken().takenAt, now), false) }
    doses.insert(DoseTakenEntity(itemId = item.id, dueOn = day.toString(), takenAt = Formats.storeMoment(now)!!))
    if (current == day) {
      // The same as Done on a repeating reminder: on to the next one, and Done in History.
      todo.finishIn(item, now, HistoryAction.DONE)
    } else {
      // That day already moved on unanswered, so its History entry now says it was done.
      history.latestPast(item.id, day.toString())?.let { history.setAction(it.id, HistoryAction.DONE, Formats.storeMoment(now)!!) }
      reminders.forItem(item.id).filter { it.followUp && it.dueOn == day.toString() }.forEach { reminders.delete(it.id) }
    }
    doses.prune(Formats.storeMoment(Doses.keptSince(now))!!)
    return DoseReply(Doses.marked(item.title, now), true)
  }

  /** Whether [day]'s dose went past with nothing marked: History has it as Past, and no Took it was kept for it. */
  private suspend fun missedUntaken(itemId: Long, day: LocalDate): Boolean =
    doses.on(itemId, day.toString()) == null && history.latestPast(itemId, day.toString()) != null

  private suspend fun answerIn(item: Item, dueOn: LocalDate, answer: DoseAnswer, now: LocalDateTime, followUp: Boolean): String {
    if (answer == DoseAnswer.Took) {
      takeIn(item, dueOn, now)?.let { return it.text }
      // No longer a dose, so Took it is plain Done.
      if (!item.done && item.dueDate == dueOn) todo.finishIn(item, now, HistoryAction.DONE)
      return "Done: ${item.title}"
    }
    doses.on(item.id, dueOn.toString())?.let { return Doses.alreadyTaken(it.toTaken().takenAt, now) }
    // Answered some other way already, such as Skip on the PC.
    if (item.done || item.dueDate != dueOn) return Doses.movedOn(item.title)
    if (answer == DoseAnswer.Skip) {
      todo.finishIn(item, now, HistoryAction.PAST)
      return Doses.skipped(item.title)
    }
    // Once only: the card that comes back has no Not now.
    if (!followUp) {
      reminders.insert(
        ReminderEntity(
          itemId = item.id,
          remindAt = Formats.storeMoment(TransitionAssist.followUpAt(now))!!,
          followUp = true,
          dueOn = dueOn.toString(),
        )
      )
    }
    return Doses.backOnce(TransitionAssist.FOLLOW_UP_MINUTES, item.title)
  }
}
