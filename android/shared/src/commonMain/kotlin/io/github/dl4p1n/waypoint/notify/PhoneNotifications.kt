package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.calendar.CalendarReminder
import io.github.dl4p1n.waypoint.calendar.CalendarReminders
import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.calendar.LeaveMoment
import io.github.dl4p1n.waypoint.calendar.LeaveStage
import io.github.dl4p1n.waypoint.calendar.TimeToLeave
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.plan.ReminderPlan
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusHours
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.data.usualOn
import io.github.dl4p1n.waypoint.doses.DoseAsk
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.evening.BedtimeSettings
import io.github.dl4p1n.waypoint.evening.BedtimeTask
import io.github.dl4p1n.waypoint.evening.NotificationKind
import io.github.dl4p1n.waypoint.evening.PlannedNotification
import io.github.dl4p1n.waypoint.sessions.Session
import io.github.dl4p1n.waypoint.sessions.SessionMachine
import io.github.dl4p1n.waypoint.sessions.SessionStatus
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/*
 * The notifications a phone sets ahead with the system (the iPhone's UNUserNotificationCenter), rather than waking up
 * to check: To do's reminders, the evening's (EveningNotifications) and calendar events' reminders, merged soonest first and held to the system's
 * limit. Pure; the clock is passed in. NotificationRefill hands the list to the phone.
 */

/** Which part of Waypoint a notification is from, for what its buttons and a tap on it do. */
enum class PhoneKind {
  /** A reminder on To do. */
  Todo,

  /** A bedtime stage, its snooze, the morning briefing or the Sunday summary. */
  Evening,

  /** A calendar event's reminder by its type, or its Remind me before. */
  Calendar,

  /** Time to leave for a class, exam or appointment, or its heads-up 15 minutes before. */
  Leave,

  /** A Start session's check-in when its two minutes are up. */
  Session,

  /** The budget's: a waiting purchase whose wait is over. */
  Money,

  /** Waypoint's own note, such as the one that says to open it when the list was cut short. */
  Notice,
}

/**
 * One notification to set: its lasting [id] (the same each time the list is made, so setting it again replaces it),
 * its local wall time [at], the words, and its [category] of buttons. [extras] carry what a button needs (the item,
 * the reminder, the night's morning, the step) and the page a tap opens.
 *
 * [exact] is set for one that belongs to a real moment (a calendar event's reminder, Time to leave): the phone sets
 * it for that moment, so it still goes off on time after the phone changes time zone, and in the hour the clocks go
 * back. Without it, [at] is a floating wall time (To do's 9:00 stays 9:00 wherever the phone is, and the evening's).
 */
data class PhoneNotification(
  val id: String,
  val at: LocalDateTime,
  val title: String,
  val body: String,
  val kind: PhoneKind,
  val subtitle: String? = null,
  val category: String? = null,
  val extras: Map<String, String> = emptyMap(),
  /** Which ones group together in the phone's list: where they're from ("todo", "bedtime"), or one commitment's Time to leave. */
  val thread: String = id.substringBefore(':'),
  /** The moment it's for, whatever the zone, or null to go off at [at] on the phone's clock. */
  val exact: Instant? = null,
)

/** A button on a notification. One that [opensApp] brings the app to the front; the rest work in the background. */
data class PhoneAction(val id: String, val title: String, val opensApp: Boolean = false)

/** A set of buttons the system keeps under one name, which a notification picks by [PhoneNotification.category]. */
data class PhoneCategory(val id: String, val actions: List<PhoneAction>)

/**
 * The buttons, with the Android app's words: Done and Not now on a reminder (Got it on one that can't be finished),
 * Took it, Not now and Skip on a dose, and on a bedtime stage "Done: <step>" for a wind-down step, Save my spot on one that asks for it (it opens the form), Not now
 * on the bedtime stage itself, and Skip tonight on every one.
 */
object PhoneActions {
  const val DONE = "Done"
  const val NOT_NOW = "Not now"
  const val GOT_IT = "Got it"
  const val SKIP_TONIGHT = "Skip tonight"

  /** A wind-down step's button, as the PC's: "Done: Stretch". */
  fun doneLabel(step: String) = "Done: $step"

  const val TODO_DONE = "todo.done"
  const val TODO_NOT_NOW = "todo.notnow"
  const val TODO_GOT_IT = "todo.gotit"
  const val DOSE_TOOK = "dose.took"
  const val DOSE_NOT_NOW = "dose.notnow"
  const val DOSE_SKIP = "dose.skip"
  const val BEDTIME_DONE = "bedtime.done"
  const val BEDTIME_NOT_NOW = "bedtime.notnow"
  const val BEDTIME_SKIP = "bedtime.skip"
  const val BEDTIME_SAVE_SPOT = "bedtime.savespot"
  const val CALENDAR_GOT_IT = "calendar.gotit"

  /** A reminder whose card finishes it: Done and Not now. */
  const val TODO_FINISHES = "todo"

  /** A reminder for an exam or an event: Got it and Not now. */
  const val TODO_PLAIN = "todo-plain"

  /** The one Not now brought back, so it comes back only once: Done alone, or Got it alone. */
  const val TODO_ONCE = "todo-once"
  const val TODO_PLAIN_ONCE = "todo-plain-once"

  /** A waiting purchase whose wait is over: the Budget page's Bought it and Let it go. */
  const val BOUGHT_IT = "Bought it"
  const val LET_IT_GO = "Let it go"
  const val WAIT_BOUGHT = "wait.bought"
  const val WAIT_LET_GO = "wait.letgo"
  const val WAIT = "wait"

  val waitButtons = listOf(PhoneAction(WAIT_BOUGHT, BOUGHT_IT), PhoneAction(WAIT_LET_GO, LET_IT_GO))

  /** A dose: Took it, Not now and Skip. */
  const val DOSE = "dose"

  /** The dose's card Not now brought back, which comes back only once: Took it and Skip. */
  const val DOSE_ONCE = "dose-once"

  /** A calendar event's reminder for an exam, an appointment or one the user asked for: Got it. */
  const val CALENDAR = "calendar"

  /** A bedtime stage: Skip tonight. */
  const val BEDTIME = "bedtime"

  /** The bedtime stage itself and its snooze: Not now and Skip tonight. */
  const val BEDTIME_BED = "bedtime-bed"

  /** A stage that asks for a spot, until one is saved tonight: Save my spot and Skip tonight. */
  const val BEDTIME_SPOT = "bedtime-spot"

  /** A wind-down step's stage: Done: <step> and Skip tonight. */
  fun bedtimeStep(task: BedtimeTask) = "bedtime-step-${task.name}"

  /** The extras' keys. */
  const val ITEM = "item"
  const val REMINDER = "reminder"
  /** The day a dose's card is for, and whether it's the one Not now brought back. */
  const val DAY = "day"
  const val FOLLOW_UP = "followup"
  const val MORNING = "morning"
  const val STEP = "step"
  const val PAGE = "page"
  /** The section of Budget a tap opens, by its BudgetSection name. */
  const val SECTION = "section"

  /** Every category, with the wind-down steps named as [settings] name them. */
  fun categories(settings: BedtimeSettings): List<PhoneCategory> {
    val skip = PhoneAction(BEDTIME_SKIP, SKIP_TONIGHT)
    val took = PhoneAction(DOSE_TOOK, Doses.TOOK_IT)
    val skipDose = PhoneAction(DOSE_SKIP, Doses.SKIP)
    return listOf(
      PhoneCategory(TODO_FINISHES, listOf(PhoneAction(TODO_DONE, DONE), PhoneAction(TODO_NOT_NOW, NOT_NOW))),
      PhoneCategory(TODO_PLAIN, listOf(PhoneAction(TODO_GOT_IT, GOT_IT), PhoneAction(TODO_NOT_NOW, NOT_NOW))),
      PhoneCategory(TODO_ONCE, listOf(PhoneAction(TODO_DONE, DONE))),
      PhoneCategory(TODO_PLAIN_ONCE, listOf(PhoneAction(TODO_GOT_IT, GOT_IT))),
      PhoneCategory(DOSE, listOf(took, PhoneAction(DOSE_NOT_NOW, NOT_NOW), skipDose)),
      PhoneCategory(DOSE_ONCE, listOf(took, skipDose)),
      PhoneCategory(CALENDAR, listOf(PhoneAction(CALENDAR_GOT_IT, GOT_IT))),
      PhoneCategory(WAIT, waitButtons),
      PhoneCategory(BEDTIME, listOf(skip)),
      PhoneCategory(BEDTIME_SPOT, listOf(PhoneAction(BEDTIME_SAVE_SPOT, SavedSpots.TITLE, opensApp = true), skip)),
      PhoneCategory(BEDTIME_BED, listOf(PhoneAction(BEDTIME_NOT_NOW, NOT_NOW), skip)),
      PhoneCategory(bedtimeStep(BedtimeTask.EveningStep), listOf(PhoneAction(BEDTIME_DONE, doneLabel(settings.eveningStepLabel())), skip)),
      PhoneCategory(bedtimeStep(BedtimeTask.WindDownStep), listOf(PhoneAction(BEDTIME_DONE, doneLabel(settings.windDownStepLabel())), skip)),
    )
  }
}

/**
 * To do's reminders as notifications set ahead: each reminder row of an open item at its time, with the item's kind
 * over its title, as Android's reminder card. On Android the reminder is settled when it goes off (one that keeps
 * reminding comes back every so often until it's done); a phone that sets them ahead lays out those returns now,
 * [REPEATS_AHEAD] of them within [REPEAT_HOURS] hours, and Done stops the rest.
 */
object TodoNotifications {
  /** Not now's wait on a plain reminder: back once, in 10 minutes ([ReminderPlan.NOT_NOW_MINUTES]). */
  const val NOT_NOW_MINUTES = ReminderPlan.NOT_NOW_MINUTES

  const val REPEATS_AHEAD = 6
  const val REPEAT_HOURS = 24L

  const val PAGE = "Todo"

  fun id(reminderId: Long, repeat: Int = 0) = if (repeat == 0) "todo:$reminderId" else "todo:$reminderId:$repeat"

  /** The reminder a To do notification's id names ("todo:12" or a return, "todo:12:3"), or null for another kind. */
  fun reminderOf(id: String): Long? {
    val parts = id.split(':')
    if (parts.size !in 2..3 || parts[0] != "todo") return null
    if (parts.size == 3 && parts[2].toIntOrNull() == null) return null
    return parts[1].toLongOrNull()
  }

  /** Which return a To do notification's id is: 0 for "todo:12", 3 for "todo:12:3". Later returns have higher numbers. */
  fun returnOf(id: String): Int = id.split(':').getOrNull(2)?.toIntOrNull() ?: 0

  /**
   * The [delivered] To do notifications to take out of the phone's list because a later return of the same reminder
   * is there too: at most one card per reminder stays, the latest. A return's number is how many of the reminder's
   * rhythm steps after its time it's for ([plan]), so it only grows and the highest is always the newest, however many
   * times the list was set again between. The phone can't do this itself: the returns are separate requests set ahead
   * (a pending id has to be unique), so going out never replaces an older card, and the app has to take it away.
   */
  fun superseded(delivered: Collection<String>): List<String> {
    val newest = HashMap<Long, Int>()
    for (id in delivered) {
      val reminder = reminderOf(id) ?: continue
      val n = returnOf(id)
      if (n > (newest[reminder] ?: -1)) newest[reminder] = n
    }
    return delivered.filter { id -> reminderOf(id)?.let { returnOf(id) < newest.getValue(it) } == true }.distinct()
  }

  /** The reminders whose item is still open: their notifications may stay in the phone's list. */
  fun openReminders(reminders: List<ReminderEntity>, items: Map<Long, ItemEntity>): Set<Long> =
    reminders.filter { row -> items[row.itemId]?.let { !it.done && !it.canceled } == true }.map { it.id }.toSet()

  /** The item's kind, or null for one this phone doesn't know. */
  fun kind(item: ItemEntity): ItemKind? = ItemKind.entries.firstOrNull { it.name == item.kind }

  /** Whether the card's main button is Done (one that keeps reminding, or a Reminder, Task or Deadline), as Android's CardRules.cardFinishes. */
  fun finishes(item: ItemEntity): Boolean =
    item.repeatMinutes != null || kind(item).let { it == ItemKind.Reminder || it == ItemKind.Task || it == ItemKind.Deadline }

  /** Not now waits for the item's own repeat when it keeps reminding, or 10 minutes, once. */
  fun notNowMinutes(item: ItemEntity): Int = ReminderPlan.notNowMinutes(item.repeatMinutes)

  /**
   * The notifications for [reminders] (open items' rows, from ReminderDao.open) strictly after [now], soonest first.
   * [items] holds their items by id; a row whose item isn't there is left out, and so is a dose's, which
   * [DoseNotifications] plans.
   */
  fun plan(reminders: List<ReminderEntity>, items: Map<Long, ItemEntity>, now: LocalDateTime): List<PhoneNotification> {
    val out = ArrayList<PhoneNotification>()
    val seen = HashSet<Pair<Long, LocalDateTime>>()
    for (row in reminders) {
      val item = items[row.itemId]?.takeIf { !it.done && !it.canceled && !Doses.isDose(it) } ?: continue
      val at = runCatching { StoredForms.readMoment(row.remindAt) }.getOrNull() ?: continue
      val repeat = ReminderPlan.repeatMinutes(item.repeatMinutes)?.takeIf { !row.cameBack }
      for (time in times(at, repeat, now)) {
        if (!seen.add(item.id to time)) continue
        // Numbered by rhythm steps from the row's time, not from now, so a return keeps its number (and id) on every refill.
        val n = if (repeat == null) 0 else (minutesBetween(at, time) / repeat).toInt()
        out += notification(row, item, time, n)
      }
    }
    return out.sortedWith(compareBy<PhoneNotification> { it.at }.thenBy { it.id })
  }

  /** When a row goes off after [now]: its time, then every [repeat] minutes after while it keeps reminding. */
  private fun times(at: LocalDateTime, repeat: Int?, now: LocalDateTime): List<LocalDateTime> {
    if (repeat == null) return if (at.isAfter(now)) listOf(at) else emptyList()
    val passed = minutesBetween(at, now)
    // The first return after now: a row that went off a while ago keeps its rhythm from then.
    var next = if (at.isAfter(now)) at else at.plusMinutes((passed / repeat + 1) * repeat)
    val until = now.plusMinutes(REPEAT_HOURS * 60)
    val out = ArrayList<LocalDateTime>()
    while (out.size < REPEATS_AHEAD && (out.isEmpty() || !next.isAfter(until))) {
      out += next
      next = next.plusMinutes(repeat.toLong())
    }
    return out
  }

  private fun minutesBetween(from: LocalDateTime, to: LocalDateTime): Long = (to.toInstant(TimeZone.UTC) - from.toInstant(TimeZone.UTC)).inWholeMinutes

  private fun notification(row: ReminderEntity, item: ItemEntity, at: LocalDateTime, repeat: Int): PhoneNotification {
    // The card Not now brought back has no Not now, unless the item keeps reminding.
    val notNow = ReminderPlan.offersNotNow(item.repeatMinutes, row.followUp)
    val category =
      when {
        finishes(item) -> if (notNow) PhoneActions.TODO_FINISHES else PhoneActions.TODO_ONCE
        else -> if (notNow) PhoneActions.TODO_PLAIN else PhoneActions.TODO_PLAIN_ONCE
      }
    return PhoneNotification(
      id = id(row.id, repeat),
      at = at,
      title = item.title,
      body = body(item, row.message),
      kind = PhoneKind.Todo,
      subtitle = kind(item)?.name ?: item.kind,
      category = category,
      extras = mapOf(PhoneActions.ITEM to item.id.toString(), PhoneActions.REMINDER to row.id.toString(), PhoneActions.PAGE to PAGE),
    )
  }

  /** The line under the title: the reminder's own message, or when the item is due. */
  fun body(item: ItemEntity, message: String?): String =
    message?.trim()?.takeIf { it.isNotEmpty() && it != item.title } ?: whenLine(item).orEmpty()

  /** When the item is due, as a reminder says it: "Due Fri, Dec 18 at 3:00 PM", or null with no date. */
  fun whenLine(item: ItemEntity): String? {
    val date = runCatching { StoredForms.readDate(item.dueDate) }.getOrNull() ?: return null
    val time = runCatching { StoredForms.readTime(item.dueTime) }.getOrNull()
    return "Due ${TodoWords.day(date)}" + (time?.let { " at ${TodoWords.time(it)}" } ?: "")
  }
}

/** One dose's card, as its notification's id names it: the dose, the day it's for, and when it goes off. */
data class DoseCard(val itemId: Long, val day: LocalDate, val at: LocalDateTime)

/**
 * Doses as notifications set ahead, with Android's Took it, Not now and Skip. On Android an untaken dose moves on to
 * its next day when an alarm wakes the app at midnight. Nothing wakes the iPhone app then, so besides the current
 * day's reminders, each dose's next [DAYS_AHEAD] days are set too, and always the one after its day, however far off:
 * a missed day, or a phone left alone for a few days, never stops the next one. When the dose is taken or moved, the
 * list is set again from its new day. Left alone for longer they would run out, so a day before the last one a note
 * says to open Waypoint ([openNoteAt]).
 *
 * Each id is the dose, the day and the time ([id]), so it's the same on every refill whatever row it came from, and a
 * button's answer is for the day its card was for ([PhoneActions.DAY]).
 */
object DoseNotifications {
  const val DAYS_AHEAD = 7L

  /** How long before the last reminder set ahead the note to open Waypoint comes. */
  const val NOTE_HOURS = 24L

  private const val PREFIX = "dose:"

  fun id(card: DoseCard) = "$PREFIX${card.itemId}@${card.day}/${StoredForms.storeMoment(card.at)}"

  /** The card an id names, or null for another kind of notification. */
  fun cardOf(id: String): DoseCard? {
    if (!id.startsWith(PREFIX)) return null
    val item = id.removePrefix(PREFIX).substringBefore('@').toLongOrNull() ?: return null
    return runCatching { DoseCard(item, LocalDate.parse(id.substringAfter('@').substringBefore('/')), StoredForms.readMoment(id.substringAfter('/'))!!) }.getOrNull()
  }

  /**
   * The notifications for [doses] (open ones, from DoseStore.open) strictly after [now], soonest first: those of their
   * [reminders], then the days after, as if each went by untaken. [asks] are the days still to ask about here that a
   * dose has moved on from (DoseStore.stillToAsk): each keeps the card its day had, with the same id.
   */
  fun plan(doses: List<ItemEntity>, reminders: List<ReminderEntity>, now: LocalDateTime, asks: List<DoseAsk> = emptyList()): List<PhoneNotification> {
    val rows = reminders.groupBy { it.itemId }
    val out = ArrayList<PhoneNotification>()
    asks.forEach { out += notification(it.item, it.day, it.at, null, followUp = false) }
    for (dose in doses) {
      val due = dose.dueOn ?: continue
      for (row in rows[dose.id].orEmpty()) {
        val at = runCatching { StoredForms.readMoment(row.remindAt) }.getOrNull() ?: continue
        out += notification(dose, Doses.cardDay(dose, row) ?: due, at, row.message, row.followUp)
      }
      val recurrence = Recurrence.parse(dose.recurrence) ?: continue
      val from = maxOf(due, now.date)
      val until = from.plusDays(DAYS_AHEAD)
      var last = due
      var next = recurrence.next(dose.usualOn ?: due, last)
      // One that comes less often than the days set ahead still gets its next one, so there's always one to come.
      while (next <= until || last <= from) {
        // What it would get by moving on at the midnight after the day before went by.
        val midnight = LocalDateTime(last.plusDays(1), LocalTime(0, 0))
        ReminderPlan.build(dose.itemKind ?: ItemKind.Task, next, dose.dueAt, dose.remindBefore, null, midnight).forEach {
          out += notification(dose, next, it.at, it.message, followUp = false)
        }
        last = next
        next = recurrence.next(next, next)
      }
    }
    return out.filter { it.at.isAfter(now) }.distinctBy { it.id }.sortedWith(compareBy<PhoneNotification> { it.at }.thenBy { it.id })
  }

  /**
   * When "Open Waypoint to keep reminders coming" is said: [NOTE_HOURS] before the last reminder among [planned] of
   * the dose that runs out first. So it comes while a reminder is still to come, not after they've stopped. Every
   * refill sets the reminders further ahead and this with them, so someone who opens Waypoint, or answers a card, now
   * and then never sees it. A dose with nothing set that far off has nothing to run out of. Null with none that has.
   */
  fun openNoteAt(planned: List<PhoneNotification>, now: LocalDateTime): LocalDateTime? =
    planned
      .mapNotNull { n -> cardOf(n.id)?.let { it.itemId to n.at } }
      .groupBy({ it.first }, { it.second })
      .values
      .map { it.max().plusHours(-NOTE_HOURS) }
      .filter { it.isAfter(now) }
      .minOrNull()

  /** The [delivered] cards that a later card of the same dose replaces, as Android's one card per item does. */
  fun superseded(delivered: Collection<String>): List<String> {
    val cards = delivered.distinct().mapNotNull { id -> cardOf(id)?.let { id to it } }
    val newest = cards.groupBy { it.second.itemId }.mapValues { (_, all) -> all.maxOf { it.second.at } }
    return cards.filter { (_, card) -> card.at < newest.getValue(card.itemId) }.map { it.first }
  }

  private fun notification(dose: ItemEntity, day: LocalDate, at: LocalDateTime, message: String?, followUp: Boolean) =
    PhoneNotification(
      id = id(DoseCard(dose.id, day, at)),
      at = at,
      title = dose.title,
      body = TodoNotifications.body(dose.copy(dueDate = day.toString()), message),
      kind = PhoneKind.Todo,
      subtitle = TodoNotifications.kind(dose)?.name ?: dose.kind,
      category = if (followUp) PhoneActions.DOSE_ONCE else PhoneActions.DOSE,
      extras =
        buildMap {
          put(PhoneActions.ITEM, dose.id.toString())
          put(PhoneActions.DAY, day.toString())
          if (followUp) put(PhoneActions.FOLLOW_UP, "true")
          put(PhoneActions.PAGE, TodoNotifications.PAGE)
        },
      // Grouped with To do's other reminders.
      thread = "todo",
    )
}

/**
 * Calendar events' reminders ([CalendarReminders]) as notifications set ahead, with Android's words: the event's title
 * over what's coming ("Starts at 2:00 PM"), and Got it where Android has it. Each keeps its reminder's key as its id, so
 * it's the same on every refill. A tap opens Week.
 */
object CalendarPhoneNotifications {
  const val PAGE = "Week"

  fun id(reminder: CalendarReminder) = "remind:${reminder.key}"

  /** Those strictly after [now] (in [zone]) and before their event starts, soonest first. */
  fun plan(reminders: List<CalendarReminder>, now: LocalDateTime, zone: TimeZone): List<PhoneNotification> {
    val instant = now.toInstant(zone)
    return reminders
      .filter { it.at > instant && it.at < it.until }
      .distinctBy { it.key }
      .map { r ->
        PhoneNotification(
          id = id(r),
          at = r.at.toLocalDateTime(zone),
          title = r.title,
          body = r.text,
          kind = PhoneKind.Calendar,
          category = if (r.gotIt) PhoneActions.CALENDAR else null,
          extras = mapOf(PhoneActions.PAGE to PAGE),
          exact = r.at,
        )
      }
      .sortedWith(compareBy<PhoneNotification> { it.at }.thenBy { it.id })
  }
}

/**
 * Time to leave as notifications set ahead ([TimeToLeave]), with Android's words: "CS 101 coming up" over "Leave by
 * 8:40 AM. ABC 100" 15 minutes before it's time to leave, then "Time to leave" over "CS 101, ABC 100". Each id is the
 * alert's key, the same on every refill. A work shift never gets one, and a commitment needs minutes to get there.
 * [busy] says whether something else is going on at a time: a heads-up then is left out, as Android holds it back.
 * A tap opens Week.
 */
object LeavePhoneNotifications {
  const val PAGE = "Week"
  private const val PREFIX = "leave:"
  // The ends of LeaveMoment.key, by LeaveStage's names.
  private const val WARNING = "/Warning"
  private const val LEAVE_NOW = "/LeaveNow"

  fun id(moment: LeaveMoment) = "$PREFIX${moment.key}"

  /** One commitment's heads-up and Time to leave share a thread, so they group as Android's share a notification. */
  fun thread(id: String): String = id.substringBeforeLast('/')

  fun isHeadsUp(id: String) = id.startsWith(PREFIX) && id.endsWith(WARNING)

  fun isLeaveNow(id: String) = id.startsWith(PREFIX) && id.endsWith(LEAVE_NOW)

  /** The heads-up that goes with a Time to leave id. */
  fun headsUpFor(leaveNowId: String): String = leaveNowId.removeSuffix(LEAVE_NOW) + WARNING

  private fun leaveNowFor(headsUpId: String): String = headsUpId.removeSuffix(WARNING) + LEAVE_NOW

  /** When the commitment starts, read from the end of the id (a calendar ref can hold '@' and '/'). */
  private fun startOf(id: String): Instant? = runCatching { Instant.parse(id.substringBeforeLast('/').substringAfterLast('@')) }.getOrNull()

  /**
   * Which [delivered] heads-ups to take out of the phone's list at [now], as Android's Time to leave replaces its
   * heads-up: one whose Time to leave is in the list too, whose Time to leave was set for [now] or before ([setAt],
   * what the last refill set and when), or whose commitment has started (read in [zone]).
   */
  fun headsUpsToClear(delivered: Collection<String>, setAt: Map<String, LocalDateTime>, now: LocalDateTime, zone: TimeZone): List<String> {
    val shown = delivered.toSet()
    val instant = now.toInstant(zone)
    return delivered.filter(::isHeadsUp).distinct().filter { id ->
      val leaveNow = leaveNowFor(id)
      leaveNow in shown || setAt[leaveNow]?.let { it <= now } == true || startOf(id)?.let { it <= instant } == true
    }
  }

  /** Those strictly after [now] (in [zone]) whose commitment hasn't started, soonest first. */
  fun plan(commitments: List<Commitment>, now: LocalDateTime, zone: TimeZone, busy: (Instant) -> Boolean = { false }): List<PhoneNotification> {
    val instant = now.toInstant(zone)
    return TimeToLeave.stages(commitments)
      .filter { it.at > instant && it.commitment.start > instant }
      .filterNot { it.stage == LeaveStage.Warning && busy(it.at) }
      .distinctBy { it.key }
      .map { m ->
        PhoneNotification(
          id = id(m),
          at = m.at.toLocalDateTime(zone),
          title = TimeToLeave.title(m),
          body = TimeToLeave.text(m, zone),
          kind = PhoneKind.Leave,
          extras = mapOf(PhoneActions.PAGE to PAGE),
          thread = thread(id(m)),
          exact = m.at,
        )
      }
      .sortedWith(compareBy<PhoneNotification> { it.at }.thenBy { it.id })
  }
}

/**
 * The check-in when a Start session's two minutes are up ("Two minutes are up"), as a notification set ahead. Android
 * wakes for it with an alarm and the PC is running anyway; nothing wakes an iPhone app, so the phone is handed it when
 * Try 2 minutes is pressed. Each session has its own id, since one put aside by starting something else keeps its
 * check-in beside the new one's, as Android's and the PC's do. Pause, End, finishing and picking it up again clear the
 * session's check-in time, so the next list has none and the one waiting is taken away. It has no buttons; a tap opens
 * To do, where the session's card is. The words are the session's own ([SessionMachine.takePrompt]).
 */
object SessionNotifications {
  private const val PREFIX = "session:check-in:"
  const val PAGE = TodoNotifications.PAGE

  fun id(sessionId: Long) = "$PREFIX$sessionId"

  fun isCheckIn(id: String) = id.startsWith(PREFIX)

  /** The check-in of each of [sessions], going or put aside, whose time is strictly after [now]. */
  fun plan(sessions: List<Session>, now: LocalDateTime): List<PhoneNotification> =
    sessions.mapNotNull { session ->
      if (session.status != SessionStatus.Active && session.status != SessionStatus.Paused) return@mapNotNull null
      val at = session.promptAt?.takeIf { it.isAfter(now) } ?: return@mapNotNull null
      // What the session will say when its time comes.
      val prompt = SessionMachine.takePrompt(session, at).second ?: return@mapNotNull null
      PhoneNotification(id(session.id), at, prompt.headline, prompt.text, PhoneKind.Session, extras = mapOf(PhoneActions.PAGE to PAGE))
    }

  /**
   * The check-ins still in the phone's list ([delivered]) that have nothing left to say. One stays while its session is
   * going with no new check-in on its way, or was put aside and the app hasn't said it yet. It goes once that session is
   * over (ended or finished, here or on another device), was put off with Pause, or its card has said it while aside.
   * [sessions] is the one going and every one with a check-in time.
   */
  fun toClear(delivered: Collection<String>, sessions: List<Session>, now: LocalDateTime): List<String> {
    val stillSay =
      sessions
        .filter {
          val at = it.promptAt
          when (it.status) {
            SessionStatus.Active -> at?.isAfter(now) != true
            SessionStatus.Paused -> at != null && !at.isAfter(now)
            else -> false
          }
        }
        .map { id(it.id) }
        .toSet()
    return delivered.filter { isCheckIn(it) && it !in stillSay }.distinct()
  }
}

/** The evening's planned notifications as the phone sets them, with their buttons. */
object EveningPhoneNotifications {
  const val STAGE_PAGE = "Bedtime"
  const val SUMMARY_PAGE = "Home"

  fun of(planned: PlannedNotification): PhoneNotification {
    val stage = planned.kind == NotificationKind.Stage || planned.kind == NotificationKind.Snooze
    val category =
      when {
        !stage -> null
        planned.snoozes -> PhoneActions.BEDTIME_BED
        planned.step != null && planned.task != null -> PhoneActions.bedtimeStep(planned.task)
        planned.saveSpot -> PhoneActions.BEDTIME_SPOT
        else -> PhoneActions.BEDTIME
      }
    val extras = buildMap {
      planned.morning?.let { put(PhoneActions.MORNING, it.toString()) }
      planned.step?.let { put(PhoneActions.STEP, it) }
      put(PhoneActions.PAGE, if (stage) STAGE_PAGE else SUMMARY_PAGE)
    }
    return PhoneNotification(planned.id, planned.at, planned.title, planned.body, PhoneKind.Evening, category = category, extras = extras)
  }
}

/**
 * The whole list to set: To do's, the evening's, the calendar's and Time to leave, soonest first, each counted alike, at most [MAX_PENDING] (the iPhone keeps no more
 * than 64 per app). When that cuts later ones off, the last place goes to a gentle note to open Waypoint, just after
 * the last one kept, so the list is set again before it runs out. Given the time now, the note is always there while
 * doses are set ahead, a day before the first of them would run out ([DoseNotifications.openNoteAt]): it takes one
 * place, so on a full list the reminder furthest off waits, as with any cut. A session's check-in is counted with them: it's
 * minutes away and was just asked for, so on a full list it's the reminder furthest off that waits behind the note,
 * never a sooner one, and it's set again once the check-in is over. The budget's own ([PhoneKind.Money]) never crowd a
 * reminder out: they only take places the rest leave free, soonest first, and one with no place is shown when Waypoint
 * next runs after its time.
 */
object NotificationSchedule {
  const val MAX_PENDING = 64
  const val MORE_ID = "notice:more"
  const val MORE_TITLE = "Waypoint"
  const val MORE_TEXT = "Open Waypoint to keep reminders coming."

  fun merge(
    todo: List<PhoneNotification>,
    evening: List<PhoneNotification>,
    calendar: List<PhoneNotification> = emptyList(),
    leave: List<PhoneNotification> = emptyList(),
    cap: Int = MAX_PENDING,
    money: List<PhoneNotification> = emptyList(),
    session: List<PhoneNotification> = emptyList(),
    now: LocalDateTime? = null,
  ): List<PhoneNotification> {
    val first = mergeReminders(todo + session, evening, calendar, leave, cap, now)
    val order = compareBy<PhoneNotification> { it.at }.thenBy { it.id }
    val fits = money.distinctBy { it.id }.sortedWith(order).take((cap - first.size).coerceAtLeast(0))
    return if (fits.isEmpty()) first else (first + fits).sortedWith(order)
  }

  private fun mergeReminders(
    todo: List<PhoneNotification>,
    evening: List<PhoneNotification>,
    calendar: List<PhoneNotification>,
    leave: List<PhoneNotification>,
    cap: Int,
    now: LocalDateTime?,
  ): List<PhoneNotification> {
    val all = (todo + evening + calendar + leave).distinctBy { it.id }.sortedWith(compareBy<PhoneNotification> { it.at }.thenBy { it.id })
    if (cap <= 0) return emptyList()
    val whole = now?.let { DoseNotifications.openNoteAt(all, it) }
    if (all.size <= cap && whole == null) return all
    // The note keeps its place among the rest by time, after any at the same moment.
    if (all.size < cap && whole != null) return (all + note(whole)).sortedBy { it.at }
    val kept = all.take(cap - 1)
    val firstLeft = all[cap - 1]
    val after = kept.lastOrNull()?.at?.plusMinutes(1)
    val at = if (after == null || after.isAfter(firstLeft.at)) firstLeft.at else after
    // Cut short, the doses run out sooner: the note goes by the ones kept.
    val sooner = now?.let { DoseNotifications.openNoteAt(kept, it) }
    return (kept + note(if (sooner != null && sooner.isBefore(at)) sooner else at)).sortedBy { it.at }
  }

  private fun note(at: LocalDateTime) = PhoneNotification(MORE_ID, at, MORE_TITLE, MORE_TEXT, PhoneKind.Notice)
}

/**
 * What a phone's calendar trigger matches: [at] as a wall time, read in UTC when [utc] (the trigger's zone is set to
 * UTC, so it goes off at one moment) or on the phone's clock when not (floating).
 */
data class PhoneTrigger(val at: LocalDateTime, val utc: Boolean)

/** The wall time a notification is set for on the phone's calendar. */
object PhoneTimes {
  /**
   * The trigger for [notification] on a phone in [zone]: its [PhoneNotification.exact] moment in UTC, so a calendar
   * reminder or Time to leave goes off on time after a change of time zone or in the hour the clocks go back, or else
   * its floating wall time ([firesAt]).
   */
  fun trigger(notification: PhoneNotification, zone: TimeZone): PhoneTrigger =
    notification.exact?.let { PhoneTrigger(it.toLocalDateTime(TimeZone.UTC), utc = true) } ?: PhoneTrigger(firesAt(notification.at, zone), utc = false)

  /**
   * [at] as a wall time that happens in [zone]. One in the hour the clocks skip in spring (2:30 AM when 2:00 jumps to
   * 3:00) would never match the calendar, so it moves on by the gap (3:30 AM); every other time stays as it is.
   */
  fun firesAt(at: LocalDateTime, zone: TimeZone): LocalDateTime = at.toInstant(zone).toLocalDateTime(zone)
}
