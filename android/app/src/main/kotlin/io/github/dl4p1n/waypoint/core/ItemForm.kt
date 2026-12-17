package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** A "Remind me" choice, in minutes before the item is due, or null for None. */
data class RemindChoice(val label: String, val minutesBefore: Int?)

/** What the add and edit screen fills in. */
data class ItemDraft(
  val kind: ItemKind,
  val title: String,
  val date: LocalDate?,
  val time: LocalTime? = null,
  val endTime: LocalTime? = null,
  val repeatUnit: RecurrenceUnit? = null,
  val repeatInterval: Int = 1,
  val remindBeforeMinutes: Int? = null,
  val keepReminding: Boolean = false,
)

/** The form's rules and words, ported from the PC's add form and AddByHand. */
object ItemForm {
  val kinds = listOf(ItemKind.Task, ItemKind.Deadline, ItemKind.Reminder, ItemKind.Event, ItemKind.Exam)

  /** A task or deadline is due rather than starting, so it gets "When it's due" in place of "When it starts". */
  fun remindChoices(kind: ItemKind): List<RemindChoice> =
    listOf(
      RemindChoice("None", null),
      RemindChoice(if (kind == ItemKind.Task || kind == ItemKind.Deadline) "When it's due" else "When it starts", 0),
      RemindChoice("15 minutes before", 15),
      RemindChoice("1 hour before", 60),
      RemindChoice("The day before", 24 * 60),
    )

  /** Only an event has an end. */
  fun hasEnd(kind: ItemKind) = kind == ItemKind.Event

  /**
   * Why the form can't be saved, in the PC's words, or null when it can. [checkPassed] is false when editing an item
   * whose date, time and reminder weren't touched, so a reminder that already went off doesn't block a rename.
   */
  fun problem(draft: ItemDraft, now: LocalDateTime, checkPassed: Boolean = true): String? {
    if (draft.title.trim().isEmpty()) return "It needs a title."
    // The PC says "A {kind} needs a date."; here "an" goes before event and exam so it reads right.
    if (draft.date == null && draft.kind != ItemKind.Task) return "${if (draft.kind.word[0] in "aeiou") "An" else "A"} ${draft.kind.word} needs a date."
    val end = if (hasEnd(draft.kind)) draft.endTime else null
    if (end != null && draft.time == null) return "An end time needs a start time."
    if (end != null && draft.time != null && !end.isAfter(draft.time)) return "The end has to be after the start."
    val before = draft.remindBeforeMinutes
    if (before != null) {
      val date = draft.date ?: return "A reminder needs a date to count back from."
      val at = ItemGroups.dueMoment(date, draft.time).minusMinutes(before.toLong())
      if (checkPassed && !at.isAfter(now)) return "That reminder time has already passed."
    }
    return null
  }

  /** The item a valid draft makes. A repeat with no date starts today, as on the PC. */
  fun toItem(draft: ItemDraft, base: Item, today: LocalDate): Item {
    val (title, body) = CaptureTitle.shorten(draft.title)
    val date = draft.date ?: if (draft.repeatUnit != null) today else null
    val recurrence = if (draft.repeatUnit != null && date != null) repeatOf(draft.repeatUnit, draft.repeatInterval, date, base) else null
    return base.copy(
      kind = draft.kind,
      title = title,
      body = body,
      dueDate = date,
      dueTime = draft.time,
      endTime = if (hasEnd(draft.kind)) draft.endTime else null,
      recurrence = recurrence,
      remindBeforeMinutes = if (date != null) draft.remindBeforeMinutes else null,
      repeatMinutes = if (draft.keepReminding) base.repeatMinutes ?: ReminderPlan.KEEP_REMINDING_MINUTES else null,
      usualDate = if (recurrence != null && date == base.dueDate) base.usualDate else null,
    )
  }

  /**
   * The repeat a saved draft gets. Its date left as it was, a monthly repeat keeps the day it means: the 31st that
   * fell on Feb 28, or rent on the 1st moved once to the 3rd, so fixing a typo doesn't move it. Only a new date is the
   * repeat's new day.
   */
  private fun repeatOf(unit: RecurrenceUnit, interval: Int, date: LocalDate, base: Item): Recurrence {
    val old = base.recurrence
    if (date != base.dueDate) return Recurrence.startingOn(unit, interval, date)
    if (old != null && old.unit == unit && old.interval == interval.coerceAtLeast(1)) return old
    val repeat = Recurrence.startingOn(unit, interval, base.usualDate ?: date)
    return if (unit == RecurrenceUnit.Month && old?.dayOfMonth != null) repeat.copy(dayOfMonth = old.dayOfMonth) else repeat
  }

  /** The draft an item shows when it's opened. */
  fun draftOf(item: Item): ItemDraft =
    ItemDraft(
      kind = item.kind,
      title = item.body ?: item.title,
      date = item.dueDate,
      time = item.dueTime,
      endTime = item.endTime,
      repeatUnit = item.recurrence?.unit,
      repeatInterval = item.recurrence?.interval ?: 1,
      remindBeforeMinutes = item.remindBeforeMinutes,
      keepReminding = item.repeatMinutes != null,
    )
}
