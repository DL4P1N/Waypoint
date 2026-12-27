package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.core.capture.CaptureWords
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalTime

/** The words the app says, matching the PC's To do page and reminder cards so both always read the same. */
object Messages {
  const val NOTHING_YET = "Nothing here yet."
  const val TIME_HINT = CaptureWords.TIME_HINT
  const val DATE_HINT = CaptureWords.DATE_HINT
  const val NOT_NOW = "Not now"
  const val DONE = "Done"
  const val DONE_THIS_TIME = "Done for this time. It comes back on its next date."

  /** What the bar says when a box is checked, with Undo beside it. */
  fun markedDone(title: String) = "Marked $title done"

  fun deleted(title: String) = "Deleted $title"

  fun reopened(title: String) = "$title is back on the list"

  fun noMoreReminders(title: String) = "No more reminders for $title"

  fun renamed(title: String) = "Renamed to $title"

  fun copied(title: String) = "Copied $title"

  /** After the edit screen saves an item. */
  fun saved(title: String) = "Saved $title"

  /** "Moved Pay rent to Fri, Nov 14", with the time when it has one. */
  fun moved(title: String, date: LocalDate, time: LocalTime?) =
    io.github.dl4p1n.waypoint.todo.TodoWords.moved(title, date.toKotlinLocalDate(), time?.toKotlinLocalTime())

  /** A notification's Done. */
  fun doneReply(item: Item) = if (item.recurrence != null) DONE_THIS_TIME else "Done: ${item.title}"

  fun backIn(minutes: Int, title: String) = "Back in $minutes minutes: $title"

  /**
   * What quick capture says it made: "Added Call the bank to To do, with no date", "..., for Fri, Nov 14 at 3:00 PM",
   * "..., due Fri, Nov 14" for a deadline, and "..., every week, for Mon, Nov 16 at 9:00 AM" for one that repeats.
   */
  fun added(kind: ItemKind, title: String, date: LocalDate?, time: LocalTime?, recurrence: Recurrence?): String =
    CaptureWords.added(kind, title, date?.toKotlinLocalDate(), time?.toKotlinLocalTime(), recurrence)
}

/** What a reminder's notification shows. */
data class ReminderCard(val title: String, val detail: String, val hasDone: Boolean, val notNowMinutes: Int)

object ReminderCards {
  /**
   * The title is the reminder's own message or the item's title. The line under it says when ("Today 3:00 PM") and
   * how often it comes back, and names the item first when the title shows a message instead.
   */
  fun of(item: Item, reminder: StoredReminder?, today: LocalDate): ReminderCard = of(item, reminder?.message, today)

  /** The same, for a reminder's own message, or null to say the item's title. */
  fun of(item: Item, message: String?, today: LocalDate): ReminderCard {
    val day = item.dueDate?.let { ItemGroups.dayLabel(it, today) }
    val time = item.dueTime?.let(Formats::time)
    val whenText = listOfNotNull(day, time).joinToString(" ")
    val detail =
      listOfNotNull(
        message?.let { item.title },
        whenText.ifEmpty { null },
        item.recurrence?.label,
      ).joinToString("  ·  ")
    return ReminderCard(message ?: item.title, detail, ItemRules.cardHasDone(item), ReminderPlan.notNowMinutes(item))
  }
}
