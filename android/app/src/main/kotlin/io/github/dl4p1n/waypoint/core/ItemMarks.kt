package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** The small colour mark beside a row, by what it means. The screen picks the colour from the theme. */
enum class ItemMark {
  Urgent,
  Soon,
  School,
  Money,
  Personal,

  /** Anything open past its date. */
  Overdue,
}

/**
 * Picks the mark beside a row, ported from the PC's ItemMarks. Only three things are marked, each with a 3 dp bar and
 * a SemiBold title (see [standsOut]): work due today and anything open past its date get a red bar, and an exam in the
 * next few days a white one. Every other row is plain. The category is still worked out, for the week's blocks. A
 * done row is plain.
 */
object ItemMarks {
  private const val EXAM_SOON_DAYS = 3L

  fun of(item: Item, today: LocalDate): ItemMark {
    if (item.done) return ItemMark.Personal
    val due = item.dueDate
    if (due != null && due.isBefore(today) && item.kind != ItemKind.Shopping) return ItemMark.Overdue
    if (due == today && item.recurrence == null && item.kind in setOf(ItemKind.Deadline, ItemKind.Exam, ItemKind.Task)) {
      return ItemMark.Urgent
    }
    if (item.kind == ItemKind.Exam && due != null && due.isAfter(today) && ChronoUnit.DAYS.between(today, due) <= EXAM_SOON_DAYS) {
      return ItemMark.Soon
    }
    // The PC also marks shopping and purchases as Money. The phone has neither kind on To do yet.
    return when (item.kind) {
      ItemKind.Deadline, ItemKind.Exam -> ItemMark.School
      else -> ItemMark.Personal
    }
  }

  /** Whether a row shows its mark: a bar beside it and a SemiBold title. Every other row is plain. */
  fun standsOut(mark: ItemMark): Boolean = mark == ItemMark.Urgent || mark == ItemMark.Overdue || mark == ItemMark.Soon

  /** What a mark means, for TalkBack and a long press. Plain rows have no mark to explain. */
  fun describe(mark: ItemMark): String? =
    when (mark) {
      ItemMark.Urgent -> "Due today"
      ItemMark.Overdue -> "Past its date"
      ItemMark.Soon -> "Exam in the next 3 days"
      ItemMark.School -> "Schoolwork"
      ItemMark.Money -> "Shopping or money"
      ItemMark.Personal -> null
    }
}
