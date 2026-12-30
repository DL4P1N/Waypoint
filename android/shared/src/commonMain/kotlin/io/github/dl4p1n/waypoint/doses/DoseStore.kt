package io.github.dl4p1n.waypoint.doses

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.plan.ReminderPlan
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.HistoryEntity
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.dueAt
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

/** A day of a dose that's still to ask about on this phone, and when ([DoseStore.stillToAsk]). */
data class DoseAsk(val item: ItemEntity, val day: LocalDate, val at: LocalDateTime) {
  /** The dose, the day and the time, as [PendingDoseAsks] keeps it. */
  val key: String get() = "${item.id}@$day/${StoredForms.storeMoment(at)}"
}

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
      val kept = now.date.minusDays(Doses.KEEP_DAYS.toLong())
      for (late in past(now)) {
        var item = late
        while (true) {
          val due = item.dueOn?.takeIf { it.isBefore(now.date) } ?: break
          // The midnight that ended this day. Further back than taken times are kept, the days in between don't
          // matter: one step from the day it was left on to the first day still kept, then each night after, so the
          // newest nights are the ones written out and last night is always one of them.
          val after = due.plusDays(1)
          val asOf = LocalDateTime(if (after.isBefore(kept)) kept else after, LocalTime(0, 0))
          val elsewhere = takenElsewhere(item)
          if (elsewhere) taken += item.id
          SyncSettle.quietly(sql, item.id) {
            if (elsewhere) todo.moveOnQuietly(item, now, asOf, keepToday = true)
            else todo.finishIn(item, now, HistoryAction.PAST, keepToday = true, asOf = asOf)
          }
          moved += item.id
          item = items.find(item.id)?.takeIf { it.dueOn?.isAfter(due) == true } ?: break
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

  /**
   * The days still to ask about here though the dose has moved on from them. Another device, where midnight comes
   * sooner (a PC at home while this phone travels west), let the day go by as Past, and a sync brought that here while
   * the day isn't over: the dose is on its next day everywhere, and this phone still asks at the dose's time. Nothing
   * is written for it, so the devices never move the dose back and forth; Took it, Not now and Skip on that card
   * answer for the day itself ([answer]). A day that's taken, skipped or over here isn't one. Today and tomorrow
   * cover any two time zones.
   */
  suspend fun stillToAsk(): List<DoseAsk> {
    val today = clock().date
    return open().flatMap { item ->
      listOf(today, today.plusDays(1)).filter { leftElsewhere(item, it) != null }.map { DoseAsk(item, it, ReminderPlan.dueMoment(it, item.dueAt)) }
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
   * answered with Took it, and so can a day nothing here has any word of: in doubt the card stays, since a card too
   * many is better than a dose nobody was asked about. The PC's DoseDaySettled.
   */
  suspend fun settled(item: ItemEntity, day: LocalDate): Boolean {
    if (doses.on(item.id, day.toString()) != null) return true
    val due = item.dueOn ?: return true
    if (!due.isAfter(day)) return false
    val close = history.closeOf(item.id, day.toString()) ?: return false
    if (close.action == HistoryAction.DONE) return true
    return StoredForms.readMoment(close.happenedAt)?.date?.isAfter(day) == false
  }

  /**
   * Whether a card for [day] of the dose [itemId] has nothing left to answer ([settled]), for the Android app, which
   * keeps one card to an item. False for an item that's done, deleted or no longer a dose, whose card goes its own
   * way, so a card is only ever taken down for its own day.
   */
  suspend fun cardSettled(itemId: Long, day: LocalDate): Boolean {
    val item = items.find(itemId)?.takeIf { !it.done && !it.canceled && Doses.isDose(it) } ?: return false
    return settled(item, day)
  }

  private suspend fun past(now: LocalDateTime): List<ItemEntity> = doses.past(now.date.toString())

  /**
   * The Past that moved the dose on from [day] while that day isn't over here, or null: it was written after the day
   * by the clock of the device that wrote it, which is how a day that went by at midnight reads (Skip is written on
   * the day itself, [settled]), and nothing has marked the day taken.
   */
  private suspend fun leftElsewhere(item: ItemEntity, day: LocalDate): HistoryEntity? {
    if (day.isBefore(clock().date) || item.dueOn?.isAfter(day) != true) return null
    if (doses.on(item.id, day.toString()) != null) return null
    val close = history.closeOf(item.id, day.toString())?.takeIf { it.action == HistoryAction.PAST } ?: return null
    return close.takeIf { StoredForms.readMoment(it.happenedAt)?.date?.isAfter(day) == true }
  }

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

  /**
   * Took it, kept once for [dueOn], the day the card was for. Null when the item isn't a dose, so the caller finishes
   * it as usual. Without a day it's the dose whose time is nearest when midnight lies between, and otherwise today's,
   * as the PC's TakeDose (tests/vectors/dose-marks.json holds both to it):
   * - Tomorrow's, less than six hours before one due just after midnight ([Doses.earlyDay]). A 12:30 AM dose taken at
   *   11:50 PM is the one coming, so its reminder doesn't follow 40 minutes later. Today's, if it was never marked,
   *   goes by as Past and the reply says it isn't marked.
   * - Yesterday's, less than six hours after it went by with today's still ahead ([Doses.lateDay]). One already kept
   *   for last night stays as it is, so a second tap (or one after taking it on time) can't use up tonight's and stop
   *   its reminder. One that went past untaken (Past in History) is taken now.
   * - Otherwise the dose's own day, or today once it has moved past today.
   */
  private suspend fun takeIn(given: ItemEntity, dueOn: LocalDate?, now: LocalDateTime): DoseReply? {
    var item = given
    var current = item.dueOn
    if (!Doses.isDose(item) || item.done || current == null) return null
    val today = now.date
    val early = if (dueOn == null) Doses.earlyDay(item, now) else null
    val late = if (dueOn == null && early == null) Doses.lateDay(item, now) else null
    late?.let { doses.on(item.id, it.toString()) }?.let { return DoseReply(Doses.alreadyTaken(it.toTaken(), now), false) }
    val day = dueOn ?: early ?: late?.takeIf { history.latestPast(item.id, it.toString()) != null } ?: if (!current.isAfter(today)) current else today
    // Today's, when another device's midnight moved the dose on while today isn't over here, is still to mark.
    if (dueOn == null && early == null && current.isAfter(today) && leftElsewhere(item, today) == null) {
      val latest = doses.forItem(item.id).firstOrNull()?.toTaken()
      // Already taken today, and the reminder has moved on to the next one.
      if (latest != null && latest.takenAt.date == today) return DoseReply(Doses.alreadyTaken(latest, now), false)
      // Or taken last night, with the next one not until tomorrow or later (every other day): a second press just
      // after midnight is still about last night's, and never a mark for a day that has no dose.
      Doses.askedNight(item.dueAt, now)?.let { doses.on(item.id, it.toString()) }?.let { return DoseReply(Doses.alreadyTaken(it.toTaken(), now), false) }
    }
    doses.on(item.id, day.toString())?.let { return DoseReply(Doses.alreadyTaken(it.toTaken(), now), false) }
    // Taken early for tomorrow's: a day still waiting goes by unanswered first, as it would at midnight, so it's Past
    // in History and never reads as taken. One another device already marked just moves on.
    while (early != null && current != null && current.isBefore(day)) {
      if (doses.on(item.id, current.toString()) != null) todo.moveOnQuietly(item, now, keepToday = true)
      else todo.finishIn(item, now, HistoryAction.PAST, keepToday = true)
      item = items.find(item.id) ?: return null
      current = item.dueOn
    }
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
    return DoseReply(markedReply(item, day, early != null, now), true)
  }

  /**
   * What a kept Took it says. It names the dose when that isn't the day it was pressed on, and around a dose due just
   * after midnight it also says which one is left unmarked, so neither a missed one nor the one coming is hidden: taken
   * early with today's never marked, "..., for tomorrow's dose. Today's isn't marked."; a card for today's answered
   * that late, "..., for today's dose. Tomorrow's 12:30 AM dose isn't marked."
   */
  private suspend fun markedReply(item: ItemEntity, day: LocalDate, early: Boolean, now: LocalDateTime): String {
    val today = now.date
    if (early) {
      val missed = doses.on(item.id, today.toString()) == null && history.latestPast(item.id, today.toString()) != null
      return Doses.marked(item.title, now, day) + if (missed) " " + Doses.TODAY_NOT_MARKED else ""
    }
    val time = item.dueAt
    val tomorrow = Doses.nightAhead(time, now)
    val next = items.find(item.id)?.let { Doses.nextDay(it, today) }
    return if (day == today && time != null && tomorrow != null && next == tomorrow && doses.on(item.id, tomorrow.toString()) == null) {
      Doses.markedBeforeNext(item.title, now, time)
    } else {
      Doses.marked(item.title, now, day)
    }
  }

  private suspend fun answerIn(item: ItemEntity, dueOn: LocalDate, answer: DoseAnswer, now: LocalDateTime, followUp: Boolean): String {
    if (answer == DoseAnswer.Took) {
      takeIn(item, dueOn, now)?.let { return it.text }
      // No longer a dose, so Took it is plain Done.
      if (!item.done && item.dueOn == dueOn) todo.finishIn(item, now, HistoryAction.DONE)
      return "Done: ${item.title}"
    }
    doses.on(item.id, dueOn.toString())?.let { return Doses.alreadyTaken(it.toTaken(), now) }
    if (item.done || item.dueOn != dueOn) {
      if (!item.done) afterMovingOn(item, dueOn, answer, now, followUp)?.let { return it }
      // Answered some other way already, such as Skip on the PC, or a late card long after midnight moved the dose
      // on: that night is over, and tonight's stays as it is.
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

  /**
   * Skip or Not now on a card for [day], which the dose has moved on from with no answer. Null when there's nothing
   * left to do for that day, so the card hears the dose has moved on.
   * - Not now brings the card back once more for that day while [Doses.comesBack] says so: just after midnight on
   *   last night's card, or on a day another device's midnight ended that isn't over here. The one that comes back
   *   answers for [day] and leaves the next dose alone, and it has no Not now.
   * - Skip settles a day that isn't over here ([leftElsewhere]): its Past is now written on the day itself, which is
   *   how every device reads a Skip, so nothing asks about it again. A day that's over stays as it went by.
   */
  private suspend fun afterMovingOn(item: ItemEntity, day: LocalDate, answer: DoseAnswer, now: LocalDateTime, followUp: Boolean): String? {
    if (item.dueOn?.isAfter(day) != true) return null
    if (answer == DoseAnswer.Skip) {
      val past = leftElsewhere(item, day) ?: return null
      history.setAction(past.id, HistoryAction.PAST, StoredForms.storeMoment(now)!!)
      dropLateNotNow(item.id)
      return Doses.skipped(item.title)
    }
    if (followUp || !Doses.comesBack(day, item.dueAt, now) || settled(item, day)) return null
    // Once only, whichever card of that day asks.
    if (reminders.forItem(item.id).none { it.followUp && Doses.cardDay(item, it) == day }) {
      val at = now.plusMinutes(ReminderPlan.NOT_NOW_MINUTES.toLong())
      reminders.insert(ReminderEntity(itemId = item.id, remindAt = StoredForms.storeMoment(at)!!, followUp = true, dueOn = day.toString()))
    }
    return Doses.backOnce(ReminderPlan.NOT_NOW_MINUTES, item.title)
  }

  /** One write transaction; the DAO calls inside it share its connection. */
  private suspend fun <R> write(block: suspend (SyncSql) -> R): R = db.useWriterConnection { it.immediateTransaction { block(PooledSql(this)) } }

  companion object {
    const val GONE = "That reminder is gone."
  }
}
