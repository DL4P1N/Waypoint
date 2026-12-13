package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * The kinds of item. Shopping items are the Lists page's Shopping list, never rows on To do, as on the PC. The PC
 * also has Note and Expense, which aren't part of the phone app.
 */
enum class ItemKind {
  Task,
  Deadline,
  Reminder,
  Event,
  Exam,
  Shopping;

  /** "task", as a sentence says it: "A task needs a date." */
  val word: String get() = name.lowercase()
}

/**
 * One thing on To do. Body is the whole text of a long capture whose title was cut. UsualDate is the date a
 * repeating item was moved from, so its next date still counts from where it would have been. RemindBefore is the
 * "Remind me" choice, kept so a repeating item gets it again on each new date. FilterId is the user's own To do filter
 * it's filed under, or null for Personal. Dose marks a repeating reminder for taking medicine, answered with Took it.
 */
data class Item(
  val id: Long,
  val kind: ItemKind,
  val title: String,
  val dueDate: LocalDate? = null,
  val dueTime: LocalTime? = null,
  val endTime: LocalTime? = null,
  val done: Boolean = false,
  val doneAt: LocalDateTime? = null,
  val repeatMinutes: Int? = null,
  val recurrence: Recurrence? = null,
  val canceled: Boolean = false,
  val body: String? = null,
  val editedAt: LocalDateTime? = null,
  val usualDate: LocalDate? = null,
  val parentItemId: Long? = null,
  val remindBeforeMinutes: Int? = null,
  val filterId: Long? = null,
  val dose: Boolean = false,
  /** A calendar event's own type name ("Appointment", "Work shift"), which its row shows in place of the kind. */
  val typeName: String? = null,
  /** A calendar event's calendar, for its calendar's filter. Null for a typed item. */
  val calendarId: Long? = null,
  /** A calendar event's course group ("CS 220" from "Paper 2 [CS 220]"), for its group's filter. */
  val course: String? = null,
) {
  /** Anything that comes back: on a schedule, or until it's done. */
  val repeats: Boolean get() = recurrence != null || repeatMinutes != null
}

/** A reminder to be made: when it fires, and what it says, or null to say the item's title. */
data class PlannedReminder(val at: LocalDateTime, val message: String? = null)

/**
 * A stored reminder. A follow-up is one that Not now or 10 more minutes brought back, so firing it never moves the
 * item on. CameBack marks a card that was swiped away and comes back once; DueOn is the date that card was for.
 */
data class StoredReminder(
  val id: Long,
  val itemId: Long,
  val at: LocalDateTime,
  val message: String? = null,
  val followUp: Boolean = false,
  val cameBack: Boolean = false,
  val dueOn: java.time.LocalDate? = null,
)
