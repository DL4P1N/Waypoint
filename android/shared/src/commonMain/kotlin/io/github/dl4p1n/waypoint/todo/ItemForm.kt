package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.CaptureTitle
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.core.plan.ReminderPlan
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.minusMinutes
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.endsAt
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.data.usualOn
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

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

/** The words on the add and edit screen, the same on both phones. */
object EditWords {
  const val ADD_TITLE = "Add to To do"
  const val EDIT_TITLE = "Edit"
  const val ADD = "Add"
  const val SAVE = "Save"
  const val TITLE = "Title"
  const val TYPE = "Type"
  const val DATE = "Date"
  const val TIME = "Time"
  const val STARTS = "Starts"
  const val ENDS = "Ends"
  const val ADD_A_TIME = "Add a time"
  const val ADD_AN_END_TIME = "Add an end time"
  const val NO_DATE = "No date"
  const val TODAY = "Today"
  const val TOMORROW = "Tomorrow"
  const val REPEAT = "Repeat"
  const val EVERY = "Every"
  const val REMIND_ME = "Remind me"
  const val KEEP_REMINDING = "Keep reminding me until done"
  const val STEPS = "Steps"
  const val ADD_A_STEP = "Add a step"

  /** The + on To do, which opens this form for a new item. */
  const val ADD_WITH_DETAILS = "Add with details"

  /** A repeat choice: "None", "Days", "Weeks" or "Months". */
  fun repeatLabel(unit: RecurrenceUnit?) = unit?.let { "${it.name}s" } ?: "None"

  /** What the box for how often says it's for: "How many weeks". */
  fun howMany(unit: RecurrenceUnit) = "How many ${unit.name.lowercase()}s"

  /** The word after the box: "week" for every week, "weeks" for every 2. */
  fun repeatWord(unit: RecurrenceUnit, interval: Int) = unit.name.lowercase() + if (interval > 1) "s" else ""
}

/**
 * The add and edit form's rules, ported from the PC's add form and AddByHand, for both phones. They work on the
 * database's rows ([ItemEntity]); the Android app maps its own Item to one and back.
 */
object ItemForm {
  val kinds = listOf(ItemKind.Task, ItemKind.Deadline, ItemKind.Reminder, ItemKind.Event, ItemKind.Exam)

  val repeats: List<RecurrenceUnit?> = listOf(null, RecurrenceUnit.Day, RecurrenceUnit.Week, RecurrenceUnit.Month)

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
   * [draft] as another [kind]. A task starts with no date, and only a task can go without one, so anything else starts
   * on today. A date picked by hand ([dateChosen]) stays.
   */
  fun withKind(draft: ItemDraft, kind: ItemKind, today: LocalDate, dateChosen: Boolean): ItemDraft {
    val date =
      when {
        kind == ItemKind.Task && !dateChosen -> null
        kind != ItemKind.Task && draft.date == null -> today
        else -> draft.date
      }
    return draft.copy(kind = kind, date = date)
  }

  /**
   * Whether a reminder time that has passed is a problem: for a new item, or when [original]'s date, time or reminder
   * changed, so a reminder that already went off doesn't block a rename.
   */
  fun checksPassed(draft: ItemDraft, original: ItemEntity?): Boolean =
    original == null || draft.date != original.dueOn || draft.time != original.dueAt || draft.remindBeforeMinutes != original.remindBefore

  /** Why the form can't be saved, in the PC's words, or null when it can. [checkPassed] is [checksPassed]'s answer. */
  fun problem(draft: ItemDraft, now: LocalDateTime, checkPassed: Boolean = true): String? {
    if (draft.title.trim().isEmpty()) return "It needs a title."
    // The PC says "A {kind} needs a date."; here "an" goes before event and exam so it reads right.
    if (draft.date == null && draft.kind != ItemKind.Task) return "${if (draft.kind.word[0] in "aeiou") "An" else "A"} ${draft.kind.word} needs a date."
    val end = if (hasEnd(draft.kind)) draft.endTime else null
    if (end != null && draft.time == null) return "An end time needs a start time."
    if (end != null && draft.time != null && end <= draft.time) return "The end has to be after the start."
    val before = draft.remindBeforeMinutes
    if (before != null) {
      val date = draft.date ?: return "A reminder needs a date to count back from."
      val at = ReminderPlan.dueMoment(date, draft.time).minusMinutes(before.toLong())
      if (checkPassed && !at.isAfter(now)) return "That reminder time has already passed."
    }
    return null
  }

  /** The item a valid draft makes, from the one it edits ([base]) or [blank]. A repeat with no date starts today, as on the PC. */
  fun toItem(draft: ItemDraft, base: ItemEntity, today: LocalDate): ItemEntity {
    val (title, body) = CaptureTitle.shorten(draft.title)
    val date = draft.date ?: if (draft.repeatUnit != null) today else null
    val recurrence = if (draft.repeatUnit != null && date != null) repeatOf(draft.repeatUnit, draft.repeatInterval, date, base) else null
    return base.copy(
      kind = draft.kind.name,
      title = title,
      body = body,
      dueDate = StoredForms.storeDate(date),
      dueTime = StoredForms.storeTime(draft.time),
      endTime = if (hasEnd(draft.kind)) StoredForms.storeTime(draft.endTime) else null,
      recurrence = recurrence?.format(),
      remindBefore = if (date != null) draft.remindBeforeMinutes else null,
      repeatMinutes = if (draft.keepReminding) base.repeatMinutes ?: ReminderPlan.KEEP_REMINDING_MINUTES else null,
      usualDate = if (recurrence != null && date == base.dueOn) base.usualDate else null,
    )
  }

  /**
   * The row the Edit form's Save writes: [stored], the item as it is now, with only what the user changed in the form
   * since it opened on [opened]. A field left as it was keeps whatever happened meanwhile, such as a dose taken from its
   * notification or a task finished on the PC: done, when it was done, canceled, and the date with its usual date stay
   * as stored unless the date was edited. Fields that only make sense together move together: the start and end
   * times, the repeat and how often, and a new kind with the date it was given. [today] is for a repeat with no date.
   */
  fun applyEdit(draft: ItemDraft, opened: ItemEntity, stored: ItemEntity, today: LocalDate): ItemEntity {
    val was = draftOf(opened)
    val now = draftOf(stored)
    val kindEdited = draft.kind != was.kind
    val timesEdited = draft.time != was.time || draft.endTime != was.endTime
    val repeatEdited = draft.repeatUnit != was.repeatUnit || draft.repeatInterval != was.repeatInterval
    // A kind that needs a date brings the one the form gave it, if the item has none now.
    val dateEdited = draft.date != was.date || (kindEdited && now.date == null && draft.date != null)
    val merged =
      now.copy(
        kind = if (kindEdited) draft.kind else now.kind,
        title = if (draft.title != was.title) draft.title else now.title,
        date = if (dateEdited) draft.date else now.date,
        time = if (timesEdited) draft.time else now.time,
        endTime = if (timesEdited) draft.endTime else now.endTime,
        repeatUnit = if (repeatEdited) draft.repeatUnit else now.repeatUnit,
        repeatInterval = if (repeatEdited) draft.repeatInterval else now.repeatInterval,
        remindBeforeMinutes = if (draft.remindBeforeMinutes != was.remindBeforeMinutes) draft.remindBeforeMinutes else now.remindBeforeMinutes,
        keepReminding = if (draft.keepReminding != was.keepReminding) draft.keepReminding else now.keepReminding,
      )
    val item = toItem(merged, stored, today)
    // What wasn't touched stays exactly as stored, a kind this phone doesn't know and a long capture's body included.
    return item.copy(
      kind = if (kindEdited) item.kind else stored.kind,
      title = if (draft.title != was.title) item.title else stored.title,
      body = if (draft.title != was.title) item.body else stored.body,
      endTime = if (kindEdited || timesEdited) item.endTime else stored.endTime,
    )
  }

  /** What a new item starts from. */
  fun blank(): ItemEntity = ItemEntity(kind = ItemKind.Task.name, title = "")

  /**
   * The repeat a saved draft gets. Its date left as it was, a monthly repeat keeps the day it means: the 31st that
   * fell on Feb 28, or rent on the 1st moved once to the 3rd, so fixing a typo doesn't move it. Only a new date is the
   * repeat's new day.
   */
  private fun repeatOf(unit: RecurrenceUnit, interval: Int, date: LocalDate, base: ItemEntity): Recurrence {
    val old = Recurrence.parse(base.recurrence)
    if (date != base.dueOn) return Recurrence.startingOn(unit, interval, date)
    if (old != null && old.unit == unit && old.interval == interval.coerceAtLeast(1)) return old
    val repeat = Recurrence.startingOn(unit, interval, base.usualOn ?: date)
    return if (unit == RecurrenceUnit.Month && old?.dayOfMonth != null) repeat.copy(dayOfMonth = old.dayOfMonth) else repeat
  }

  /** The draft an item shows when it's opened. */
  fun draftOf(item: ItemEntity): ItemDraft {
    val repeat = Recurrence.parse(item.recurrence)
    return ItemDraft(
      kind = item.itemKind ?: ItemKind.Task,
      title = item.body ?: item.title,
      date = item.dueOn,
      time = item.dueAt,
      endTime = item.endsAt,
      repeatUnit = repeat?.unit,
      repeatInterval = repeat?.interval ?: 1,
      remindBeforeMinutes = item.remindBefore,
      keepReminding = item.repeatMinutes != null,
    )
  }
}
