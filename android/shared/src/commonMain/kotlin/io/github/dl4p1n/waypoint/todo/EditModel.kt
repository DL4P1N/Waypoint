package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.capture.CaptureWords
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.doses.Doses
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/** What the add and edit form shows. */
data class EditState(
  val draft: ItemDraft = ItemDraft(ItemKind.Task, "", null),
  /** The item as it was opened, or null for a new one. */
  val original: ItemEntity? = null,
  val loaded: Boolean = false,
  val problem: String? = null,
  /** Set while a save, or one of the menu's changes, is being written, so a second tap doesn't do it twice. */
  val saving: Boolean = false,
) {
  val isNew: Boolean get() = original == null

  /** Only a saved item that isn't a step itself can have steps added. */
  val canHaveSteps: Boolean get() = original != null && original.parentItemId == null && !original.done

  /** Whether the item could have reminders to stop, so the menu only offers it where it means something. */
  val mayHaveReminders: Boolean
    get() =
      original != null && !original.done &&
        (original.repeatMinutes != null ||
          original.remindBefore != null ||
          (original.dueDate != null && original.itemKind.let { it == ItemKind.Reminder || it == ItemKind.Exam }))
}

/**
 * The add and edit form's logic with no UI in it, as the Android app's EditViewModel: the draft, its steps, Save, and
 * the form's own menu (Done or Reopen, Stop reminders, Delete). [TodoModel.openEdit] makes one. Each change is said on
 * To do's bar with Undo ([say]) and closes the form ([onClose]). Work runs in [scope], the app's, so a save finishes
 * even when the screen is gone. A new item ([itemId] 0) starts as a task with no date, as on the PC.
 */
class EditModel
internal constructor(
  private val store: TodoStore,
  private val todo: TodoModel,
  private val scope: CoroutineScope,
  val itemId: Long,
  private val onClose: (EditModel) -> Unit,
) {
  private val mutableState = MutableStateFlow(EditState(loaded = itemId == 0L))
  val state: StateFlow<EditState> = mutableState.asStateFlow()

  /** Set once a date is chosen by hand, so changing the kind doesn't quietly change it back. */
  private var dateChosen = itemId != 0L

  init {
    if (itemId != 0L) {
      scope.launch {
        val item = store.find(itemId)
        if (item == null) onClose(this@EditModel) else mutableState.value = EditState(ItemForm.draftOf(item), item, loaded = true)
      }
    }
  }

  fun today(): LocalDate = store.now().date

  /** The item's steps, in the order they were added. */
  val steps: Flow<List<ItemEntity>> =
    if (itemId == 0L) flowOf(emptyList()) else store.observe().map { items -> items.filter { it.parentItemId == itemId }.sortedBy { it.id } }

  /** Adds a step by hand: a task under this item, with no date of its own, kept as soon as it's added. */
  fun addStep(title: String) {
    val clean = title.trim()
    if (clean.isEmpty() || itemId == 0L) return
    scope.launch { store.add(ItemEntity(kind = ItemKind.Task.name, title = clean, parentItemId = itemId)) }
  }

  fun edit(change: (ItemDraft) -> ItemDraft) = mutableState.update { it.copy(draft = change(it.draft), problem = null) }

  fun setKind(kind: ItemKind) = edit { ItemForm.withKind(it, kind, today(), dateChosen) }

  fun setDate(date: LocalDate?) {
    dateChosen = true
    edit { it.copy(date = date) }
  }

  fun save() {
    val current = mutableState.value
    if (current.saving || !current.loaded) return
    val draft = current.draft
    val original = current.original
    ItemForm.problem(draft, store.now(), ItemForm.checksPassed(draft, original))?.let { problem ->
      mutableState.update { it.copy(problem = problem) }
      return
    }
    change {
      if (original == null) {
        val added = store.add(ItemForm.toItem(draft, ItemForm.blank(), today()))
        val words = CaptureWords.added(draft.kind, added.title, added.dueOn, added.dueAt, Recurrence.parse(added.recurrence))
        todo.say(words) { store.delete(added.id) }
      } else {
        // Only what was changed here goes on the item as it is now, and Undo goes back to just before this save.
        val saved = store.saveEdit(original.id, draft, original) ?: return@change
        todo.say(TodoWords.saved(saved.item.title)) { store.restore(saved.before) }
      }
    }
  }

  /** The menu's first line: Reopen, Took it for a dose, or Mark done. */
  fun finishLabel(): String {
    val item = mutableState.value.original
    return if (item?.done == true) "Reopen" else if (item != null && Doses.isDose(item)) Doses.TOOK_IT else "Mark done"
  }

  fun finishOrReopen() = menu { item -> todo.toggle(item) }

  fun stopReminders() = menu { item ->
    val before = store.snapshot(item.id) ?: return@menu
    store.stopReminders(item.id)
    todo.say(TodoWords.noMoreReminders(item.title)) { store.restore(before) }
  }

  fun delete() = menu { item ->
    val deleted = store.delete(item.id) ?: return@menu
    todo.say(TodoWords.deleted(item.title)) { store.undoDelete(deleted) }
  }

  /** Back, or the form's own close once something was saved. */
  fun close() = onClose(this)

  private fun menu(block: suspend (ItemEntity) -> Unit) {
    val state = mutableState.value
    val item = state.original ?: return
    if (!state.saving) change { block(item) }
  }

  /** Writes one change and closes. It stays marked as saving: the form is closing. A write that fails lets go of it. */
  private fun change(block: suspend () -> Unit) {
    mutableState.update { it.copy(saving = true) }
    scope.launch {
      var written = false
      try {
        block()
        written = true
      } finally {
        if (written) onClose(this@EditModel) else mutableState.update { it.copy(saving = false) }
      }
    }
  }
}
