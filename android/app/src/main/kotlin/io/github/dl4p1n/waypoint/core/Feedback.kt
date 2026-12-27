package io.github.dl4p1n.waypoint.core

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One "This didn't help": which card or menu it was on, the item's title if there was one, when, and an optional note. */
data class FeedbackEntry(val id: Long, val at: LocalDateTime, val feature: String, val itemTitle: String?, val note: String?)

/**
 * "This didn't help" keeps only the click and an optional one-line note, for the user to read later on Settings,
 * ported from the PC's Feedback. Nothing is asked afterwards, nothing is counted, and nothing else about using the app
 * is kept.
 */
object Feedback {
  const val REMINDER = "reminder"
  const val SUGGESTION = "suggestion"
  const val SESSION = "session"
  const val ROW = "row"
  const val AFTER_THIS = "after-this"
  const val LATE_NIGHT = "late-night"

  /** A note is one short line. */
  const val MAX_NOTE = 200

  const val DIDNT_HELP = "This didn't help"

  /** The row menu's words, which open a line to add a note. */
  const val MENU_LABEL = io.github.dl4p1n.waypoint.todo.RowActions.DIDNT_HELP
  const val ASK = "Noted. Anything to add? You can leave this blank."
  const val ADD = "Add"
  const val NO_NOTE = "No note"
  const val THANKS = "Thanks. It's on Settings, under Feedback."
  const val NOTE_HINT = "What would have helped"

  /** Settings, Feedback. */
  const val TITLE = "Feedback"
  const val ABOUT = "Each time you chose This didn't help, newest first, with the line you added if there was one. Nothing else about how you use Waypoint is kept."
  const val NOTHING_YET = "Nothing yet."
  const val CLEAR_ALL = "Clear all"

  /** The PC also writes them to Feedback.txt with Export notes, which the phone doesn't have. */
  const val ALSO_IN_BACKUPS = "They're also in backups."

  fun askFor(about: String?): String = if (!about.isNullOrEmpty()) "Noted for $about. Anything to add? You can leave this blank." else ASK

  fun cleared(count: Int): String = if (count == 1) "Cleared 1 entry." else "Cleared $count entries."

  /** The words Settings uses for where it was. */
  fun label(feature: String): String =
    when (feature) {
      REMINDER -> "Reminder card"
      SUGGESTION -> "Suggestion on To do"
      SESSION -> "Session card"
      ROW -> "To do row menu"
      AFTER_THIS -> "Earlier you meant to"
      LATE_NIGHT -> "Late-night check-in"
      else -> feature
    }

  /** One line, trimmed and cut to [MAX_NOTE]. Blank is no note. */
  fun cleanNote(note: String?): String? {
    val line = (note ?: "").split('\r', '\n', '\t').filter { it.isNotEmpty() }.joinToString(" ").trim()
    return when {
      line.isEmpty() -> null
      line.length <= MAX_NOTE -> line
      else -> line.substring(0, MAX_NOTE).trimEnd()
    }
  }

  private val stamp = DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)

  /** One entry as it reads on Settings: "Nov 11, 3:05 PM  ·  Reminder card  ·  Call the bank: too early". */
  fun describe(entry: FeedbackEntry): String {
    val parts = listOfNotNull(stamp.format(entry.at), label(entry.feature), entry.itemTitle?.takeIf { it.isNotEmpty() })
    val line = parts.joinToString("  ·  ")
    return entry.note?.let { "$line: $it" } ?: line
  }
}
