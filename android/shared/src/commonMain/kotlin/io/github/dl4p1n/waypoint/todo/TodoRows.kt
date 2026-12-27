package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.doneMoment
import io.github.dl4p1n.waypoint.data.endsAt
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.waiting.Waiting
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus

/** A day's heading on To do and the rows under it: first what happens at a time (Scheduled), then what's to do. */
data class TodoGroup(val label: String, val scheduled: List<ItemEntity>, val todo: List<ItemEntity>) {
  val rows: List<ItemEntity> get() = scheduled + todo

  /** "Scheduled" shows over the day's scheduled rows whenever there are any. */
  val showsScheduledHeading: Boolean get() = scheduled.isNotEmpty()

  /** "To do" only earns its place when there's a schedule to tell it apart from. */
  val showsTodoHeading: Boolean get() = scheduled.isNotEmpty() && todo.isNotEmpty()
}

/** What a row's 3 dp mark means. The screen picks the colour. */
enum class TodoMark {
  /** A task, deadline or exam due today. */
  Urgent,

  /** An exam one to three days away. */
  Soon,

  /** Any other deadline or exam. */
  School,

  /** Personal or plain, and anything done. */
  Personal,

  /** Anything open past its date. */
  Overdue;

  /** Whether a row shows its mark, a bar and a SemiBold title, as on the PC: due today, overdue, or an exam soon. */
  val standsOut: Boolean get() = this == Urgent || this == Overdue || this == Soon
}

/**
 * How To do orders, groups and describes its rows, read straight from the database's rows with kotlinx-datetime, so
 * the iPhone (and later screens on either phone) can use it. It follows the Android app's ItemGroups and ItemMarks,
 * which are on java.time, rule for rule; the shared tests (TodoRowsTest) pin the same answers. Steps (rows with a
 * parent) aren't rows of their own: they show under their parent ([shownSteps]).
 */
object TodoRows {
  /** Sorts timeless rows after every time of day. */
  private val LAST_MOMENT = LocalTime(23, 59, 59, 999_999_999)

  /** An exam this many days away or fewer is marked Soon. */
  private const val EXAM_SOON_DAYS = 3

  /** "No date", "Overdue", "Today", "Tomorrow", a weekday name for 2 to 6 days ahead, then "Sun, Nov 8". */
  fun dayLabel(date: LocalDate?, today: LocalDate): String {
    if (date == null) return "No date"
    val days = today.daysUntil(date)
    return when {
      days < 0 -> "Overdue"
      days == 0 -> "Today"
      days == 1 -> "Tomorrow"
      days < 7 -> TodoWords.weekday(date)
      else -> TodoWords.day(date)
    }
  }

  /** Dated before undated, then by date, open before done, then by time with timeless ones last, then by id. */
  val order: Comparator<ItemEntity> =
    compareBy<ItemEntity> { it.dueOn == null }
      .thenBy { it.dueOn }
      .thenBy { it.done }
      .thenBy { it.dueAt ?: LAST_MOMENT }
      .thenBy { it.dueAt == null }
      .thenBy { it.id }

  /** Scheduled rows: open before done, then by when they happen. */
  private val scheduledOrder: Comparator<ItemEntity> =
    compareBy<ItemEntity> { it.done }
      .thenBy { it.dueOn == null }
      .thenBy { it.dueOn }
      .thenBy { it.dueAt ?: LAST_MOMENT }
      .thenBy { it.dueAt == null }
      .thenBy { it.id }

  /**
   * Whether a done item still shows, crossed out: while its date is today or later, or it was done since yesterday
   * began. Deleted ones never show.
   */
  fun showsWhenDone(item: ItemEntity, today: LocalDate): Boolean {
    if (item.canceled || !item.done) return false
    val since = LocalDateTime(today.minus(1, DateTimeUnit.DAY), LocalTime(0, 0))
    val due = item.dueOn
    val doneAt = item.doneMoment
    return (due != null && due >= today) || (doneAt != null && doneAt >= since)
  }

  /**
   * What To do lists: open items and the done ones that still show, with done ones left out when hidden. Kinds this
   * phone doesn't know (the PC's Note and Expense), Shopping (the Lists page's) and steps aren't rows here.
   */
  fun visible(items: List<ItemEntity>, today: LocalDate, hideDone: Boolean): List<ItemEntity> =
    items.filter {
      val kind = it.itemKind
      kind != null && kind != ItemKind.Shopping && it.parentItemId == null && !it.canceled &&
        (!it.done || (!hideDone && showsWhenDone(it, today)))
    }

  /** A row's steps that can show: open ones, and done ones while they'd still show as rows, in the order they were added. */
  fun visibleSteps(steps: List<ItemEntity>, today: LocalDate, hideDone: Boolean): List<ItemEntity> =
    steps.filter { !it.canceled && (!it.done || (!hideDone && showsWhenDone(it, today))) }.sortedBy { it.id }

  /** Only the next open step shows, so a big item stays one small thing. Done ones stay, to be unchecked. */
  fun shownSteps(steps: List<ItemEntity>): List<ItemEntity> = steps.filter { it.done } + steps.filter { !it.done }.take(1)

  /** "2 more after this", under the next step, or null when it's the last one. */
  fun moreSteps(steps: List<ItemEntity>): String? = (steps.count { !it.done } - 1).takeIf { it > 0 }?.let { "$it more after this" }

  /** How many done rows Hide done would hide. */
  fun doneCount(items: List<ItemEntity>, today: LocalDate): Int = items.count { it.parentItemId == null && showsWhenDone(it, today) }

  /** "Hide 2 done", or "Hide done" when there are none. */
  fun hideDoneLabel(count: Int): String = if (count > 0) "Hide $count done" else "Hide done"

  /** A reminder, an exam or an event happens at a time rather than being due, so it goes under "Scheduled". */
  fun isScheduled(item: ItemEntity): Boolean =
    item.itemKind == ItemKind.Reminder || item.itemKind == ItemKind.Exam || item.itemKind == ItemKind.Event

  /** Groups [items] by day, in [order], scheduled ones first in each day. */
  fun byDay(items: List<ItemEntity>, today: LocalDate): List<TodoGroup> =
    items
      .sortedWith(order)
      .groupBy { dayLabel(it.dueOn, today) }
      .map { (label, rows) -> TodoGroup(label, rows.filter(::isScheduled).sortedWith(scheduledOrder), rows.filterNot(::isScheduled)) }

  /**
   * The line under a row's title: the kind for anything but a task or deadline, then its time (with when it ends),
   * then how often it comes back. "Event  ·  2:00 PM to 3:00 PM".
   */
  fun rowDetail(item: ItemEntity): String {
    val kind = item.itemKind
    return listOfNotNull(
        kind?.name?.takeIf { kind != ItemKind.Task && kind != ItemKind.Deadline },
        item.dueAt?.let { start -> item.endsAt?.let { "${TodoWords.time(start)} to ${TodoWords.time(it)}" } ?: TodoWords.time(start) },
        TodoWords.repeatLabel(item.recurrence),
      )
      .joinToString("  ·  ")
  }

  /**
   * The line under a row's title on the iPhone, whose time is at the row's end: its kind (but a task's or deadline's),
   * or a calendar [event]'s own type name, when it ends, and how often it comes back. [withCourse] adds the event's
   * course, as Home has it. "Appointment  ·  until 3:00 PM".
   */
  fun underTitle(item: ItemEntity, event: CalendarTodoRow? = null, withCourse: Boolean = false): String {
    val kind = item.itemKind
    return listOfNotNull(
        event?.typeName ?: kind?.name?.takeIf { kind != ItemKind.Task && kind != ItemKind.Deadline },
        item.endsAt?.takeIf { item.dueAt != null }?.let { "until ${TodoWords.time(it)}" },
        TodoWords.repeatLabel(item.recurrence),
        event?.course?.takeIf { withCourse },
      )
      .joinToString("  ·  ")
  }

  /** The row's mark: past its date, due today, an exam soon, schoolwork, or plain. */
  fun mark(item: ItemEntity, today: LocalDate): TodoMark {
    if (item.done) return TodoMark.Personal
    val kind = item.itemKind
    val due = item.dueOn
    if (due != null && due < today && kind != ItemKind.Shopping) return TodoMark.Overdue
    if (due == today && item.recurrence.isNullOrBlank() && kind in setOf(ItemKind.Deadline, ItemKind.Exam, ItemKind.Task)) {
      return TodoMark.Urgent
    }
    if (kind == ItemKind.Exam && due != null && due > today && today.daysUntil(due) <= EXAM_SOON_DAYS) return TodoMark.Soon
    return if (kind == ItemKind.Deadline || kind == ItemKind.Exam) TodoMark.School else TodoMark.Personal
  }

  /**
   * To do's default view, as on Android: a row waiting on someone stays out until its follow-up day comes (or they
   * wrote back), so it doesn't sit in the list in the meantime. Waiting on still lists every wait. A day left with no
   * rows goes too.
   */
  fun withoutQuietWaits(groups: List<TodoGroup>, waits: Map<Long, Waiting>, today: LocalDate): List<TodoGroup> {
    if (waits.isEmpty()) return groups
    fun shows(item: ItemEntity) = waits[item.id]?.isDue(today) ?: true
    return groups.map { it.copy(scheduled = it.scheduled.filter(::shows), todo = it.todo.filter(::shows)) }.filter { it.rows.isNotEmpty() }
  }

  /**
   * What a row's bar means, said instead of shown: "Overdue", "Due today" or "Exam in the next 3 days" (the Android
   * app's ItemMarks words). Null for a mark with no bar.
   */
  fun markMeaning(mark: TodoMark): String? =
    when (mark) {
      TodoMark.Overdue -> "Overdue"
      TodoMark.Urgent -> "Due today"
      TodoMark.Soon -> "Exam in the next 3 days"
      else -> null
    }

  /**
   * What VoiceOver says for a row, as one: its [title], its [detail] line (its dots read as commas), [whenText], and
   * what its bar means ([mark], when it has one). "Essay, Deadline, Mon, Dec 7, Overdue".
   */
  fun spokenName(title: String, detail: String?, whenText: String?, mark: TodoMark?): String =
    listOfNotNull(
        title,
        detail?.replace("  ·  ", ", ")?.ifBlank { null },
        whenText?.ifBlank { null },
        mark?.let(::markMeaning),
      )
      .joinToString(", ")
}
