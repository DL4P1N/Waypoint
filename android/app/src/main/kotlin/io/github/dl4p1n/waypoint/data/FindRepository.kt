package io.github.dl4p1n.waypoint.data

import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.find.FindData
import io.github.dl4p1n.waypoint.core.find.FindNote
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.core.find.FoundPage
import io.github.dl4p1n.waypoint.core.find.FoundTarget
import io.github.dl4p1n.waypoint.core.find.FoundThing
import io.github.dl4p1n.waypoint.core.find.PurchaseSearch
import kotlinx.coroutines.flow.first

/**
 * Reads each page's data as it is now, for Find anywhere, through the same tables the pages use. Nothing is kept or
 * sent. Purchases are searched in [budget] as it is now, the way the PC's Find does; [purchases] stands in for it in tests.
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
      openItems = find.openItems().map { it.toItem() },
      lists = lists.observeOverview().first(),
      notes = find.notes().map { FindNote(it.id, it.title, it.body, Formats.readMoment(it.editedAt) ?: Formats.readMoment(it.createdAt)) },
      history = db.historyPage().observe("").first().map(HistoryPageRow::toRow),
      purchases = purchases ?: budget?.purchaseSearch()?.let { shared ->
        // The shared search's found things, as this app's Find lists them.
        PurchaseSearch { words, limit ->
          shared.search(words, limit).map { FoundThing(FoundPage.Budget, it.title, it.detail, FoundTarget.Purchase((it.target as io.github.dl4p1n.waypoint.find.FoundTarget.Purchase).id)) }
        }
      },
    )
  }
}
