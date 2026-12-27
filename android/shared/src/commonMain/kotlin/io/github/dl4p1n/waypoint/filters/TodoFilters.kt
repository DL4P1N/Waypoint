package io.github.dl4p1n.waypoint.filters

import io.github.dl4p1n.waypoint.core.CalendarGroup
import io.github.dl4p1n.waypoint.core.StandInRow
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.TodoFilterEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/*
 * To do's filters, which Week shares: the Android app's core/TodoFilters.kt and the read side of data/TodoFilters.kt,
 * ported for both phones. Typed items come as ItemEntity rows. Which filters there are, their order, what each lets
 * through, the search, the counts and the words are here, with [FilterStore] to make, remove and file into them.
 */

/**
 * Where a To do filter came from. Personal and Custom (the user's own) are kept in todo_filters. Calendar and Group are
 * worked out when read (docs/design/general-calendar-plan.md 2.4): one per calendar, in Settings -> Schedule order, with the
 * course groups found in its events nested under it.
 */
enum class FilterSource {
  Calendar,
  Group,
  Personal,
  Custom;

  /** The sources kept in todo_filters on the phone. */
  val stored: Boolean get() = this == Personal || this == Custom
}

/**
 * One entry in To do's filters. A Calendar filter has its calendar's id in [calendarId] and the codes of the groups
 * nested under it in [groups]; a Group filter has its code in [group] and the calendar it's nested under in
 * [calendarId].
 */
data class TodoFilter(
  val id: Long,
  val name: String,
  val source: FilterSource,
  val position: Int = 0,
  val calendarId: Long? = null,
  val group: String? = null,
  val groups: Set<String> = emptySet(),
) {
  /** A group, shown one step in under its calendar. */
  val nested: Boolean get() = source == FilterSource.Group && calendarId != null
}

/** A calendar as the filters need it: its id, name and place in Settings -> Schedule. */
data class FilterCalendar(val id: Long, val name: String, val position: Int)

/** The calendar event a typed item stands in for (plan 2.5): its calendar and group, so the item shows under them. */
data class StandIn(val calendarId: Long, val group: String?)

/** The filter, or null when its source is one this phone doesn't know, such as the PC's Class or Group filters. */
fun TodoFilterEntity.toFilter(): TodoFilter? = FilterSource.entries.firstOrNull { it.stored && it.name == source }?.let { TodoFilter(id, name, it, position) }

/**
 * A To do row as the filters see it, typed or from a calendar: a typed item's own filter in [filterId], a calendar
 * event's calendar in [calendarId] and its course in [course].
 */
data class FiledRow(val id: Long, val filterId: Long?, val calendarId: Long? = null, val course: String? = null)

/** Which rows a filter lets through, ported from the Android app's TodoFilters (itself the PC's ToDoFilters). */
object TodoFilters {
  const val PERSONAL = "Personal"
  const val ALL = "All"
  const val NEW_FILTER = "New filter"
  const val NAME_HINT = "Filter name, such as Work"
  const val ADD = "Add"
  const val REMOVE_FILTER = "Remove filter"
  const val SEARCH_HINT = "Search to do"

  /** Every word typed has to be in one of [titles] (a row's and its steps'), in any order, ignoring case. */
  fun matchesSearch(search: String, titles: List<String>): Boolean {
    val words = search.split(' ').map { it.trim() }.filter { it.isNotEmpty() }
    if (words.isEmpty()) return true
    val text = titles.joinToString(" ")
    return words.all { text.contains(it, ignoreCase = true) }
  }

  fun matchesSearch(search: String, item: ItemEntity, steps: List<ItemEntity> = emptyList()): Boolean = matchesSearch(search, listOf(item.title) + steps.map { it.title })

  /** "Personal  ·  10", counting its open rows, or just the name when it has none. */
  fun label(filter: TodoFilter, count: Int): String = if (count > 0) "${filter.name}  ·  $count" else filter.name

  /** How many of [open], the open rows that aren't steps, each filter holds. */
  fun counts(filters: List<TodoFilter>, open: List<FiledRow>, standIns: Map<Long, StandIn> = emptyMap()): Map<Long, Int> =
    filters.associate { filter -> filter.id to open.count { matches(filter, it.id, it.filterId, it.calendarId, it.course, filters, standIns) } }

  /** What's wrong with a new filter's name, or null when it can be made. A calendar's or group's name is taken too. */
  fun problem(name: String, filters: List<TodoFilter>): String? {
    val clean = name.trim()
    return when {
      clean.isEmpty() -> "A filter needs a name."
      filters.any { it.name.equals(clean, ignoreCase = true) } -> "The name $clean is already used."
      else -> null
    }
  }

  /**
   * The filters an item filed under [filterId] could move to: Personal and the user's own, but not the one it's in, so
   * Personal only when it's in one of its own. Calendars and groups are never offered.
   */
  fun moveChoices(filterId: Long?, filters: List<TodoFilter>): List<TodoFilter> {
    val current = placeOf(filterId, filters)
    return ordered(filters).filter { it.source.stored && it.id != current?.id }
  }

  /** Whether the menu offers Move to filter: an open top row, when there's a filter of the user's own to put it in. */
  fun canMove(isStep: Boolean, done: Boolean, filters: List<TodoFilter>): Boolean = !isStep && !done && filters.any { it.source == FilterSource.Custom }

  fun canMove(item: ItemEntity, filters: List<TodoFilter>): Boolean = canMove(item.parentItemId != null, item.done, filters)

  fun removed(filter: TodoFilter, personal: String = PERSONAL) = "Removed ${filter.name}. Its items are under $personal now."

  fun moved(title: String, filter: TodoFilter) = "Moved $title to ${filter.name}"

  private val courseCode = Regex("^[A-Z]+ \\d{3,4}")

  /** "CS 220" from "CS 220 - Fall 2026", as the PC's ItemGroups.ShortCourse. Anything else stays as it is. */
  fun shortCourse(group: String): String {
    val clean = group.trim()
    return courseCode.find(clean)?.value ?: clean
  }

  /** A calendar filter's id: the calendar's id made negative, so it's never taken for a stored filter. */
  fun calendarFilterId(calendarId: Long): Long = -calendarId

  /**
   * A group filter's id, the same each time for the same code, so the one picked last can be remembered. The hash is
   * the JVM's String.hashCode, written out so both phones give the same id.
   */
  fun groupFilterId(group: String): Long = -(1L shl 40) - (group.fold(0) { hash, c -> 31 * hash + c.code }.toLong() and 0xFFFFFFFFL)

  /**
   * The calendars' filters with their groups, made from the calendars (in any order) and the groups found in their
   * shown events. A group found in several calendars is nested under the first in list order.
   */
  fun calendarFilters(calendars: List<FilterCalendar>, found: List<CalendarGroup>): List<TodoFilter> {
    val inOrder = calendars.sortedWith(compareBy<FilterCalendar> { it.position }.thenBy { it.id })
    val place = inOrder.withIndex().associate { it.value.id to it.index }
    val home = mutableMapOf<String, Long>()
    found
      .filter { it.calendarId in place && it.group.isNotBlank() }
      .sortedBy { place.getValue(it.calendarId) }
      .forEach { home.getOrPut(shortCourse(it.group)) { it.calendarId } }
    return inOrder.flatMap { calendar ->
      val groups = home.filterValues { it == calendar.id }.keys
      listOf(TodoFilter(calendarFilterId(calendar.id), calendar.name, FilterSource.Calendar, calendar.position, calendarId = calendar.id, groups = groups)) +
        groups.sortedWith(String.CASE_INSENSITIVE_ORDER.then(naturalOrder())).map { TodoFilter(groupFilterId(it), it, FilterSource.Group, calendarId = calendar.id, group = it) }
    }
  }

  /**
   * The column's order after All: each calendar in Settings -> Schedule order with its groups under it in name order,
   * then any group not under a calendar, then Personal, then the user's own in the order they were made.
   */
  fun ordered(filters: List<TodoFilter>): List<TodoFilter> {
    val calendars = filters.filter { it.source == FilterSource.Calendar }.sortedWith(compareBy<TodoFilter> { it.position }.thenBy { it.calendarId })
    val groups = filters.filter { it.source == FilterSource.Group }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    val calendarIds = calendars.map { it.calendarId }.toSet()
    val stored = filters.filter { it.source.stored }.sortedWith(compareBy<TodoFilter> { it.source }.thenBy { it.position }.thenBy { it.id })
    return calendars.flatMap { calendar -> listOf(calendar) + groups.filter { it.calendarId == calendar.calendarId } } +
      groups.filter { it.calendarId !in calendarIds } + stored
  }

  /** The filter a typed item is in. One filed under a filter that's since been removed shows under Personal. */
  fun placeOf(item: ItemEntity, filters: List<TodoFilter>): TodoFilter? = placeOf(item.filterId, filters)

  /** The filter a typed item filed under [filterId] is in. */
  fun placeOf(filterId: Long?, filters: List<TodoFilter>): TodoFilter? {
    val own = filterId?.let { id -> filters.firstOrNull { it.id == id && it.source == FilterSource.Custom } }
    return own ?: filters.firstOrNull { it.source == FilterSource.Personal }
  }

  /**
   * A null filter is All. A calendar filter holds a typed item that stands in for one of its events ([standIns], by
   * item id) and anything in the groups under it; a group filter anything whose short course is that group. Personal
   * holds typed items not in a group, a calendar or one of the user's own. A typed row has no course of its own, so
   * its course is its stand-in's group.
   */
  fun matches(filter: TodoFilter?, item: ItemEntity, filters: List<TodoFilter>, standIns: Map<Long, StandIn> = emptyMap()): Boolean =
    matches(filter, item.id, item.filterId, null, null, filters, standIns)

  /**
   * The same for any To do row, typed or not. A calendar event's row has its calendar in [calendarId] and its course in
   * [course], and is under its calendar rather than Personal; a typed item that stands in for one ([standIns], by item
   * [id]) is under that calendar too, with the event's group when it has no course of its own. Personal holds typed
   * items not in a group, a calendar or one of the user's own ([filterId]).
   */
  fun matches(filter: TodoFilter?, id: Long, filterId: Long?, calendarId: Long?, course: String?, filters: List<TodoFilter>, standIns: Map<Long, StandIn> = emptyMap()): Boolean {
    if (filter == null) return true
    val standIn = if (calendarId == null) standIns[id] else null
    val short = (course?.takeIf { it.isNotBlank() } ?: standIn?.group?.takeIf { it.isNotBlank() })?.let(::shortCourse)
    return when (filter.source) {
      FilterSource.Calendar ->
        (calendarId != null && calendarId == filter.calendarId) || (standIn != null && standIn.calendarId == filter.calendarId) || (short != null && short in filter.groups)
      FilterSource.Group -> short != null && short == filter.group
      FilterSource.Personal -> calendarId == null && standIn == null && short == null && customOf(filterId, filters) == null
      FilterSource.Custom -> calendarId == null && customOf(filterId, filters) == filter.id
    }
  }

  /** Each typed item's stand-in: the event in the calendar first in the list, from [rows] in any order. */
  fun standIns(rows: List<StandInRow>): Map<Long, StandIn> =
    rows.sortedWith(compareBy<StandInRow> { it.position }.thenBy { it.calendarId }).groupBy { it.itemId }.mapValues { (_, found) -> found.first().let { StandIn(it.calendarId, it.group) } }

  private fun customOf(filterId: Long?, filters: List<TodoFilter>): Long? = filterId?.takeIf { id -> filters.any { it.id == id && it.source == FilterSource.Custom } }

  /**
   * Whether a Week block or strip entry shows under [filter]. A calendar event has its calendar in [calendarId] and its
   * group in [group]; a typed item comes as [item]. [regular] is the regular schedule and [shift] a work shift: with
   * typed items they're what Personal shows. [entryName] is the regular entry's name, for an entry and for the calendar
   * event that stands in for it that day (plan 2.5): both show under Personal and under the entry's own course, so a
   * class is there on every day it meets.
   */
  fun showsOnWeek(
    filter: TodoFilter?,
    filters: List<TodoFilter>,
    item: ItemEntity?,
    calendarId: Long?,
    group: String?,
    regular: Boolean = false,
    shift: Boolean = false,
    standIns: Map<Long, StandIn> = emptyMap(),
    entryName: String? = null,
  ): Boolean {
    if (filter == null) return true
    val entryCourse = entryName?.takeIf { it.isNotBlank() }?.let(::shortCourse)
    val asEntry =
      when (filter.source) {
        FilterSource.Calendar -> entryCourse != null && entryCourse in filter.groups
        FilterSource.Group -> entryCourse != null && entryCourse == filter.group
        FilterSource.Personal -> regular || entryName != null
        FilterSource.Custom -> false
      }
    if (calendarId != null) {
      val course = group?.takeIf { it.isNotBlank() }?.let(::shortCourse)
      return asEntry ||
        when (filter.source) {
          FilterSource.Calendar -> calendarId == filter.calendarId || (course != null && course in filter.groups)
          FilterSource.Group -> course != null && course == filter.group
          FilterSource.Personal -> shift
          FilterSource.Custom -> false
        }
    }
    if (item != null) return matches(filter, item, filters, standIns)
    return asEntry || (filter.source == FilterSource.Personal && shift)
  }
}

/**
 * The filters as the database holds them, in order: each calendar with its course groups under it, then Personal,
 * then the user's own. The calendars' filters are worked out from the calendars and their events each time, never
 * kept (plan 2.4). Groups count from [today] on.
 */
fun observeTodoFilters(db: WaypointDatabase, today: LocalDate): Flow<List<TodoFilter>> =
  combine(db.todoFilters().observeActive(), db.calendars().observeActive(), db.calendars().observeGroups(today.toString())) { stored, calendars, groups ->
    val calendarFilters = TodoFilters.calendarFilters(calendars.map { FilterCalendar(it.id, it.name, it.position) }, groups)
    TodoFilters.ordered(stored.mapNotNull { it.toFilter() } + calendarFilters)
  }

/** What making a filter did: the filter, or why it wasn't made. */
data class FilterMade(val filter: TodoFilter?, val problem: String? = null)

/**
 * Making, removing and filing into To do's filters, for both phones. Personal is made the first time it's needed, as
 * on the PC. [clock] is the phone's local time.
 */
class FilterStore(private val db: WaypointDatabase, private val clock: () -> LocalDateTime) {
  private val filters = db.todoFilters()

  /** The filters in order ([observeTodoFilters]), their groups counted from today on. */
  fun observe(): Flow<List<TodoFilter>> = observeTodoFilters(db, clock().date)

  /** Each typed item that stands in for a calendar event, by item id, so it shows under that calendar. */
  fun observeStandIns(): Flow<Map<Long, StandIn>> = db.calendars().observeStandIns().map(TodoFilters::standIns)

  /** Makes Personal if it isn't there yet. */
  suspend fun ensurePersonal() {
    write {
      if (filters.active().none { it.source == FilterSource.Personal.name }) {
        filters.insert(TodoFilterEntity(name = TodoFilters.PERSONAL, source = FilterSource.Personal.name, position = 0))
      }
    }
  }

  /** Adds a filter of the user's own, such as Work, after the others. */
  suspend fun create(name: String): FilterMade = write {
    val active = filters.active()
    TodoFilters.problem(name, active.mapNotNull { it.toFilter() })?.let { return@write FilterMade(null, it) }
    val position = (active.maxOfOrNull { it.position } ?: 0) + 1
    val id = filters.insert(TodoFilterEntity(name = name.trim(), source = FilterSource.Custom.name, position = position))
    FilterMade(TodoFilter(id, name.trim(), FilterSource.Custom, position))
  }

  /** Takes away one of the user's own. Its items show under Personal and keep their place, so [restore] puts it back. */
  suspend fun remove(id: Long): Boolean = filters.remove(id, StoredForms.storeMoment(clock())!!) > 0

  suspend fun restore(id: Long) = filters.restore(id)

  /** Files an item under one of the user's own filters, or back under Personal with null. */
  suspend fun file(itemId: Long, filterId: Long?): Boolean = filters.file(itemId, filterId) > 0

  private suspend fun <R> write(block: suspend () -> R): R = db.useWriterConnection { it.immediateTransaction { block() } }
}
