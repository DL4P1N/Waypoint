package io.github.dl4p1n.waypoint.ui.edit

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.data.extras.DoseRepository
import io.github.dl4p1n.waypoint.data.extras.isDose
import io.github.dl4p1n.waypoint.data.of
import io.github.dl4p1n.waypoint.data.toItem
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.todo.ItemDraft
import io.github.dl4p1n.waypoint.todo.ItemDraftText
import io.github.dl4p1n.waypoint.todo.ItemForm
import io.github.dl4p1n.waypoint.ui.todo.MessageBus
import io.github.dl4p1n.waypoint.ui.todo.UiMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toKotlinLocalDateTime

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

/**
 * The add and edit screen. A new item starts as a task with no date, as on the PC. What's filled in is also kept in
 * [saved], which Android gives back when it ended the app while the form was open.
 */
class EditViewModel(
  private val repository: TodoRepository,
  private val doses: DoseRepository,
  private val bus: MessageBus,
  private val itemId: Long,
  private val saved: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
  private val mutableState = MutableStateFlow(EditUiState(loaded = itemId == 0L))
  val state: StateFlow<EditUiState> = mutableState.asStateFlow()

  /** Set once a date is chosen by hand, so changing the kind doesn't quietly change it back. */
  private var dateChosen = itemId != 0L || saved.get<Boolean>(DATE_CHOSEN) == true

  init {
    val kept = ItemDraftText.read(saved[DRAFT])
    if (itemId == 0L) {
      if (kept != null) mutableState.update { it.copy(draft = kept) }
    } else {
      viewModelScope.launch {
        val item = repository.find(itemId)
        mutableState.value =
          if (item == null) {
            EditUiState(closed = true)
          } else {
            val now = ItemForm.draftOf(ItemEntity.of(item))
            val opened = ItemDraftText.read(saved[OPENED])
            // The item may have changed on another device since, so only what was typed here goes back in.
            val draft = if (kept != null && opened != null) ItemDraftText.carryOver(kept, opened, now) else now
            saved[OPENED] = ItemDraftText.write(now)
            saved[DRAFT] = ItemDraftText.write(draft)
            EditUiState(draft, item, loaded = true)
          }
      }
    }
  }

  fun today(): LocalDate = now().date

  private fun now() = repository.now().toKotlinLocalDateTime()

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

  fun edit(change: (ItemDraft) -> ItemDraft) {
    mutableState.update { it.copy(draft = change(it.draft), problem = null) }
    saved[DRAFT] = ItemDraftText.write(mutableState.value.draft)
  }

  fun setKind(kind: ItemKind) = edit { ItemForm.withKind(it, kind, today(), dateChosen) }

  fun setDate(date: LocalDate?) {
    dateChosen = true
    saved[DATE_CHOSEN] = true
    edit { it.copy(date = date) }
  }

  fun save() {
    val current = mutableState.value
    if (current.saving || current.closed) return
    val draft = current.draft
    val original = current.original
    val now = now()
    val base = original?.let { ItemEntity.of(it) }
    ItemForm.problem(draft, now, ItemForm.checksPassed(draft, base))?.let { problem ->
      mutableState.update { it.copy(problem = problem) }
      return
    }

    // It stays set once saved: the screen is closing.
    mutableState.update { it.copy(saving = true) }
    viewModelScope.launch {
      if (original == null || base == null) {
        val added = repository.add(ItemForm.toItem(draft, ItemForm.blank(), now.date).toItem())
        bus.say(UiMessage(Messages.added(added.kind, added.title, added.dueDate, added.dueTime, added.recurrence)) { repository.delete(added.id) })
      } else {
        // Only what was changed here goes on the item as it is now, and Undo goes back to just before this save.
        val done = repository.saveEdit(original.id, draft, base)
        if (done != null) bus.say(UiMessage(Messages.saved(done.item.title)) { repository.restore(done.before) })
      }
      mutableState.update { it.copy(closed = true) }
    }
  }

  /**
   * The edit screen's own menu: Done or Reopen, Stop reminders, and Delete. Each closes the screen and can be undone,
   * except a dose's Took it, which is kept once for its day, as on its row.
   */
  fun finishOrReopen() {
    val item = mutableState.value.original ?: return
    viewModelScope.launch {
      if (item.done) {
        if (repository.reopen(item.id)) bus.say(UiMessage(Messages.reopened(item.title)) { repository.finish(item.id) })
      } else {
        val taken = if (Doses.isDose(item)) doses.take(item.id) else null
        if (taken != null) bus.say(UiMessage(taken.text))
        else if (repository.finish(item.id) != null) bus.say(UiMessage(Messages.markedDone(item.title)) { repository.reopen(item.id) })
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

  private companion object {
    const val DRAFT = "draft"
    const val OPENED = "opened"
    const val DATE_CHOSEN = "date_chosen"
  }
}
