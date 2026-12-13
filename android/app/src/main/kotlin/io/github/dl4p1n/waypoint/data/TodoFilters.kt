package io.github.dl4p1n.waypoint.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.withTransaction
import io.github.dl4p1n.waypoint.core.FilterCalendar
import io.github.dl4p1n.waypoint.core.FilterSource
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.TodoFilter
import io.github.dl4p1n.waypoint.core.TodoFilters
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * To do's filters, with the PC's table and column names. Rows are never deleted: a removed filter gets removed_at, so
 * its items show under Personal and Undo puts everything back. Items point at a filter with items.filter_id.
 */
@Entity(tableName = "todo_filters", indices = [Index(value = ["uid"], unique = true)])
data class TodoFilterEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val name: String,
  /** "Personal" or "Custom", as FilterSource. */
  val source: String,
  @ColumnInfo(defaultValue = "0") val position: Int = 0,
  @ColumnInfo(name = "removed_at") val removedAt: String? = null,
  /** Lasting id for sync. Leave it "" and the database makes one; see Sync. */
  @ColumnInfo(defaultValue = "''") override val uid: String = "",
  /** When this row last changed, in UTC. Leave it "" and the database stamps it; see Sync. */
  @ColumnInfo(name = "changed_at", defaultValue = "''") override val changedAt: String = "",
) : Synced {
  /**
   * The filter, or null when its source is one this phone doesn't know, such as the PC's Class or Group filters: those
   * are left out rather than stopping the whole list.
   */
  fun toFilter(): TodoFilter? = FilterSource.entries.firstOrNull { it.stored && it.name == source }?.let { TodoFilter(id, name, it, position) }
}

@Dao
interface TodoFilterDao {
  @Query("SELECT * FROM todo_filters WHERE removed_at IS NULL ORDER BY position, id") fun observeActive(): Flow<List<TodoFilterEntity>>

  @Query("SELECT * FROM todo_filters WHERE removed_at IS NULL ORDER BY position, id") suspend fun active(): List<TodoFilterEntity>

  @Insert suspend fun insert(filter: TodoFilterEntity): Long

  @Query("UPDATE todo_filters SET removed_at = :at WHERE id = :id AND source = 'Custom' AND removed_at IS NULL")
  suspend fun remove(id: Long, at: String): Int

  @Query("UPDATE todo_filters SET removed_at = NULL WHERE id = :id") suspend fun restore(id: Long)

  @Query("UPDATE items SET filter_id = :filterId WHERE id = :itemId") suspend fun file(itemId: Long, filterId: Long?): Int
}

/** What making a filter did: the filter, or why it wasn't made. */
data class FilterMade(val filter: TodoFilter?, val problem: String? = null)

/** Making, removing and filing into To do's filters. Personal is made the first time it's needed, as on the PC. */
class FilterRepository(private val db: WaypointDatabase, private val clock: Now) {
  private val filters = db.todoFilters()

  /**
   * The filters in order: each calendar with its course groups under it, then Personal, then the user's own. The
   * calendars' filters are worked out from the calendars and their events each time, never kept (plan 2.4).
   */
  fun observe(): Flow<List<TodoFilter>> =
    combine(filters.observeActive(), db.calendars().observeActive(), db.calendars().observeGroups(clock.now().toLocalDate().toString())) { stored, calendars, groups ->
      val calendarFilters = TodoFilters.calendarFilters(calendars.map { FilterCalendar(it.id, it.name, it.position) }, groups)
      TodoFilters.ordered(stored.mapNotNull { it.toFilter() } + calendarFilters)
    }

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
