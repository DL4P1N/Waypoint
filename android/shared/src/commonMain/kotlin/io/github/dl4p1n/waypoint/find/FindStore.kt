package io.github.dl4p1n.waypoint.find

import io.github.dl4p1n.waypoint.data.HistoryPageRow
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.history.toRow
import io.github.dl4p1n.waypoint.lists.ListsStore
import kotlinx.coroutines.flow.first

/**
 * Reads each page's data as it is now, for Find anywhere, through the same tables the pages use, as the Android app's
 * FindRepository does. Nothing is kept or sent. Budget is searched through [readPurchases], which gives a search over
 * the budget as it is at each search (budget.BudgetStore.purchaseSearch), or [purchases], a fixed one, as in tests.
 * With neither, Budget isn't searched. [events] gives the calendar events To do lists now, as its rows, for a phone
 * whose Find looks through them too.
 */
class FindStore(
  private val db: WaypointDatabase,
  private val lists: ListsStore,
  private val readPurchases: (suspend () -> PurchaseSearch)? = null,
  private val events: (suspend () -> List<ItemEntity>)? = null,
  private val purchases: PurchaseSearch? = null,
) {
  /** Whether Budget is searched, for the box's hint ([FindAnywhere.boxHint]). */
  val hasBudget: Boolean get() = purchases != null || readPurchases != null

  suspend fun read(): FindData {
    val find = db.find()
    return FindData(
      openItems = find.openItems() + events?.invoke().orEmpty(),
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
