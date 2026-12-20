package io.github.dl4p1n.waypoint.core

/**
 * One thing on a list. On Shopping it's an open Shopping item, and [id] is the item's id; on any other list it's a
 * list entry, and [id] is the entry's. [list] is the list's name, so the two can be told apart.
 */
data class ListEntry(val id: Long, val list: String, val text: String, val done: Boolean = false) {
  val onShopping: Boolean get() = list == Lists.SHOPPING
}

/**
 * A list and what's on it, open entries first, then the checked ones, each in their own order. [id] is the list's
 * row, which stays the same through a rename; Shopping's is [Lists.SHOPPING_ID].
 */
data class ListOverview(val name: String, val entries: List<ListEntry>, val id: Long = Lists.SHOPPING_ID) {
  val openCount: Int get() = entries.count { !it.done }

  val isShopping: Boolean get() = name == Lists.SHOPPING

  /** Shopping drops what's checked, so only the other lists can be run again. */
  val canStartOver: Boolean get() = !isShopping && entries.any { it.done }
}

/**
 * A list's name and how much is left, for another page to show, such as Notes: "Packing  ·  2 left", or just
 * "Packing" when it's empty. The same words as the PC's Notes column.
 */
data class ListSummary(val name: String, val openCount: Int, val total: Int, val id: Long = Lists.SHOPPING_ID) {
  val label: String get() = Lists.summaryLabel(name, openCount, total)

  companion object {
    fun of(list: ListOverview) = ListSummary(list.name, list.openCount, list.entries.size, list.id)
  }
}

/** What a create or rename did: the name it ended with, or why it didn't happen. */
data class ListEdit(val name: String, val problem: String? = null)

/** The rules and words of the Lists page, ported from the PC (WaypointDatabase.Lists.cs and ListsView). */
object Lists {
  /** The shopping list is the open Shopping items, so those keep their undo and history, as on the PC. */
  const val SHOPPING = "Shopping"

  /** Shopping has no row in the lists table, so it goes by 0. */
  const val SHOPPING_ID = 0L

  const val NEW_LIST = "New list"
  const val NEW_LIST_HINT = "List name, such as Packing"
  const val LIST_NAME = "List name"
  const val ADD = "Add"
  const val ADD_ITEM = "Add item"
  const val START_OVER = "Start over"
  const val START_OVER_TIP = "Uncheck everything on this list to run it again"
  const val LIST_OPTIONS = "List options"
  const val RENAME = "Rename"
  const val DELETE_LIST = "Delete list"
  const val MOVE_UP = "Move up"
  const val MOVE_DOWN = "Move down"
  const val DELETE = "Delete"
  const val CANCEL = "Cancel"
  const val NEEDS_A_NAME = "A list needs a name."
  const val SHOPPING_KEEPS_ITS_NAME = "Shopping keeps its name, and nothing else can use it."

  fun nameTaken(name: String) = "The name $name is already used."

  fun noList(name: String) = "There's no list called $name."

  /**
   * What a deleted list is called once another list takes its name. It ends in its sync uid, the same on every device and
   * as the PC writes it, so no two deleted lists ever join over it.
   */
  fun deletedName(name: String, uid: String) = "$name (deleted ${uid.takeLast(8)})"

  fun checkedOff(text: String) = "Checked off $text"

  fun backOn(text: String, list: String) = "$text is back on $list"

  fun deleted(text: String) = "Deleted $text"

  fun removed(name: String) = "Removed $name"

  /** The PC's rename reply ("Renamed to ..."), for the phone's Undo of a list rename. */
  fun renamed(name: String) = "Renamed to $name"

  /** Start over's reply: where to begin once everything is unchecked. */
  fun ready(name: String, first: String?) = if (first != null) "$name is ready. Start with: $first" else "$name is empty."

  /**
   * What a list add says: "Added sunscreen, a hat to Packing", "eggs is back on Costco" for what was checked off, both,
   * or that nothing was new.
   */
  fun added(list: String, added: List<String>, back: List<String> = emptyList()): String {
    val said =
      listOfNotNull(
        if (added.isNotEmpty()) "Added ${added.joinToString(", ")} to $list" else null,
        if (back.isNotEmpty()) "${back.joinToString(", ")} ${if (back.size == 1) "is" else "are"} back on $list" else null,
      )
    return if (said.isEmpty()) "$list is ready" else said.joinToString(". ")
  }

  /** What a "buy" capture says, as the PC's capture reply does: "Added milk and eggs to Shopping". */
  fun addedToShopping(added: List<String>) = if (added.isNotEmpty()) "Added ${joinNames(added)} to $SHOPPING" else "$SHOPPING is ready"

  /**
   * What an empty list says. The PC points at its Ask box; the phone's is the To do box, which takes the same
   * "add milk to shopping".
   */
  fun emptyText(list: String): String =
    "Nothing on this list yet. Type below to add something, or type \"add ${if (list == SHOPPING) "milk" else "something"} to ${list.lowercase()}\" on To do."

  fun summaryLabel(name: String, openCount: Int, total: Int): String = if (total == 0) name else "$name  ·  $openCount left"

  /** "my packing list" and "packing" are the same list. */
  fun cleanName(name: String): String {
    var clean = name.trim()
    for (prefix in listOf("my ", "the ")) {
      if (clean.startsWith(prefix, ignoreCase = true)) clean = clean.substring(prefix.length)
    }
    return if (clean.endsWith(" list", ignoreCase = true)) clean.dropLast(5).trimEnd() else clean
  }

  fun isShopping(name: String): Boolean = cleanName(name).equals(SHOPPING, ignoreCase = true)

  fun same(a: String, b: String): Boolean = a.trim().equals(b.trim(), ignoreCase = true)

  /** The entries a list add takes: trimmed, with nothing empty, and nothing already on the list or said twice. */
  fun newEntries(entries: List<String>, existing: List<String>): List<String> {
    val seen = existing.mapTo(HashSet()) { it.lowercase() }
    return entries.map { it.trim() }.filter { it.isNotEmpty() && seen.add(it.lowercase()) }
  }

  /**
   * The order after moving one row by [by] places (-1 up, 1 down), or null when it can't go that way. A row only
   * moves among rows like it ([sameGroup]), so open entries stay above the checked ones, as the PC shows them.
   */
  fun <T> moved(rows: List<T>, index: Int, by: Int, sameGroup: (T, T) -> Boolean = { _, _ -> true }): List<T>? {
    val target = index + by
    if (index !in rows.indices || target !in rows.indices || !sameGroup(rows[index], rows[target])) return null
    return rows.toMutableList().apply { add(target, removeAt(index)) }
  }

  /** "milk", "milk and eggs", "milk, eggs, and bread", as the PC's replies join names. */
  fun joinNames(names: List<String>): String =
    when (names.size) {
      0 -> ""
      1 -> names[0]
      2 -> "${names[0]} and ${names[1]}"
      else -> names.dropLast(1).joinToString(", ") + ", and " + names.last()
    }
}
