package io.github.dl4p1n.waypoint.data

import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.problem
import io.github.dl4p1n.waypoint.filters.FilterSource
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.filters.observeTodoFilters
import io.github.dl4p1n.waypoint.filters.toFilter
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.toKotlinLocalDate

/** What making a filter did: the filter, or why it wasn't made. */
data class FilterMade(val filter: TodoFilter?, val problem: String? = null)

/** Making, removing and filing into To do's filters. Personal is made the first time it's needed, as on the PC. */
class FilterRepository(private val db: WaypointDatabase, private val clock: Now) {
  private val filters = db.todoFilters()

  /**
   * The filters in order: each calendar with its course groups under it, then Personal, then the user's own. The
   * calendars' filters are worked out from the calendars and their events each time, never kept (plan 2.4).
   */
  fun observe(): Flow<List<TodoFilter>> = observeTodoFilters(db, clock.now().toLocalDate().toKotlinLocalDate())

  /** Makes Personal if it isn't there yet. */
  suspend fun ensurePersonal() {
    db.withTransaction {
      if (filters.active().none { it.source == FilterSource.Personal.name }) {
        filters.insert(TodoFilterEntity(name = TodoFilters.PERSONAL, source = FilterSource.Personal.name, position = 0))
      }
    }
  }

  /** Adds a filter of the user's own, such as Work, after the others. */
  suspend fun create(name: String): FilterMade =
    db.withTransaction {
      val active = filters.active()
      TodoFilters.problem(name, active.mapNotNull { it.toFilter() })?.let { return@withTransaction FilterMade(null, it) }
      val position = (active.maxOfOrNull { it.position } ?: 0) + 1
      val id = filters.insert(TodoFilterEntity(name = name.trim(), source = FilterSource.Custom.name, position = position))
      FilterMade(TodoFilter(id, name.trim(), FilterSource.Custom, position))
    }

  /** Takes away one of the user's own. Its items show under Personal and keep their place, so [restore] puts it back. */
  suspend fun remove(id: Long): Boolean = filters.remove(id, Formats.storeMoment(clock.now())!!) > 0

  suspend fun restore(id: Long) = filters.restore(id)

  /** Files an item under one of the user's own filters, or back under Personal with null. */
  suspend fun file(item: Item, filterId: Long?): Boolean = filters.file(item.id, filterId) > 0
}
