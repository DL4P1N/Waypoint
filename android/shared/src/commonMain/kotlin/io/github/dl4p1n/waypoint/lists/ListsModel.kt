package io.github.dl4p1n.waypoint.lists

import io.github.dl4p1n.waypoint.core.ListEdit
import io.github.dl4p1n.waypoint.core.ListEntry
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The Undo bar's line after a change: what happened, and Undo when it can be taken back. */
class ListsBar(val text: String, val undo: (suspend () -> Unit)? = null)

/** Everything the Lists page and an open list show. [lists] is null until it's been read. */
data class ListsState(val lists: List<ListOverview>? = null, val bar: ListsBar? = null) {
  val loaded: Boolean get() = lists != null

  /** Shopping, which is always there and always first. */
  val shopping: ListOverview? get() = lists?.firstOrNull { it.isShopping }

  /** The user's own lists, in their order. */
  val own: List<ListOverview> get() = lists.orEmpty().filterNot { it.isShopping }

  /** The list with this row id (Shopping is Lists.SHOPPING_ID), or null when it's gone. */
  fun list(id: Long): ListOverview? = lists?.firstOrNull { it.id == id }
}

/**
 * The Lists page's screen logic with no UI in it, shared by the Lists page and an open list, so a message such as
 * "Removed Packing" stays up for its Undo when the list closes. Each change and its words are the Android app's
 * ListsViewModel (and the PC's ListsView): a change with something to say puts up the bar, with Undo when it can be
 * taken back, and a change with nothing to say takes an earlier bar away, since its Undo may no longer fit. Work runs
 * in [scope], which the screen's owner keeps for as long as the screen lives; each action gives its Job.
 */
class ListsModel(private val store: ListsStore, private val scope: CoroutineScope) {
  private val bar = MutableStateFlow<ListsBar?>(null)

  val state: StateFlow<ListsState> =
    combine(store.observe(), bar) { lists, bar -> ListsState(lists, bar) }.stateIn(scope, SharingStarted.Eagerly, ListsState())

  /** Makes a list. Gives the name it ended with, or why it couldn't, for the name box to say. */
  suspend fun createList(name: String): ListEdit = store.createList(name).also { if (it.problem == null) changed() }

  /** Renames a list, with Undo to put the old name back. Gives why it couldn't, for the name box to say. */
  suspend fun renameList(name: String, newName: String): ListEdit {
    val renamed = store.renameList(name, newName)
    if (renamed.problem == null && renamed.name != name) say(Lists.renamed(renamed.name)) { store.renameList(renamed.name, name) }
    return renamed
  }

  /** The row id of the list with this name once it shows up, such as one just made, to open it. */
  suspend fun idOf(name: String): Long = state.mapNotNull { state -> state.lists?.firstOrNull { Lists.same(it.name, name) }?.id }.first()

  /** Deletes a list, with Undo to bring it back. */
  fun deleteList(name: String): Job = scope.launch { if (store.deleteList(name)) say(Lists.removed(name)) { store.createList(name) } }

  /** Move up or Move down from a list's menu. Shopping stays first. */
  fun moveList(name: String, by: Int): Job? {
    val names = state.value.own.map { it.name }
    val order = Lists.moved(names, names.indexOf(name), by) ?: return null
    return orderLists(order)
  }

  fun orderLists(names: List<String>): Job =
    scope.launch {
      changed()
      store.orderLists(names)
    }

  /** Adds from a list's Add item box. False for a blank line, which leaves the box as it is. */
  fun add(list: String, text: String): Boolean {
    if (text.isBlank()) return false
    scope.launch {
      changed()
      store.addEntry(list, text)
    }
    return true
  }

  /** A Shopping check leaves the list, so it says so with a way back. A check on any other list stays in place. */
  fun setDone(entry: ListEntry, done: Boolean): Job =
    scope.launch {
      store.setDone(entry, done)
      if (done && entry.onShopping) say(Lists.checkedOff(entry.text)) { store.setDone(entry, false) } else changed()
    }

  fun edit(entry: ListEntry, text: String): Job? {
    if (text.isBlank() || text.trim() == entry.text) return null
    return scope.launch {
      changed()
      store.editEntry(entry, text)
    }
  }

  fun delete(entry: ListEntry): Job =
    scope.launch { store.deleteEntry(entry)?.let { removed -> say(Lists.deleted(entry.text)) { store.restoreEntry(removed) } } }

  /** Unchecks the whole list and says where to begin, with an Undo that checks again what was checked. */
  fun startOver(list: String): Job =
    scope.launch {
      val started = store.startOver(list)
      say(started.message, if (started.wasChecked.isEmpty()) null else ({ store.undoStartOver(list, started.wasChecked) }))
    }

  /** Move up or Move down from an entry's menu. Open entries stay above the checked ones. */
  fun moveEntry(list: ListOverview, entry: ListEntry, by: Int): Job? {
    val order = Lists.moved(list.entries, list.entries.indexOfFirst { it.id == entry.id }, by) { a, b -> a.done == b.done } ?: return null
    return orderEntries(list.name, order.map { it.id })
  }

  fun orderEntries(list: String, ids: List<Long>): Job =
    scope.launch {
      changed()
      store.orderEntries(list, ids)
    }

  /** The bar's Undo: takes back the change it was about, once. */
  fun undo(): Job? {
    val shown = bar.value ?: return null
    clear(shown)
    val undo = shown.undo ?: return null
    return scope.launch { undo() }
  }

  /** The bar went away (✕, or it timed out): it's done with, unless a newer one has taken its place. */
  fun clear(shown: ListsBar) {
    bar.compareAndSet(shown, null)
  }

  private fun changed() {
    bar.value = null
  }

  private fun say(text: String, undo: (suspend () -> Unit)? = null) {
    bar.value = ListsBar(text, undo)
  }
}
