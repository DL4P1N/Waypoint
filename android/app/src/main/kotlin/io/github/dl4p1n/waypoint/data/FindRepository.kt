package io.github.dl4p1n.waypoint.data

import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.find.FindData
import io.github.dl4p1n.waypoint.find.FindNote
import io.github.dl4p1n.waypoint.find.PurchaseSearch
import io.github.dl4p1n.waypoint.find.findEvents
import io.github.dl4p1n.waypoint.history.toRow
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinTimeZone

/**
 * Reads each page's data as it is now, for the shared Find anywhere (find.FindAnywhere), through the same tables the
 * pages use. Nothing is kept or sent. Purchases are searched in [budget] as it is now, the way the PC's Find does;
 * [purchases] stands in for it in tests. The calendars' events are read as they are on [today]: the ones To do lists
 * are found under To do and the rest under Week. With no [today], events aren't searched.
 */
class FindRepository(
  private val db: WaypointDatabase,
  private val lists: ListsRepository,
  private val purchases: PurchaseSearch? = null,
  private val budget: BudgetStore? = null,
  private val today: (() -> LocalDate)? = null,
  private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
  suspend fun read(): FindData {
    val find = db.find()
    return FindData(
      openItems = find.openItems(),
      events = today?.let { findEvents(db, it().toKotlinLocalDate(), zone().toKotlinTimeZone()) },
      lists = lists.observeOverview().first(),
      notes = find.notes().map { FindNote(it.id, it.title, it.body, StoredForms.readMoment(it.editedAt) ?: StoredForms.readMoment(it.createdAt)) },
      history = db.historyPage().observe("").first().map(HistoryPageRow::toRow),
      purchases = purchases ?: budget?.purchaseSearch(),
    )
  }
}
