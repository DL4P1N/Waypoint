package io.github.dl4p1n.waypoint.lists

import io.github.dl4p1n.waypoint.core.Lists
import kotlinx.coroutines.flow.first

/**
 * A few made-up lists for a test launch's screenshots (the iPhone's -waypointListsDemo launch argument): Shopping
 * with three things, Packing with one checked off (so Start over shows), another list, and an empty one. Nothing
 * here is anyone's real data.
 */
object ListsDemo {
  const val PACKING = "Packing"

  /** What's checked off on Packing. */
  const val CHECKED = "Phone charger"

  val lists: List<Pair<String, List<String>>> =
    listOf(
      Lists.SHOPPING to listOf("Oat milk", "Bananas", "Coffee filters"),
      PACKING to listOf(CHECKED, "Rain jacket", "Hiking boots", "Sunscreen"),
      "Books to read" to listOf("The Hobbit", "Project Hail Mary"),
      "Gift ideas" to emptyList(),
    )

  suspend fun putIn(store: ListsStore) {
    for ((name, entries) in lists) {
      if (entries.isEmpty()) store.createList(name) else store.addToList(name, entries)
    }
    // Lists never moved come by name, so put them in the order above.
    store.orderLists(lists.map { it.first })
    val packing = store.observe().first().firstOrNull { it.name == PACKING } ?: return
    packing.entries.firstOrNull { it.text == CHECKED }?.let { store.setDone(it, true) }
  }
}
