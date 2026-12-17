package io.github.dl4p1n.waypoint.ui.edit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemDraft
import io.github.dl4p1n.waypoint.core.ItemForm
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.ui.todo.MessageBus
import io.github.dl4p1n.waypoint.ui.todo.UiMessage
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class EditUiState(
  val draft: ItemDraft = ItemDraft(ItemKind.Task, "", null),
  /** The item as it was opened, or null for a new one. */
  val original: Item? = null,
  val loaded: Boolean = false,
  val problem: String? = null,
  /** Set once saved or deleted, so the screen can close. */
  val closed: Boolean = false,
  /** Set while Add or Save is being written, so a second tap doesn't make the item twice. */
  val saving: Boolean = false,
) {
  val isNew: Boolean get() = original == null

  /** Only a saved item that isn't a step itself can have steps added. */
  val canHaveSteps: Boolean get() = original != null && original.parentItemId == null && !original.done
}

/** The add and edit screen. A new item starts as a task with no date, as on the PC. */
class EditViewModel(private val repository: TodoRepository, private val bus: MessageBus, private val itemId: Long) : ViewModel() {
  private val mutableState = MutableStateFlow(EditUiState(loaded = itemId == 0L))
  val state: StateFlow<EditUiState> = mutableState.asStateFlow()

  /** Set once a date is chosen by hand, so changing the kind doesn't quietly change it back. */
  private var dateChosen = itemId != 0L

  init {
    if (itemId != 0L) {
      viewModelScope.launch {
        val item = repository.find(itemId)
        mutableState.value =
          if (item == null) EditUiState(closed = true) else EditUiState(ItemForm.draftOf(item), item, loaded = true)
      }
    }
  }

  fun today(): LocalDate = repository.now().toLocalDate()

  /** The item's steps, in the order they were added. */
  val steps: StateFlow<List<Item>> =
    repository
      .observeList()
      .map { items -> items.filter { it.parentItemId == itemId && itemId != 0L }.sortedBy { it.id } }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  /** Adds a step by hand: a task under this item, with no date of its own, kept as soon as it's added. */
  fun addStep(title: String) {
    val clean = title.trim()
    if (clean.isEmpty() || itemId == 0L) return
    viewModelScope.launch { repository.add(Item(0, ItemKind.Task, clean, parentItemId = itemId)) }
  }

  fun edit(change: (ItemDraft) -> ItemDraft) = mutableState.update { it.copy(draft = change(it.draft), problem = null) }

  /** A task starts with no date, and only a task can go without one. Anything else starts on today. */
  fun setKind(kind: ItemKind) = edit { draft ->
    val date =
      when {
        kind == ItemKind.Task && !dateChosen -> null
        kind != ItemKind.Task && draft.date == null -> today()
        else -> draft.date
      }
    draft.copy(kind = kind, date = date)
  }

  fun setDate(date: LocalDate?) {
    dateChosen = true
    edit { it.copy(date = date) }
  }

  fun save() {
    val current = mutableState.value
    if (current.saving || current.closed) return
    val draft = current.draft
    val original = current.original
    val now = repository.now()
    val checkPassed =
      original == null ||
        draft.date != original.dueDate ||
        draft.time != original.dueTime ||
        draft.remindBeforeMinutes != original.remindBeforeMinutes
    ItemForm.problem(draft, now, checkPassed)?.let { problem ->
      mutableState.update { it.copy(problem = problem) }
      return
    }

    // It stays set once saved: the screen is closing.
    mutableState.update { it.copy(saving = true) }
    viewModelScope.launch {
      if (original == null) {
        val added = repository.add(ItemForm.toItem(draft, Item(0, draft.kind, ""), now.toLocalDate()))
        bus.say(UiMessage(Messages.added(added.kind, added.title, added.dueDate, added.dueTime, added.recurrence)) { repository.delete(added.id) })
      } else {
        val before = repository.snapshot(original.id)
        val saved = repository.update(ItemForm.toItem(draft, original, now.toLocalDate()))
        bus.say(UiMessage(Messages.saved(saved.title)) { before?.let { repository.restore(it) } })
      }
      mutableState.update { it.copy(closed = true) }
    }
  }

  /** The edit screen's own menu: Done or Reopen, Stop reminders, and Delete. Each closes the screen and can be undone. */
  fun finishOrReopen() {
    val item = mutableState.value.original ?: return
    viewModelScope.launch {
      if (item.done) {
        if (repository.reopen(item.id)) bus.say(UiMessage(Messages.reopened(item.title)) { repository.finish(item.id) })
      } else if (repository.finish(item.id) != null) {
        bus.say(UiMessage(Messages.markedDone(item.title)) { repository.reopen(item.id) })
      }
      mutableState.update { it.copy(closed = true) }
    }
  }

  fun stopReminders() {
    val item = mutableState.value.original ?: return
    viewModelScope.launch {
      val before = repository.snapshot(item.id) ?: return@launch
      repository.stopReminders(item.id)
      bus.say(UiMessage(Messages.noMoreReminders(item.title)) { repository.restore(before) })
      mutableState.update { it.copy(closed = true) }
    }
  }

  fun delete() {
    val item = mutableState.value.original ?: return
    viewModelScope.launch {
      val deleted = repository.delete(item.id) ?: return@launch
      bus.say(UiMessage(Messages.deleted(item.title)) { repository.undoDelete(deleted) })
      mutableState.update { it.copy(closed = true) }
    }
  }
}
