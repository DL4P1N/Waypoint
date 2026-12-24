package io.github.dl4p1n.waypoint.doses

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.plan.ReminderPlan
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.editedMoment
import io.github.dl4p1n.waypoint.data.extras.DoseTakenEntity
import io.github.dl4p1n.waypoint.sync.engine.PooledSql
import io.github.dl4p1n.waypoint.sync.engine.SyncSettle
import io.github.dl4p1n.waypoint.sync.engine.SyncSql
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/**
 * What [DoseStore.catchUp] did: the doses it moved on, and those of them it moved because another device had already
 * marked their day taken, whose cards can go.
 */
data class DoseCatchUp(val moved: Set<Long>, val alreadyTaken: Set<Long>)

/** A stored Took it as the rules read it. */
fun DoseTakenEntity.toTaken() = DoseTaken(StoredForms.readDate(dueOn)!!, StoredForms.readMoment(takenAt)!!)

/**
 * Doses on the shared database, for both phones, ported from the PC's WaypointDatabase.Doses: repeating reminders
 * marked as doses, answered with Took it. Each Took it keeps one dose_taken row for the day of the reminder it
 * answered, so a second Took it for that day, from any card or the list, is turned down instead of kept twice. Rows
 * are pruned after 30 days, and nothing counts missed days.
 *
 * [clock] is the phone's local time, and [todo] moves a dose on to its next date as Done does. Each change is one
 * transaction. The Android app's DoseRepository wraps this one with its alarms. Both phones move a dose on with
 * [catchUp]; the iPhone, which nothing wakes at midnight, also calls it before it reads or answers one.
 */
class DoseStore(private val db: WaypointDatabase, private val clock: () -> LocalDateTime, private val todo: TodoStore = TodoStore(db, clock)) {
  private val doses = db.doses()
  private val items = db.items()
  private val reminders = db.reminders()
  private val history = db.history()

  /** Mark as a dose, or Not a dose. Returns what to say, the PC's words. */
  suspend fun setDose(itemId: Long, dose: Boolean): String {
    val item = items.find(itemId) ?: return Doses.ONLY_REPEATING
    if (doses.setDose(itemId, dose) != 1) return Doses.ONLY_REPEATING
    return if (dose) Doses.nowADose(item.title) else Doses.plainAgain(item.title)
  }

  /** Took it from To do, the row's box or its menu: it counts for the dose's day, and only once. Null when it isn't a dose. */
  suspend fun take(itemId: Long): DoseReply? {
    val now = clock()
    return write { items.find(itemId)?.let { takeIn(it, null, now) } }
  }

  /**
   * An answer on a dose's card, for the day the card was for. [followUp] is set on the card Not now brought back,
   * which has no Not now of its own.
   */
  suspend fun answer(itemId: Long, dueOn: LocalDate, answer: DoseAnswer, followUp: Boolean): String {
    val now = clock()
    return write {
      val item = items.find(itemId)?.takeIf { !it.canceled } ?: return@write GONE
      answerIn(item, dueOn, answer, now, followUp)
    }
  }

  /** Every dose still kept, with its taken times from the last month, newest first. */
  suspend fun all(): List<DoseRecord> = doses.doses().map { item -> DoseRecord(item, taken(item.id)) }

  /** The doses still on To do, whose reminders a phone sets ahead. */
  suspend fun open(): List<ItemEntity> = doses.doses().filter { !it.done }

  /** The answer to "did I take my meds?" typed in the box, or null when it isn't one about a dose. */
  suspend fun reply(text: String): String? {
    if (Doses.parseQuestion(text) == null) return null
    return Doses.reply(text, all(), clock())
  }

  /**
   * Moves on every open dose whose day is over, the one rule both phones use: Android when its alarm wakes it at
   * midnight, when it starts, when To do opens and after a sync; the iPhone, which nothing wakes at midnight, whenever
   * it looks. It leaves what looking every midnight would have: each day that went by gets its own Past in History, as
   * the PC's MoveOnPastDoses does, so a late Took it, or a card still up for one of them, counts for that day and never
   * uses up the next. Today's still comes if today has one, and a Not now still coming back for the night that ended
   * stays ([TodoStore.finishIn]).
   *
   * A day that another device already marked taken, which a sync can bring after this phone moved the dose there,
   * isn't asked about again: the dose goes on to its next day with nothing new in History. One the user has edited
   * since is left where they put it. A Not now coming back for a night that's already taken goes. Old taken times are
   * pruned here too.
   */
  suspend fun catchUp(): DoseCatchUp {
    val now = clock()
    return write { sql ->
      val moved = LinkedHashSet<Long>()
      val taken = LinkedHashSet<Long>()
      for (late in past(now)) {
        var item = late
        var steps = 0
        while (item.dueOn!!.isBefore(now.date)) {
          // Further back than taken times are kept, the days in between don't matter: straight to today's.
          val asOf = if (steps++ < Doses.KEEP_DAYS) LocalDateTime(item.dueOn!!.plusDays(1), LocalTime(0, 0)) else now
          val elsewhere = takenElsewhere(item)
          if (elsewhere) taken += item.id
          SyncSettle.quietly(sql, item.id) {
            if (elsewhere) todo.moveOnQuietly(item, now, asOf, keepToday = true)
            else todo.finishIn(item, now, HistoryAction.PAST, keepToday = true, asOf = asOf)
          }
          moved += item.id
          item = items.find(item.id) ?: break
        }
      }
      for (item in doses.doses()) {
        if (item.done) continue
        if (takenElsewhere(item)) {
          SyncSettle.quietly(sql, item.id) { todo.moveOnQuietly(item, now) }
          moved += item.id
          taken += item.id
        }
        SyncSettle.quietly(sql, item.id) { dropLateNotNow(item.id, onlyTaken = true) }
      }
      prune(now)
      DoseCatchUp(moved, taken)
    }
  }

  /** When the day of an open dose is over, so an alarm wakes to move it on, or null when none is waiting for that. */
  suspend fun nextMoveOnAt(): LocalDateTime? {
    val today = clock().date
    return if (doses.anyOpenThrough(today.toString())) LocalDateTime(today.plusDays(1), LocalTime(0, 0)) else null
  }

  /** The times kept for one dose, newest first, for its log. */
  suspend fun taken(itemId: Long): List<DoseTaken> = doses.forItem(itemId).map { it.toTaken() }

  /**
   * Whether [day]'s card for an open dose has nothing left to answer: it was marked taken, or the dose moved on from
   * it with an answer, on that very day (Skip) or as Done elsewhere. One that only went past at midnight can still be
   * answered with Took it.
   */
  suspend fun settled(item: ItemEntity, day: LocalDate): Boolean {
    if (doses.on(item.id, day.toString()) != null) return true
    val due = item.dueOn ?: return true
    if (!due.isAfter(day)) return false
    val past = history.latestPast(item.id, day.toString())?.let { StoredForms.readMoment(it.happenedAt) } ?: return true
    return !past.date.isAfter(day)
  }

  private suspend fun past(now: LocalDateTime): List<ItemEntity> = doses.past(now.date.toString())

  /** Whether the day the dose is on was already marked taken, on another device, since it was last edited. */
  private suspend fun takenElsewhere(item: ItemEntity): Boolean {
    val taken = item.dueDate?.let { doses.on(item.id, it) }?.toTaken() ?: return false
    return item.editedMoment?.isAfter(taken.takenAt) != true
  }

  /**
   * The Not now coming back for a night that's over ([Doses.cardDay]) goes once that night is answered, as the PC's
   * DropLateNotNow: Took it or Skip on its card, or Took it from the list. With [onlyTaken], only one whose night is
   * marked taken, wherever that was. The next dose's reminders stay.
   */
  private suspend fun dropLateNotNow(itemId: Long, onlyTaken: Boolean = false) {
    val item = items.find(itemId) ?: return
    val due = item.dueOn ?: return
    for (row in reminders.forItem(itemId)) {
      if (!row.followUp) continue
      val day = Doses.cardDay(item, row) ?: continue
      if (day.isBefore(due) && (!onlyTaken || doses.on(itemId, day.toString()) != null)) reminders.delete(row.id)
    }
  }

  private suspend fun prune(now: LocalDateTime) = doses.prune(StoredForms.storeMoment(Doses.keptSince(now))!!)

  /** Took it, kept once for [dueOn]. Null when the item isn't a dose, so the caller finishes it as usual. */
  private suspend fun takeIn(item: ItemEntity, dueOn: LocalDate?, now: LocalDateTime): DoseReply? {
    val current = item.dueOn
    if (!Doses.isDose(item) || item.done || current == null) return null
    val today = now.date
    // Just after midnight, with today's still ahead, a Took it with no day of its own is about last night's dose. One
    // already kept for last night stays as it is, so a second tap (or one after taking it on time) can't use up
    // tonight's and stop its reminder. One that went past untaken (Past in History) is taken now.
    val late = if (dueOn == null) Doses.lateDay(item, now) else null
    late?.let { doses.on(item.id, it.toString()) }?.let { return DoseReply(Doses.alreadyTaken(it.toTaken().takenAt, now), false) }
    val day = dueOn ?: late?.takeIf { history.latestPast(item.id, it.toString()) != null } ?: if (!current.isAfter(today)) current else today
    if (dueOn == null && current.isAfter(today)) {
      val latest = doses.forItem(item.id).firstOrNull()?.toTaken()
      // Already taken today, and the reminder has moved on to the next one.
      if (latest != null && latest.takenAt.date == today) return DoseReply(Doses.alreadyTaken(latest.takenAt, now), false)
    }
    doses.on(item.id, day.toString())?.let { return DoseReply(Doses.alreadyTaken(it.toTaken().takenAt, now), false) }
    doses.insert(DoseTakenEntity(itemId = item.id, dueOn = day.toString(), takenAt = StoredForms.storeMoment(now)!!))
    if (current == day) {
      // The same as Done on a repeating reminder: on to the next one, and Done in History.
      todo.finishIn(item, now, HistoryAction.DONE)
    } else {
      // That day already moved on unanswered, so its History entry now says it was done.
      history.latestPast(item.id, day.toString())?.let { history.setAction(it.id, HistoryAction.DONE, StoredForms.storeMoment(now)!!) }
      dropLateNotNow(item.id)
    }
    prune(now)
    return DoseReply(Doses.marked(item.title, now), true)
  }

  private suspend fun answerIn(item: ItemEntity, dueOn: LocalDate, answer: DoseAnswer, now: LocalDateTime, followUp: Boolean): String {
    if (answer == DoseAnswer.Took) {
      takeIn(item, dueOn, now)?.let { return it.text }
      // No longer a dose, so Took it is plain Done.
      if (!item.done && item.dueOn == dueOn) todo.finishIn(item, now, HistoryAction.DONE)
      return "Done: ${item.title}"
    }
    doses.on(item.id, dueOn.toString())?.let { return Doses.alreadyTaken(it.toTaken().takenAt, now) }
    // Answered some other way already, such as Skip on the PC, or a late card after midnight moved the dose on: that
    // night is over, and tonight's stays as it is.
    if (item.done || item.dueOn != dueOn) {
      dropLateNotNow(item.id)
      return Doses.movedOn(item.title)
    }
    if (answer == DoseAnswer.Skip) {
      todo.finishIn(item, now, HistoryAction.PAST)
      return Doses.skipped(item.title)
    }
    // Once only: the card that comes back has no Not now.
    if (!followUp) {
      val at = now.plusMinutes(ReminderPlan.NOT_NOW_MINUTES.toLong())
      reminders.insert(ReminderEntity(itemId = item.id, remindAt = StoredForms.storeMoment(at)!!, followUp = true, dueOn = dueOn.toString()))
    }
    return Doses.backOnce(ReminderPlan.NOT_NOW_MINUTES, item.title)
  }

  /** One write transaction; the DAO calls inside it share its connection. */
  private suspend fun <R> write(block: suspend (SyncSql) -> R): R = db.useWriterConnection { it.immediateTransaction { block(PooledSql(this)) } }

  companion object {
    const val GONE = "That reminder is gone."
  }
}
