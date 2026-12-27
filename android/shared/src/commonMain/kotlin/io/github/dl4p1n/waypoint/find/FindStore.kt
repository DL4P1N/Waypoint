package io.github.dl4p1n.waypoint.find

import io.github.dl4p1n.waypoint.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.calendar.toStored
import io.github.dl4p1n.waypoint.data.HistoryPageRow
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.history.toRow
import io.github.dl4p1n.waypoint.lists.ListsStore
import kotlinx.coroutines.flow.first
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/**
 * Reads each page's data as it is now, for Find anywhere, through the same tables the pages use, as the Android app's
 * FindRepository does. Nothing is kept or sent. Budget is searched through [readPurchases], which gives a search over
 * the budget as it is at each search (budget.BudgetStore.purchaseSearch), or [purchases], a fixed one, as in tests.
 * With neither, Budget isn't searched. [events] gives the calendars' events as they are now ([findEvents]): the ones
 * To do lists are found under To do and the rest under Week. With none, events aren't searched.
 */
class FindStore(
  private val db: WaypointDatabase,
  private val lists: ListsStore,
  private val readPurchases: (suspend () -> PurchaseSearch)? = null,
  private val events: (suspend () -> FindEvents)? = null,
  private val purchases: PurchaseSearch? = null,
) {
  /** Whether Budget is searched, for the box's hint ([FindAnywhere.boxHint]). */
  val hasBudget: Boolean get() = purchases != null || readPurchases != null

  suspend fun read(): FindData {
    val find = db.find()
    return FindData(
      openItems = find.openItems(),
      events = events?.invoke(),
      lists = lists.observe().first(),
      notes = find.notes().map { FindNote(it.id, it.title, it.body, StoredForms.readMoment(it.editedAt) ?: StoredForms.readMoment(it.createdAt)) },
      history = db.historyPage().observe("").first().map(HistoryPageRow::toRow),
      purchases = purchases ?: readPurchases?.invoke(),
    )
  }

  /** One search over every page as it is now. Under [FindAnywhere.MIN_LENGTH] letters it reads nothing. */
  suspend fun look(text: String?, perPage: Int = FindAnywhere.PER_PAGE): FindResult {
    if (text?.trim().orEmpty().length < FindAnywhere.MIN_LENGTH) return FindResult(emptyList(), emptyList())
    return FindAnywhere.look(text, read(), perPage)
  }
}

/**
 * The calendars' events for Find on [today], read through the Week page's own query: the shown occurrences (not
 * hidden, calendars still in use, each once across calendars) from as far back as To do keeps a deadline to as far
 * ahead as a calendar is read.
 */
suspend fun findEvents(db: WaypointDatabase, today: LocalDate, zone: TimeZone): FindEvents {
  val first = today.minus(CalendarTodo.OVERDUE_DAYS, DateTimeUnit.DAY)
  val last = today.plus(FindAnywhere.EVENT_DAYS, DateTimeUnit.DAY)
  return FindEvents(db.calendars().observeBetween(first.toString(), last.toString()).first().map { it.toStored() }, today, zone)
}
