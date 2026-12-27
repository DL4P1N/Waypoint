package io.github.dl4p1n.waypoint.core.capture

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/** What quick capture says, matching the PC's To do page, for both phones (the Android app's Messages uses these). */
object CaptureWords {
  const val TIME_HINT = "Try a time like 3pm or 15:30."
  const val DATE_HINT = "Try a day like today, tomorrow, friday, 11/14, or 2026-11-14."

  /** A repeat holds one day of the week, so "every monday and wednesday" is two captures. */
  const val REPEAT_DAYS_HINT = "A repeat can be on one day of the week. Add one for each day, like gym every monday."

  /** For a repeat no item can hold, such as "the first monday of each month" or "every year". */
  const val REPEAT_HINT = "Try a repeat like every friday, every other week, or the 1st of each month."

  /** For an hour that could be either half of the day, such as "tonight at 4". */
  const val HALF_HINT = "Say am or pm, like 7am or 7pm."

  /** For "move dentist from 2 to 3pm", which changes something already there rather than adding to it. */
  const val MOVE_HINT = "To change a day or time, open the item and set it there."

  /** Said when a line kept as one item may hold more than one thing, each with its own day or time. */
  const val MAYBE_SEVERAL = "This may be more than one thing. It has the first one's day and time."

  /**
   * What quick capture says it made: "Added Call the bank to To do, with no date", "..., for Fri, Nov 14 at 3:00 PM",
   * "..., due Fri, Nov 14" for a deadline, and "..., every week, for Mon, Nov 16 at 9:00 AM" for one that repeats.
   */
  fun added(kind: ItemKind, title: String, date: LocalDate?, time: LocalTime?, recurrence: Recurrence?): String {
    val day = date?.let(TodoWords::day)
    val at = time?.let(TodoWords::time)
    val repeats = recurrence?.let { "${it.label.lowercase()}, " } ?: ""
    val verb = if (kind == ItemKind.Deadline) "due" else "for"
    val whenText =
      when {
        day == null && at == null -> recurrence?.label?.lowercase() ?: "with no date"
        day == null -> "${repeats}at $at"
        at == null -> "$repeats$verb $day"
        else -> "$repeats$verb $day at $at"
      }
    return "Added $title to To do, $whenText"
  }
}
