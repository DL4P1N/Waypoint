package io.github.dl4p1n.waypoint.find

import io.github.dl4p1n.waypoint.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.history.HistoryRow
import io.github.dl4p1n.waypoint.history.HistoryRules
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus

/** The page a found thing lives on, in the order Find anywhere lists them, as on the PC. */
enum class FoundPage(val label: String) {
  Todo("To do"),
  Week("Week"),
  Lists("Lists"),
  Notes("Notes"),
  History("History"),
  Budget("Budget"),
}

/** What a found thing opens: an item in Edit, a calendar event's day on Week, a list, a note, or History searched for it. */
sealed interface FoundTarget {
  data class TodoItem(val itemId: Long) : FoundTarget

  /** A calendar event, which opens Week on [day]: the day it's on, or today while one of several days goes on. */
  data class Event(val occurrenceId: Long, val day: LocalDate) : FoundTarget

  data class ListEntry(val listId: Long, val entryId: Long) : FoundTarget

  data class Note(val noteId: Long) : FoundTarget

  data class HistoryEntry(val title: String) : FoundTarget

  /** A purchase, once the phone has Budget. */
  data class Purchase(val id: Long) : FoundTarget
}

/**
 * One thing Find anywhere turned up, the PC's FoundThing: what it's called, [detail] saying where on its page it is
 * ("Dec 8", "Packing list, checked"), and what it opens. [where] is the PC's whole line, "To do, Dec 8", which a
 * screen reader says.
 */
data class FoundThing(val page: FoundPage, val title: String, val detail: String, val target: FoundTarget) {
  val where: String get() = if (detail.isEmpty()) page.label else "${page.label}, $detail"
}

/** A note as Find reads it: its words, and when it last changed. */
data class FindNote(val id: Long, val title: String, val body: String, val at: LocalDateTime?)

/**
 * The calendars' events as Find reads them: the shown [occurrences] (not hidden, each once across calendars, as
 * WeekStore.observeOccurrences gives them) from [CalendarTodo.OVERDUE_DAYS] before [today] to [FindAnywhere.EVENT_DAYS]
 * after it, and the phone's [zone] for their days and times.
 */
data class FindEvents(val occurrences: List<StoredOccurrence>, val today: LocalDate, val zone: TimeZone)

/** Budget's own search, for when the phone has it. It gives its purchases already as found things. */
fun interface PurchaseSearch {
  fun search(words: String, limit: Int): List<FoundThing>
}

/**
 * Each page's data, as it is now. A page that's null isn't searched: Budget stays null until the phone has it, and
 * then [purchases] is its search. [openItems] are the database's own rows. [events] are the calendars' events: the
 * ones To do lists are found under To do, and the rest under Week.
 */
data class FindData(
  val openItems: List<ItemEntity>? = null,
  val events: FindEvents? = null,
  val lists: List<ListOverview>? = null,
  val notes: List<FindNote>? = null,
  val history: List<HistoryRow>? = null,
  val purchases: PurchaseSearch? = null,
)

/** What a search turned up, and the pages it looked through. */
data class FindResult(val found: List<FoundThing>, val searched: List<FoundPage>)

/**
 * Find anywhere, ported from the PC's FindAnywhere and FindView: one search over open to-dos, calendar events, list
 * entries, notes, History, and purchases once Budget is here. Each page is searched the way its own search box does
 * it. Nothing goes anywhere and no AI is asked. The Android app's core.find.FindAnywhere on the shared rows and
 * kotlinx-datetime.
 *
 * A calendar event is found once. One that To do lists now ([CalendarTodo]) is under To do, as To do has it. Any other
 * that's still to come is under Week, and of the same thing on several days (a weekly class, a series) only the next
 * one. An event that shows as a typed item is that item, and a hidden one isn't found.
 */
object FindAnywhere {
  /** How many things each page shows at most, so one busy page can't push the others out of sight. */
  const val PER_PAGE = 6

  /** Shorter than this and nearly everything would match. */
  const val MIN_LENGTH = 2

  /** How far ahead an event is found: as far as a calendar is read (IcsParser.WINDOW_DAYS_AFTER). */
  const val EVENT_DAYS = 180

  const val TITLE = "Find anywhere"
  const val SEARCHING = "Searching..."

  /** Sorts timeless rows after every time of day. */
  private val LAST_MOMENT = LocalTime(23, 59, 59, 999_999_999)

  /** The box's hint, naming only the places the phone has. */
  fun boxHint(hasBudget: Boolean): String =
    if (hasBudget) "Search to-dos, lists, notes, History and purchases" else "Search to-dos, lists, notes and History"

  /** What shows before anything is typed. */
  fun startHint(hasBudget: Boolean): String =
    if (hasBudget) "Type to look through To do, Week, Lists, Notes, History, and Budget at once."
    else "Type to look through To do, Week, Lists, Notes and History at once."

  /** The line over the results: "3 found", or the PC's words when nothing matched. */
  fun hint(text: String, found: Int, hasBudget: Boolean): String {
    val words = text.trim()
    return when {
      words.length < MIN_LENGTH -> startHint(hasBudget)
      found == 0 -> "Nothing on any page matches \"$words\"."
      else -> "$found found"
    }
  }

  fun look(text: String?, data: FindData, perPage: Int = PER_PAGE): FindResult {
    val words = text?.trim().orEmpty()
    if (words.length < MIN_LENGTH) return FindResult(emptyList(), emptyList())
    val found = mutableListOf<FoundThing>()
    val searched = mutableListOf<FoundPage>()
    fun page(page: FoundPage, present: Boolean, search: () -> List<FoundThing>) {
      if (!present) return
      found += search().take(perPage)
      searched += page
    }
    val onTodo = data.events?.let(::onTodo).orEmpty()
    page(FoundPage.Todo, data.openItems != null) { todo(data.openItems.orEmpty() + onTodo.map { it.toItem() }, words) }
    // With no To do to list them, its events are Week's like the rest.
    page(FoundPage.Week, data.events != null) { week(data.events!!, if (data.openItems != null) onTodo.map { it.occurrenceId }.toSet() else emptySet(), words) }
    page(FoundPage.Lists, data.lists != null) { lists(data.lists.orEmpty(), words) }
    page(FoundPage.Notes, data.notes != null) { notes(data.notes.orEmpty(), words) }
    page(FoundPage.History, data.history != null) { history(data.history.orEmpty(), words) }
    page(FoundPage.Budget, data.purchases != null) { data.purchases!!.search(words, perPage) }
    return FindResult(found, searched)
  }

  /** Every word typed has to be in the title, in any order, ignoring case: To do's own search (TodoFilters.matchesSearch). */
  fun matchesTitle(words: String, title: String): Boolean {
    val parts = words.split(' ').map { it.trim() }.filter { it.isNotEmpty() }
    return parts.all { title.contains(it, ignoreCase = true) }
  }

  /** Open items in To do's date order. Shopping has its own page, so To do only offers what it lists itself. */
  private fun todo(open: List<ItemEntity>, words: String): List<FoundThing> =
    open
      .filter { !it.done && !it.canceled && it.itemKind != ItemKind.Shopping }
      .sortedWith(compareBy<ItemEntity> { it.dueOn == null }.thenBy { it.dueOn }.thenBy { it.dueAt ?: LAST_MOMENT })
      .filter { matchesTitle(words, it.title) }
      .map {
        val day = it.dueOn
        val target = if (CalendarTodo.isCalendarRow(it.id) && day != null) FoundTarget.Event(CalendarTodo.occurrenceId(it.id), day) else FoundTarget.TodoItem(it.id)
        FoundThing(FoundPage.Todo, it.title, day?.let(HistoryRules::shortDay).orEmpty(), target)
      }

  /** The events To do lists now and hasn't crossed out, read as far ahead as To do reads them (todo.TodoCalendar). */
  private fun onTodo(events: FindEvents): List<CalendarTodoRow> {
    val last = events.today.plus(CalendarTodo.EXAM_DAYS + 1, DateTimeUnit.DAY)
    return CalendarTodo.rows(events.occurrences.filter { it.date <= last }, events.today, events.zone).filter { !it.done }
  }

  /**
   * The events still to come that To do doesn't list ([onTodo] are the ones it does), soonest first: "Dec 14, 2:00 PM".
   * One title in one course is found once, as its next time, so a weekly class is one line and not one for each week;
   * and not at all when To do has one of them now.
   */
  private fun week(events: FindEvents, onTodo: Set<Long>, words: String): List<FoundThing> {
    val today = events.today
    val shown = events.occurrences.filter { !it.hidden && !it.shownAsItem && matchesTitle(words, it.title) }
    val taken = shown.filter { it.id in onTodo }.map(::sameThing).toSet()
    return shown
      .filter { !it.done && it.lastDay >= today && it.lastDay <= today.plus(EVENT_DAYS, DateTimeUnit.DAY) && it.id !in onTodo && sameThing(it) !in taken }
      .map { it to CalendarTodo.row(it, events.zone) }
      .sortedWith(compareBy<Pair<StoredOccurrence, CalendarTodoRow>> { it.second.date }.thenBy { it.second.time ?: LAST_MOMENT })
      .distinctBy { sameThing(it.first) }
      .map { (_, row) ->
        val day = maxOf(row.date, today)
        val detail = HistoryRules.shortDay(day) + if (row.time != null && row.date == day) ", ${TodoWords.time(row.time)}" else ""
        FoundThing(FoundPage.Week, row.title, detail, FoundTarget.Event(row.occurrenceId, day))
      }
  }

  /** What makes two occurrences the same thing on different days: one title in one course, whatever the letters' case. */
  private fun sameThing(o: StoredOccurrence): String = "${o.title.trim().lowercase()}\n${o.group.orEmpty().trim().lowercase()}"

  /** Every word typed has to be in the entry. Checked entries come after open ones. */
  private fun lists(lists: List<ListOverview>, words: String): List<FoundThing> =
    lists
      .flatMap { list -> list.entries.map { list to it } }
      .filter { (_, entry) -> matchesTitle(words, entry.text) }
      .sortedBy { (_, entry) -> entry.done }
      .map { (list, entry) ->
        val name = listName(list.name)
        FoundThing(FoundPage.Lists, entry.text, if (entry.done) "$name, checked" else name, FoundTarget.ListEntry(list.id, entry.id))
      }

  /** "Shopping list", or the name as it is when it already ends in list. */
  fun listName(list: String): String =
    if (list.endsWith(" list", ignoreCase = true) || list.equals("list", ignoreCase = true)) list else "$list list"

  /**
   * Notes the way the Notes page's search finds them: by the words worth matching, best first then newest, or by the
   * whole text when no word is long enough.
   */
  private fun notes(notes: List<FindNote>, words: String): List<FoundThing> {
    val matched =
      if (SearchIndex.words(words).isEmpty()) {
        notes.filter { "${it.title}\n${it.body}".contains(words, ignoreCase = true) }
      } else {
        SearchIndex.find(notes.map { SearchDoc(it, it.title, it.at, raw = it.body) }, words).map { it.key }
      }
    return matched.map { FoundThing(FoundPage.Notes, it.title, "", FoundTarget.Note(it.id)) }
  }

  /** History's own search, newest first: "finished Dec 8". */
  private fun history(rows: List<HistoryRow>, words: String): List<FoundThing> =
    rows
      .filter { HistoryRules.matches(it.title, words) }
      .map { FoundThing(FoundPage.History, it.title, "${label(it.action).lowercase()} ${HistoryRules.shortDay(it.at.date)}", FoundTarget.HistoryEntry(it.title)) }

  /** The PC's HistoryEntry.Label. */
  private fun label(action: String): String =
    when (action) {
      "Canceled" -> "Canceled"
      "Past" -> "Past"
      "Reopened" -> "Reopened"
      else -> "Finished"
    }
}
