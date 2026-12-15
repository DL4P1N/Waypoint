package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.filters.FilterSource
import io.github.dl4p1n.waypoint.filters.StandIn
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters

/*
 * To do's own filter work on Android's Item rows, beside the shared TodoFilters (filters/TodoFilters.kt in the shared
 * module), which decides which filters there are and what each lets through: the words, the search, the counts, and
 * making, moving and removing filters. Written as extensions so they read as TodoFilters.counts(...) and so on.
 */

val TodoFilters.NEW_FILTER: String get() = "New filter"
val TodoFilters.NAME_HINT: String get() = "Filter name, such as Work"
val TodoFilters.ADD: String get() = "Add"
val TodoFilters.REMOVE_FILTER: String get() = "Remove filter"
val TodoFilters.SEARCH_HINT: String get() = "Search to do"

/** The filter a typed item is in. One filed under a filter that's since been removed shows under Personal. */
fun TodoFilters.placeOf(item: Item, filters: List<TodoFilter>): TodoFilter? = placeOf(item.filterId, filters)

/**
 * A null filter is All. A calendar filter holds its calendar's events and everything in the groups under it; a group
 * filter anything whose short course is that group. Calendar events aren't under Personal: they're under their
 * calendar, and so is a typed item that stands in for one ([standIns], by item id), with the event's group when it
 * has no course of its own. Personal holds typed items not in a group, a calendar or one of the user's own.
 */
fun TodoFilters.matches(filter: TodoFilter?, item: Item, filters: List<TodoFilter>, standIns: Map<Long, StandIn> = emptyMap()): Boolean =
  matches(filter, item.id, item.filterId, item.calendarId, item.course, filters, standIns)

/** Every word typed has to be in the title or a step's title, in any order, ignoring case. */
fun TodoFilters.matchesSearch(search: String, item: Item, steps: List<Item> = emptyList()): Boolean {
  val words = search.split(' ').map { it.trim() }.filter { it.isNotEmpty() }
  if (words.isEmpty()) return true
  val text = (listOf(item.title) + steps.map { it.title }).joinToString(" ")
  return words.all { text.contains(it, ignoreCase = true) }
}

/** "Personal  ·  10", counting its open rows, or just the name when it has none. */
fun TodoFilters.label(filter: TodoFilter, count: Int): String = if (count > 0) "${filter.name}  ·  $count" else filter.name

/** How many open rows (not steps) each filter holds. */
fun TodoFilters.counts(filters: List<TodoFilter>, items: List<Item>, standIns: Map<Long, StandIn> = emptyMap()): Map<Long, Int> {
  val open = items.filter { !it.done && !it.canceled && it.parentItemId == null }
  return filters.associate { filter -> filter.id to open.count { matches(filter, it, filters, standIns) } }
}

/** What's wrong with a new filter's name, or null when it can be made. A calendar's or group's name is taken too. */
fun TodoFilters.problem(name: String, filters: List<TodoFilter>): String? {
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
fun TodoFilters.moveChoices(item: Item, filters: List<TodoFilter>): List<TodoFilter> {
  val current = placeOf(item, filters)
  return ordered(filters).filter { it.source.stored && it.id != current?.id }
}

/** Whether the menu offers Move to filter: a top row, when there's a filter of the user's own to put it in. */
fun TodoFilters.canMove(item: Item, filters: List<TodoFilter>): Boolean = item.parentItemId == null && !item.done && filters.any { it.source == FilterSource.Custom }

fun TodoFilters.removed(filter: TodoFilter, personal: String = TodoFilters.PERSONAL) = "Removed ${filter.name}. Its items are under $personal now."

fun TodoFilters.moved(title: String, filter: TodoFilter) = "Moved $title to ${filter.name}"
