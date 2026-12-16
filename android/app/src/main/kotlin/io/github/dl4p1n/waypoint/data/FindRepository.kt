package io.github.dl4p1n.waypoint.data

import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.find.FindData
import io.github.dl4p1n.waypoint.find.FindNote
import io.github.dl4p1n.waypoint.find.PurchaseSearch
import io.github.dl4p1n.waypoint.history.toRow
import kotlinx.coroutines.flow.first

/**
 * Reads each page's data as it is now, for the shared Find anywhere (find.FindAnywhere), through the same tables the
 * pages use. Nothing is kept or sent. Purchases are searched in [budget] as it is now, the way the PC's Find does;
 * [purchases] stands in for it in tests.
 */
class FindRepository(
  private val db: WaypointDatabase,
  private val lists: ListsRepository,
  private val purchases: PurchaseSearch? = null,
  private val budget: BudgetStore? = null,
) {
  suspend fun read(): FindData {
    val find = db.find()
    return FindData(
      openItems = find.openItems(),
      lists = lists.observeOverview().first(),
      notes = find.notes().map { FindNote(it.id, it.title, it.body, StoredForms.readMoment(it.editedAt) ?: StoredForms.readMoment(it.createdAt)) },
      history = db.historyPage().observe("").first().map(HistoryPageRow::toRow),
      purchases = purchases ?: budget?.purchaseSearch(),
    )
  }
}
