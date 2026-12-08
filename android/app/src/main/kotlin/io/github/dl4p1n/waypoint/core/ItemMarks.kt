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
}

/**
 * Picks the mark beside a row, ported from the PC's ItemMarks. The row's words already say the same thing, and
 * anything past its date keeps its plain mark, because a list of red late items is only guilt. A done row's mark is
 * the finished colour, which the screen gives it.
 */
object ItemMarks {
  private const val EXAM_SOON_DAYS = 3L

  fun of(item: Item, today: LocalDate): ItemMark {
    if (item.done) return ItemMark.Personal
    val due = item.dueDate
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

  /** What a mark means, for TalkBack and a long press. Plain rows have no mark to explain. */
  fun describe(mark: ItemMark): String? =
    when (mark) {
      ItemMark.Urgent -> "Due today"
      ItemMark.Soon -> "Exam in the next 3 days"
      ItemMark.School -> "Schoolwork"
      ItemMark.Money -> "Shopping or money"
      ItemMark.Personal -> null
    }
}
