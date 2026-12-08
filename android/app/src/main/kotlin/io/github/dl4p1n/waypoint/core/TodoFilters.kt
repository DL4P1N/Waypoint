package io.github.dl4p1n.waypoint.core

/**
 * Where a To do filter came from. The PC also has one per class; classes are being redesigned, so the phone has only
 * Personal and the user's own.
 */
enum class FilterSource {
  Personal,
  Custom,
}

/** One entry in To do's filters. Personal holds everything not filed under one of the user's own. */
data class TodoFilter(val id: Long, val name: String, val source: FilterSource, val position: Int = 0)

/** Which To do rows a filter and the search let through, ported from the PC's ToDoFilters. Steps go with their parent. */
object TodoFilters {
  const val PERSONAL = "Personal"
  const val ALL = "All"
  const val NEW_FILTER = "New filter"
  const val NAME_HINT = "Filter name, such as Work"
  const val ADD = "Add"
  const val REMOVE_FILTER = "Remove filter"
  const val SEARCH_HINT = "Search to do"

  /** Personal first, then the user's own in the order they were made. */
  fun ordered(filters: List<TodoFilter>): List<TodoFilter> = filters.sortedWith(compareBy<TodoFilter> { it.source }.thenBy { it.position }.thenBy { it.id })

  /** The filter an item is in. One filed under a filter that's since been removed shows under Personal. */
  fun placeOf(item: Item, filters: List<TodoFilter>): TodoFilter? {
    val own = item.filterId?.let { id -> filters.firstOrNull { it.id == id && it.source == FilterSource.Custom } }
    return own ?: filters.firstOrNull { it.source == FilterSource.Personal }
  }

  /** A null filter is All. */
  fun matches(filter: TodoFilter?, item: Item, filters: List<TodoFilter>): Boolean {
    if (filter == null) return true
    val custom = item.filterId?.takeIf { id -> filters.any { it.id == id && it.source == FilterSource.Custom } }
    return when (filter.source) {
      FilterSource.Personal -> custom == null
      FilterSource.Custom -> custom == filter.id
    }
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
  fun counts(filters: List<TodoFilter>, items: List<Item>): Map<Long, Int> {
    val open = items.filter { !it.done && !it.canceled && it.parentItemId == null }
    return filters.associate { filter -> filter.id to open.count { matches(filter, it, filters) } }
  }

  /** What's wrong with a new filter's name, or null when it can be made. */
  fun problem(name: String, filters: List<TodoFilter>): String? {
    val clean = name.trim()
    return when {
      clean.isEmpty() -> "A filter needs a name."
      filters.any { it.name.equals(clean, ignoreCase = true) } -> "The name $clean is already used."
      else -> null
    }
  }

  /** The filters an item could move to: every one but the one it's in, with Personal only when it's in one of its own. */
  fun moveChoices(item: Item, filters: List<TodoFilter>): List<TodoFilter> {
    val current = placeOf(item, filters)
    return ordered(filters).filter { it.id != current?.id }
  }

  /** Whether the menu offers Move to filter: a top row, when there's a filter of the user's own to put it in. */
  fun canMove(item: Item, filters: List<TodoFilter>): Boolean =
    item.parentItemId == null && !item.done && filters.any { it.source == FilterSource.Custom }

  fun removed(filter: TodoFilter, personal: String = PERSONAL) = "Removed ${filter.name}. Its items are under $personal now."

  fun moved(title: String, filter: TodoFilter) = "Moved $title to ${filter.name}"
}
