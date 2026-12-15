package io.github.dl4p1n.waypoint.lists

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ListEdit
import io.github.dl4p1n.waypoint.core.ListEntry
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ListEntity
import io.github.dl4p1n.waypoint.data.ListEntryEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.todo.DeletedTodo
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.datetime.LocalDateTime

/** An entry taken off its list, with what Undo needs: a Shopping item's delete, or nothing for a list entry. */
data class RemovedListEntry(val entry: ListEntry, val deletedItem: DeletedTodo? = null)

/** What a list add put on, and what it says. */
data class ListAdded(val list: String, val added: List<ListEntry>, val message: String)

/** What Start over says, and which entries were checked before it, for its Undo. */
data class ListStartedOver(val message: String, val wasChecked: List<Long>)

/**
 * The Lists page's writes on the shared database, each as one transaction, for a phone that uses the shared code
 * (the iPhone so far). They write exactly what the Android app's ListsRepository writes for the same action, so the
 * PC and Android read the result the same way after a sync. Shopping is the open Shopping items, so checking one off,
 * renaming it or deleting it goes through [TodoStore], with its History rows, as Android's goes through its
 * TodoRepository. The other lists are the lists and list_entries tables.
 *
 * [now] is the phone's local time, passed in so nothing here reads the clock on its own.
 */
class ListsStore(private val db: WaypointDatabase, private val now: () -> LocalDateTime) {
  private val dao = db.lists()
  private val todo = TodoStore(db, now)

  /** Every list, Shopping first even when it's empty, then the user's own in their order, open entries first. */
  fun observe(): Flow<List<ListOverview>> =
    combine(dao.observeLists(), dao.observeEntries(), dao.observeShopping()) { lists, entries, shopping ->
      val byList = entries.groupBy { it.listName }
      val others =
        lists.map { list ->
          ListOverview(list.name, byList[list.name].orEmpty().map { ListEntry(it.id, list.name, it.text, it.done) }.sortedBy { it.done }, list.id)
        }
      listOf(ListOverview(Lists.SHOPPING, shopping.map { ListEntry(it.id, Lists.SHOPPING, it.title) })) + others
    }

  /** Makes an empty list, or brings back a deleted one with that name. */
  suspend fun createList(name: String): ListEdit {
    val clean = Lists.cleanName(name)
    if (clean.isEmpty()) return ListEdit(clean, Lists.NEEDS_A_NAME)
    if (Lists.isShopping(clean)) return ListEdit(Lists.SHOPPING)
    return write { ListEdit(ensureList(clean).name) }
  }

  suspend fun renameList(name: String, newName: String): ListEdit {
    val clean = Lists.cleanName(newName)
    if (clean.isEmpty()) return ListEdit(name, Lists.NEEDS_A_NAME)
    if (Lists.isShopping(name) || Lists.isShopping(clean)) return ListEdit(name, Lists.SHOPPING_KEEPS_ITS_NAME)
    return write {
      val list = dao.findList(Lists.cleanName(name)) ?: return@write ListEdit(name)
      val taken = dao.findList(clean)
      if (taken != null && taken.id != list.id) return@write ListEdit(name, Lists.nameTaken(clean))
      dao.updateList(list.copy(name = clean))
      ListEdit(clean)
    }
  }

  /** Hides a list. Its entries stay stored, and making it again brings it back. False when there's no such list. */
  suspend fun deleteList(name: String): Boolean = write {
    val list = dao.findList(Lists.cleanName(name))?.takeIf { it.archivedAt == null } ?: return@write false
    dao.updateList(list.copy(archivedAt = stamp()))
    true
  }

  /** Saves the order the lists were dragged or moved into. Shopping always stays first, so it's skipped. */
  suspend fun orderLists(names: List<String>) {
    write { names.filterNot(Lists::isShopping).forEachIndexed { position, name -> dao.findList(name)?.let { dao.moveList(it.id, position) } } }
  }

  /** Saves a list's entries in the order they were dragged or moved into. Shopping keeps the order things were added. */
  suspend fun orderEntries(list: String, ids: List<Long>) {
    if (Lists.isShopping(list)) return
    write {
      val listId = dao.findList(Lists.cleanName(list))?.id ?: return@write
      ids.forEachIndexed { position, id -> dao.moveEntry(listId, id, position) }
    }
  }

  /** Adds one thing from the Add item box. Anything already checked off goes back on, and anything already there is left alone. */
  suspend fun addEntry(list: String, text: String) {
    val clean = text.trim()
    if (clean.isEmpty()) return
    val finished = entriesOf(list).firstOrNull { it.done && Lists.same(it.text, clean) }
    if (finished != null) setDone(finished, false) else addToList(list, listOf(clean))
  }

  /** Adds to a list, making it if it's new. Anything already on it is left alone. */
  suspend fun addToList(list: String, entries: List<String>): ListAdded {
    val clean = Lists.cleanName(list)
    if (Lists.isShopping(clean)) {
      val added = write {
        Lists.newEntries(entries, dao.shopping().map { it.title }).map { text ->
          ListEntry(db.items().insert(ItemEntity(kind = ItemKind.Shopping.name, title = text)), Lists.SHOPPING, text)
        }
      }
      return ListAdded(Lists.SHOPPING, added, Lists.added(Lists.SHOPPING, added.map { it.text }))
    }
    return write {
      val stored = ensureList(clean)
      val added =
        Lists.newEntries(entries, dao.entries(stored.id).map { it.text }).map { text ->
          ListEntry(dao.insertEntry(ListEntryEntity(listId = stored.id, text = text, addedAt = stamp())), stored.name, text)
        }
      ListAdded(stored.name, added, Lists.added(stored.name, added.map { it.text }))
    }
  }

  /** Checks or unchecks one entry. A Shopping item's check is its Done, which leaves the list and goes in History. */
  suspend fun setDone(entry: ListEntry, done: Boolean) {
    if (entry.onShopping) {
      if (done) todo.finish(entry.id) else todo.reopen(entry.id)
      return
    }
    write {
      val stored = dao.findEntry(entry.id)?.takeIf { it.removedAt == null && it.done != done } ?: return@write
      dao.updateEntry(stored.copy(done = done, doneAt = if (done) stamp() else null))
    }
  }

  suspend fun editEntry(entry: ListEntry, text: String) {
    val clean = text.trim()
    if (clean.isEmpty() || clean == entry.text) return
    if (entry.onShopping) {
      todo.rename(entry.id, clean)
      return
    }
    write { dao.findEntry(entry.id)?.let { dao.updateEntry(it.copy(text = clean)) } }
  }

  /** Takes an entry off. A list entry is kept out of sight rather than deleted, so Undo puts it back where it was. */
  suspend fun deleteEntry(entry: ListEntry): RemovedListEntry? {
    if (entry.onShopping) return todo.delete(entry.id)?.let { RemovedListEntry(entry, it) }
    return write {
      val stored = dao.findEntry(entry.id)?.takeIf { it.removedAt == null } ?: return@write null
      dao.updateEntry(stored.copy(removedAt = stamp()))
      RemovedListEntry(entry)
    }
  }

  suspend fun restoreEntry(removed: RemovedListEntry) {
    if (removed.deletedItem != null) {
      todo.undoDelete(removed.deletedItem)
      return
    }
    write { dao.findEntry(removed.entry.id)?.let { dao.updateEntry(it.copy(removedAt = null)) } }
  }

  /** Unchecks everything, so a routine or checklist can be run again, and says what to start with. */
  suspend fun startOver(list: String): ListStartedOver = write {
    val clean = Lists.cleanName(list)
    val stored = dao.findList(clean)?.takeIf { it.archivedAt == null } ?: return@write ListStartedOver("There's no list called $clean.", emptyList())
    val entries = dao.entries(stored.id)
    val wasChecked = entries.filter { it.done }
    for (entry in wasChecked) dao.updateEntry(entry.copy(done = false, doneAt = null))
    ListStartedOver(Lists.ready(stored.name, entries.firstOrNull()?.text), wasChecked.map { it.id })
  }

  /** Undo for Start over: checks again what was checked before it. An entry deleted since is left alone. */
  suspend fun undoStartOver(list: String, wasChecked: List<Long>) {
    if (wasChecked.isEmpty()) return
    write {
      val listId = dao.findList(Lists.cleanName(list))?.id ?: return@write
      for (id in wasChecked) {
        val entry = dao.findEntry(id)?.takeIf { it.listId == listId && it.removedAt == null && !it.done } ?: continue
        dao.updateEntry(entry.copy(done = true, doneAt = stamp()))
      }
    }
  }

  private suspend fun entriesOf(list: String): List<ListEntry> {
    if (Lists.isShopping(list)) return dao.shopping().map { ListEntry(it.id, Lists.SHOPPING, it.title) }
    val stored = dao.findList(Lists.cleanName(list))?.takeIf { it.archivedAt == null } ?: return emptyList()
    return dao.entries(stored.id).map { ListEntry(it.id, stored.name, it.text, it.done) }
  }

  /** The list with this name, made if it's new and brought back if it was deleted. Call it inside a transaction. */
  private suspend fun ensureList(name: String): ListEntity {
    val found = dao.findList(name)
    if (found == null) {
      val id = dao.insertList(ListEntity(name = name, createdAt = stamp()))
      return dao.findList(name) ?: ListEntity(id = id, name = name, createdAt = stamp())
    }
    if (found.archivedAt != null) dao.updateList(found.copy(archivedAt = null))
    return found.copy(archivedAt = null)
  }

  private fun stamp(): String = StoredForms.storeMoment(now())!!

  /** One write transaction; the DAO calls inside it share its connection. */
  private suspend fun <R> write(block: suspend () -> R): R = db.useWriterConnection { it.immediateTransaction { block() } }
}
