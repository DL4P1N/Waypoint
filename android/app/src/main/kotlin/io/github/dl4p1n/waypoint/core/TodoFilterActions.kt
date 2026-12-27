package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.filters.FiledRow
import io.github.dl4p1n.waypoint.filters.StandIn
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters

/*
 * To do's own filter work on Android's Item rows, beside the shared TodoFilters (filters/TodoFilters.kt in the shared
 * module), which decides which filters there are and what each lets through, with the words, the search and the
 * counts: these only say what an Item is. Written as extensions so they read as TodoFilters.counts(...) and so on.
 */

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
fun TodoFilters.matchesSearch(search: String, item: Item, steps: List<Item> = emptyList()): Boolean = matchesSearch(search, listOf(item.title) + steps.map { it.title })

/** How many open rows (not steps) each filter holds. */
fun TodoFilters.counts(filters: List<TodoFilter>, items: List<Item>, standIns: Map<Long, StandIn> = emptyMap()): Map<Long, Int> =
  counts(filters, items.filter { !it.done && !it.canceled && it.parentItemId == null }.map { FiledRow(it.id, it.filterId, it.calendarId, it.course) }, standIns)

/**
 * The filters an item could move to: Personal and the user's own, but not the one it's in, so Personal only when
 * it's in one of its own. Calendars and groups are never offered.
 */
fun TodoFilters.moveChoices(item: Item, filters: List<TodoFilter>): List<TodoFilter> = moveChoices(item.filterId, filters)

/** Whether the menu offers Move to filter: a top row, when there's a filter of the user's own to put it in. */
fun TodoFilters.canMove(item: Item, filters: List<TodoFilter>): Boolean = canMove(item.parentItemId != null, item.done, filters)
