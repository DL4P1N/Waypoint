package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.todo.TodoWords
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The words on the To do page itself, as the PC's To do page says them. */
object TodoPageWords {
  /** The page's title, as on the PC. With a filter picked, the filter's name. */
  const val PAGE_TITLE = "To do"

  /** The Up next widget's title. */
  const val UP_NEXT = "Up next"
  const val SCHEDULED = "Scheduled"
  const val TO_DO = "To do"

  /** The PC's empty line, pointing at the phone's own box and +. */
  const val EMPTY = "Nothing on To do yet. Type anything in the box below, or press +."

  /** While the setup card already says how to add a first task, the empty line doesn't say it again. */
  const val EMPTY_BESIDE_SETUP = "Nothing on To do yet."
  const val NO_MATCHES = TodoWords.NO_MATCHES

  /** The capture box's hint, from the PC's quick capture window. */
  const val CAPTURE_HINT = "What's on your mind?"

  fun nothingFor(filter: String) = TodoWords.nothingFor(filter)

  /** What the empty page says: a search, a filter, or nothing at all yet. */
  fun empty(search: String, filter: TodoFilter?, setupShowsFirstTask: Boolean): String =
    when {
      search.isNotBlank() -> NO_MATCHES
      filter != null -> nothingFor(filter.name)
      setupShowsFirstTask -> EMPTY_BESIDE_SETUP
      else -> EMPTY
    }

  private val topDate = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)

  /** The date at the top of the page, as in the PC's top bar: "Tuesday, December 8". */
  fun topDate(date: LocalDate): String = topDate.format(date)

  /** "2 selected", over the rows while several are being picked. */
  fun selected(count: Int) = TodoWords.selected(count)
}

/** One line on the setup card. [key] is what's remembered once it's been opened. */
data class SetupLine(val key: String, val label: String)

/**
 * The PC's "Getting set up, whenever you like" card, with only the lines the phone has a page for. It shows only on a
 * fresh copy, decided the first time To do opens: anyone who already has things never sees it. It stays until every
 * line is done or it's hidden, and then it's gone for good.
 */
object SetupCard {
  const val TITLE = "Getting set up, whenever you like"
  const val HIDE = "Hide this"
  const val FIRST_TASK = "task"
  const val SHOWING = "showing"
  const val DONE = "done"

  /** What to remember the first time To do opens, when nothing was decided yet. */
  fun decide(saved: String?, hasItems: Boolean): String = saved ?: if (hasItems) DONE else SHOWING

  /**
   * The lines still to do. The PC also offers work hours, pay and Discord, which the phone doesn't have yet; add a
   * line here when its page arrives.
   */
  fun lines(state: String?, hasItems: Boolean): List<SetupLine> {
    if (state != SHOWING) return emptyList()
    return listOfNotNull(SetupLine(FIRST_TASK, "Add your first task with +, or type anything in the box below").takeIf { !hasItems })
  }
}
