package io.github.dl4p1n.waypoint.data

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.filters.FilterMade
import io.github.dl4p1n.waypoint.filters.FilterStore
import io.github.dl4p1n.waypoint.filters.TodoFilter
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.toKotlinLocalDateTime

/**
 * Making, removing and filing into To do's filters, on the shared FilterStore (filters/TodoFilters.kt in the shared
 * module), which the iPhone runs too. Personal is made the first time it's needed, as on the PC.
 */
class FilterRepository(db: WaypointDatabase, clock: Now) {
  private val store = FilterStore(db) { clock.now().toKotlinLocalDateTime() }

  /**
   * The filters in order: each calendar with its course groups under it, then Personal, then the user's own. The
   * calendars' filters are worked out from the calendars and their events each time, never kept (plan 2.4).
   */
  fun observe(): Flow<List<TodoFilter>> = store.observe()

  /** Makes Personal if it isn't there yet. */
  suspend fun ensurePersonal() = store.ensurePersonal()

  /** Adds a filter of the user's own, such as Work, after the others. */
  suspend fun create(name: String): FilterMade = store.create(name)

  /** Takes away one of the user's own. Its items show under Personal and keep their place, so [restore] puts it back. */
  suspend fun remove(id: Long): Boolean = store.remove(id)

  suspend fun restore(id: Long) = store.restore(id)

  /** Files an item under one of the user's own filters, or back under Personal with null. */
  suspend fun file(item: Item, filterId: Long?): Boolean = store.file(item.id, filterId)
}
