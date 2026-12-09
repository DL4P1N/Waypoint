package io.github.dl4p1n.waypoint.data

import androidx.room.Dao
import androidx.room.Query
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.find.FindData
import io.github.dl4p1n.waypoint.core.find.FindNote
import io.github.dl4p1n.waypoint.core.budget.BudgetLinks
import io.github.dl4p1n.waypoint.core.find.PurchaseSearch
import io.github.dl4p1n.waypoint.data.budget.BudgetRepository
import kotlinx.coroutines.flow.first

/** Find anywhere's reads: every open item, and every note's whole text. */
@Dao
interface FindDao {
  @Query("SELECT * FROM items WHERE done = 0 AND canceled = 0") suspend fun openItems(): List<ItemEntity>

  @Query("SELECT * FROM notes") suspend fun notes(): List<NoteEntity>
}

/**
 * Reads each page's data as it is now, for Find anywhere, through the same tables the pages use. Nothing is kept or
 * sent. Purchases are searched in [budget] as it is now, the way the PC's Find does; [purchases] stands in for it in tests.
 */
class FindRepository(
  private val db: WaypointDatabase,
  private val lists: ListsRepository,
  private val purchases: PurchaseSearch? = null,
  private val budget: BudgetRepository? = null,
) {
  suspend fun read(): FindData {
    val find = db.find()
    return FindData(
      openItems = find.openItems().map { it.toItem() },
      lists = lists.observeOverview().first(),
      notes = find.notes().map { FindNote(it.id, it.title, it.body, Formats.readMoment(it.editedAt) ?: Formats.readMoment(it.createdAt)) },
      history = db.historyPage().observe("").first().map(HistoryPageRow::toRow),
      purchases = purchases ?: budget?.let { repo ->
        val data = repo.snapshot()
        val today = repo.now().toLocalDate()
        PurchaseSearch { words, limit -> BudgetLinks.find(data, words, today, limit, repo.zone) }
      },
    )
  }
}
