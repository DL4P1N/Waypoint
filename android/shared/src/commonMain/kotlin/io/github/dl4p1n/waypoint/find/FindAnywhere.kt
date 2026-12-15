package io.github.dl4p1n.waypoint.find

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.history.HistoryRow
import io.github.dl4p1n.waypoint.history.HistoryRules
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/** The page a found thing lives on, in the order Find anywhere lists them, as on the PC. */
enum class FoundPage(val label: String) {
  Todo("To do"),
  Lists("Lists"),
  Notes("Notes"),
  History("History"),
  Budget("Budget"),
}

/** What a found thing opens: an item in Edit, a list, a note, or History searched for it. */
sealed interface FoundTarget {
  data class TodoItem(val itemId: Long) : FoundTarget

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

/** Budget's own search, for when the phone has it. It gives its purchases already as found things. */
fun interface PurchaseSearch {
  fun search(words: String, limit: Int): List<FoundThing>
}

/**
 * Each page's data, as it is now. A page that's null isn't searched: Budget stays null until the phone has it, and
 * then [purchases] is its search. [openItems] are the database's own rows.
 */
data class FindData(
  val openItems: List<ItemEntity>? = null,
  val lists: List<ListOverview>? = null,
  val notes: List<FindNote>? = null,
  val history: List<HistoryRow>? = null,
  val purchases: PurchaseSearch? = null,
)

/** What a search turned up, and the pages it looked through. */
data class FindResult(val found: List<FoundThing>, val searched: List<FoundPage>)

/**
 * Find anywhere, ported from the PC's FindAnywhere and FindView: one search over open to-dos, list entries, notes,
 * History, and purchases once Budget is here. Each page is searched the way its own search box does it. Nothing goes
 * anywhere and no AI is asked. The Android app's core.find.FindAnywhere on the shared rows and kotlinx-datetime.
 */
object FindAnywhere {
  /** How many things each page shows at most, so one busy page can't push the others out of sight. */
  const val PER_PAGE = 6

  /** Shorter than this and nearly everything would match. */
  const val MIN_LENGTH = 2

  const val TITLE = "Find anywhere"
  const val SEARCHING = "Searching..."

  /** Sorts timeless rows after every time of day. */
  private val LAST_MOMENT = LocalTime(23, 59, 59, 999_999_999)

  /** The box's hint, naming only the places the phone has. */
  fun boxHint(hasBudget: Boolean): String =
    if (hasBudget) "Search to-dos, lists, notes, History and purchases" else "Search to-dos, lists, notes and History"

  /** What shows before anything is typed. */
  fun startHint(hasBudget: Boolean): String =
    if (hasBudget) "Type to look through To do, Lists, Notes, History, and Budget at once."
    else "Type to look through To do, Lists, Notes and History at once."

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
    page(FoundPage.Todo, data.openItems != null) { todo(data.openItems.orEmpty(), words) }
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
      .map { FoundThing(FoundPage.Todo, it.title, it.dueOn?.let(HistoryRules::shortDay).orEmpty(), FoundTarget.TodoItem(it.id)) }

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
