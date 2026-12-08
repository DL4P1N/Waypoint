package io.github.dl4p1n.waypoint.ui.lists

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.ListEdit
import io.github.dl4p1n.waypoint.core.ListEntry
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.data.ListsRepository
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A line for the Undo bar, with Undo when the change can be taken back. */
class ListMessage(val text: String, val undo: (suspend () -> Unit)? = null) {
  val id: Long = ids.incrementAndGet()

  private companion object {
    val ids = AtomicLong()
  }
}

/**
 * The Lists page and an open list share this, so a message such as "Removed Packing" stays up for its Undo when the
 * list closes and the Lists page shows again. Each change is the PC's (ListsView.xaml.cs), with the same words.
 */
class ListsViewModel(private val repo: ListsRepository) : ViewModel() {
  /** Every list, Shopping first. Null until it's been read. */
  val lists: StateFlow<List<ListOverview>?> = repo.observeOverview().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  private val _message = MutableStateFlow<ListMessage?>(null)

  /** What the bar shows. It stays until it's closed, timed out or replaced, whichever screen is showing. */
  val message: StateFlow<ListMessage?> = _message.asStateFlow()

  fun say(message: ListMessage) {
    _message.value = message
  }

  /** The bar went away: the message is done with, unless a newer one has taken its place. */
  fun clear(message: ListMessage) {
    _message.compareAndSet(message, null)
  }

  fun undo(message: ListMessage) {
    clear(message)
    val undo = message.undo ?: return
    viewModelScope.launch { undo() }
  }

  /** A change with nothing to say takes away an earlier message, whose Undo may no longer fit, as on the PC. */
  private fun changed() {
    _message.value = null
  }

  suspend fun createList(name: String): ListEdit = repo.createList(name).also { if (it.problem == null) changed() }

  /** Renames a list, with Undo to put the old name back. Gives why it couldn't, for the dialog to say. */
  suspend fun renameList(name: String, newName: String): ListEdit {
    val renamed = repo.renameList(name, newName)
    if (renamed.problem == null && renamed.name != name) say(ListMessage(Lists.renamed(renamed.name)) { repo.renameList(renamed.name, name) })
    return renamed
  }

  /** Deletes a list, with Undo to bring it back. */
  fun deleteList(name: String) =
    viewModelScope.launch { if (repo.deleteList(name)) say(ListMessage(Lists.removed(name)) { repo.createList(name) }) }

  /** Move up or Move down from a list's menu. Shopping stays first. */
  fun moveList(name: String, by: Int) {
    val names = lists.value.orEmpty().filterNot { it.isShopping }.map { it.name }
    val order = Lists.moved(names, names.indexOf(name), by) ?: return
    orderLists(order)
  }

  fun orderLists(names: List<String>) =
    viewModelScope.launch {
      changed()
      repo.orderLists(names)
    }

  fun add(list: String, text: String) =
    viewModelScope.launch {
      changed()
      repo.addEntry(list, text)
    }

  /** A Shopping check leaves the list, so it says so with a way back. A check on any other list stays in place. */
  fun setDone(entry: ListEntry, done: Boolean) =
    viewModelScope.launch {
      repo.setDone(entry, done)
      if (done && entry.onShopping) say(ListMessage(Lists.checkedOff(entry.text)) { repo.setDone(entry, false) }) else changed()
    }

  fun edit(entry: ListEntry, text: String) {
    if (text.isBlank() || text.trim() == entry.text) return
    viewModelScope.launch {
      changed()
      repo.editEntry(entry, text)
    }
  }

  fun delete(entry: ListEntry) =
    viewModelScope.launch { repo.deleteEntry(entry)?.let { removed -> say(ListMessage(Lists.deleted(entry.text)) { repo.restoreEntry(removed) }) } }

  /** Unchecks the whole list and says where to begin, with an Undo that checks again what was checked. */
  fun startOver(list: String) =
    viewModelScope.launch {
      val started = repo.startOver(list)
      say(ListMessage(started.message, if (started.wasChecked.isEmpty()) null else ({ repo.undoStartOver(list, started.wasChecked) })))
    }

  /** Move up or Move down from an entry's menu. Open entries stay above the checked ones. */
  fun moveEntry(list: ListOverview, entry: ListEntry, by: Int) {
    val order = Lists.moved(list.entries, list.entries.indexOfFirst { it.id == entry.id }, by) { a, b -> a.done == b.done } ?: return
    orderEntries(list.name, order.map { it.id })
  }

  fun orderEntries(list: String, ids: List<Long>) =
    viewModelScope.launch {
      changed()
      repo.orderEntries(list, ids)
    }
}
