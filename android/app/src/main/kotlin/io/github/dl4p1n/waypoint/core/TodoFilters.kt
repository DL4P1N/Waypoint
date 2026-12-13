package io.github.dl4p1n.waypoint.core

/**
 * Where a To do filter came from. Personal and Custom (the user's own) are kept in todo_filters. Calendar and Group are
 * worked out when read (docs/general-calendar-plan.md 2.4): one per calendar, in Settings -> Schedule order, with the
 * course groups found in its events nested under it. The phone keeps no Group rows of its own.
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
 * One entry in To do's filters. Personal holds the typed items not filed under one of the user's own. A Calendar
 * filter has its calendar's id in [calendarId] and the codes of the groups nested under it in [groups]; a Group filter
 * has its code in [group] and the calendar it's nested under in [calendarId].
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

/** A course group found in one of a calendar's shown events from today on, as the calendar wrote it ("CS 220 - Fall"). */
data class CalendarGroup(val calendarId: Long, val group: String)

/**
 * The calendar event a typed item stands in for (plan 2.5): its calendar and its group as the calendar wrote it, so
 * the item shows under that calendar and group rather than Personal.
 */
data class StandIn(val calendarId: Long, val group: String?)

/** One auto match as read: the typed item, the event's calendar and group, and the calendar's place in the list. */
data class StandInRow(val itemId: Long, val calendarId: Long, val group: String?, val position: Int)

/** Which To do rows a filter and the search let through, ported from the PC's ToDoFilters. Steps go with their parent. */
object TodoFilters {
  const val PERSONAL = "Personal"
  const val ALL = "All"
  const val NEW_FILTER = "New filter"
  const val NAME_HINT = "Filter name, such as Work"
  const val ADD = "Add"
  const val REMOVE_FILTER = "Remove filter"
  const val SEARCH_HINT = "Search to do"

  private val courseCode = Regex("^[A-Z]+ \\d{3,4}")

  /** "CS 220" from "CS 220 - Fall 2026", as the PC's ItemGroups.ShortCourse. Anything else stays as it is. */
  fun shortCourse(group: String): String {
    val clean = group.trim()
    return courseCode.find(clean)?.value ?: clean
  }

  /** A calendar filter's id: the calendar's id made negative, so it's never taken for a stored filter. */
  fun calendarFilterId(calendarId: Long): Long = -calendarId

  /** A group filter's id, the same each time for the same code, so the one picked last can be remembered. */
  fun groupFilterId(group: String): Long = -(1L shl 40) - (group.hashCode().toLong() and 0xFFFFFFFFL)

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
      .forEach { home.putIfAbsent(shortCourse(it.group), it.calendarId) }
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
  fun placeOf(item: Item, filters: List<TodoFilter>): TodoFilter? {
    val own = item.filterId?.let { id -> filters.firstOrNull { it.id == id && it.source == FilterSource.Custom } }
    return own ?: filters.firstOrNull { it.source == FilterSource.Personal }
  }

  /**
   * A null filter is All. A calendar filter holds its calendar's events and everything in the groups under it; a group
   * filter anything whose short course is that group. Calendar events aren't under Personal: they're under their
   * calendar, and so is a typed item that stands in for one ([standIns], by item id), with the event's group when it
   * has no course of its own. Personal holds typed items not in a group, a calendar or one of the user's own.
   */
  fun matches(filter: TodoFilter?, item: Item, filters: List<TodoFilter>, standIns: Map<Long, StandIn> = emptyMap()): Boolean {
    if (filter == null) return true
    val standIn = if (item.calendarId == null) standIns[item.id] else null
    val course = (item.course?.takeIf { it.isNotBlank() } ?: standIn?.group?.takeIf { it.isNotBlank() })?.let(::shortCourse)
    return when (filter.source) {
      FilterSource.Calendar ->
        (item.calendarId != null && item.calendarId == filter.calendarId) || (standIn != null && standIn.calendarId == filter.calendarId) || (course != null && course in filter.groups)
      FilterSource.Group -> course != null && course == filter.group
      FilterSource.Personal -> item.calendarId == null && standIn == null && course == null && customOf(item, filters) == null
      FilterSource.Custom -> item.calendarId == null && customOf(item, filters) == filter.id
    }
  }

  /** Each typed item's stand-in: the event in the calendar first in the list, from [rows] in any order. */
  fun standIns(rows: List<StandInRow>): Map<Long, StandIn> =
    rows.sortedWith(compareBy<StandInRow> { it.position }.thenBy { it.calendarId }).groupBy { it.itemId }.mapValues { (_, found) -> found.first().let { StandIn(it.calendarId, it.group) } }

  private fun customOf(item: Item, filters: List<TodoFilter>): Long? =
    item.filterId?.takeIf { id -> filters.any { it.id == id && it.source == FilterSource.Custom } }

  /**
   * Whether a Week block or strip entry shows under [filter]. A calendar event has its calendar in [calendarId] and its
   * group in [group]; a typed item comes as [item]. [regular] is the regular schedule and [shift] a work shift: with
   * typed items they're what Personal shows.
   */
  fun showsOnWeek(
    filter: TodoFilter?,
    filters: List<TodoFilter>,
    item: Item?,
    calendarId: Long?,
    group: String?,
    regular: Boolean = false,
    shift: Boolean = false,
    standIns: Map<Long, StandIn> = emptyMap(),
  ): Boolean {
    if (filter == null) return true
    if (calendarId != null) {
      val course = group?.takeIf { it.isNotBlank() }?.let(::shortCourse)
      return when (filter.source) {
        FilterSource.Calendar -> calendarId == filter.calendarId || (course != null && course in filter.groups)
        FilterSource.Group -> course != null && course == filter.group
        FilterSource.Personal -> shift
        FilterSource.Custom -> false
      }
    }
    if (item != null) return matches(filter, item, filters, standIns)
    return filter.source == FilterSource.Personal && (regular || shift)
  }

  /** Every word typed has to be in the title or a step's title, in any order, ignoring case. */
  fun matchesSearch(search: String, item: Item, steps: List<Item> = emptyList()): Boolean {
    val words = search.split(' ').map { it.trim() }.filter { it.isNotEmpty() }
    if (words.isEmpty()) return true
    val text = (listOf(item.title) + steps.map { it.title }).joinToString(" ")
    return words.all { text.contains(it, ignoreCase = true) }
  }

  /** "Personal  ·  10", counting its open rows, or just the name when it has none. */
  fun label(filter: TodoFilter, count: Int): String = if (count > 0) "${filter.name}  ·  $count" else filter.name

  /** How many open rows (not steps) each filter holds. */
  fun counts(filters: List<TodoFilter>, items: List<Item>, standIns: Map<Long, StandIn> = emptyMap()): Map<Long, Int> {
    val open = items.filter { !it.done && !it.canceled && it.parentItemId == null }
    return filters.associate { filter -> filter.id to open.count { matches(filter, it, filters, standIns) } }
  }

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
   * The filters an item could move to: Personal and the user's own, but not the one it's in, so Personal only when
   * it's in one of its own. Calendars and groups are never offered.
   */
  fun moveChoices(item: Item, filters: List<TodoFilter>): List<TodoFilter> {
    val current = placeOf(item, filters)
    return ordered(filters).filter { it.source.stored && it.id != current?.id }
  }

  /** Whether the menu offers Move to filter: a top row, when there's a filter of the user's own to put it in. */
  fun canMove(item: Item, filters: List<TodoFilter>): Boolean =
    item.parentItemId == null && !item.done && filters.any { it.source == FilterSource.Custom }

  fun removed(filter: TodoFilter, personal: String = PERSONAL) = "Removed ${filter.name}. Its items are under $personal now."

  fun moved(title: String, filter: TodoFilter) = "Moved $title to ${filter.name}"
}
