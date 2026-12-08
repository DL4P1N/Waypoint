package io.github.dl4p1n.waypoint.ui.todo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dl4p1n.waypoint.core.CaptureResult
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemGroup
import io.github.dl4p1n.waypoint.core.ItemGroups
import io.github.dl4p1n.waypoint.core.ListCaptureRules
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.core.QuickCapture
import io.github.dl4p1n.waypoint.data.ListsRepository
import io.github.dl4p1n.waypoint.data.TodoRepository
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Whether done items are hidden, remembered between visits. */
interface ListPrefs {
  var hideDone: Boolean
}

data class TodoUiState(
  val groups: List<ItemGroup> = emptyList(),
  val doneCount: Int = 0,
  val hideDone: Boolean = false,
  val loaded: Boolean = false,
) {
  val isEmpty: Boolean get() = loaded && groups.isEmpty()
}

/** A line for the bar at the bottom, with Undo when the change can be taken back. */
class UiMessage(val text: String, val undo: (suspend () -> Unit)? = null) {
  val id: Long = ids.incrementAndGet()

  private companion object {
    val ids = AtomicLong()
  }
}

/** Where every screen's messages go, so one bar on To do shows them, such as after saving on the edit screen. */
class MessageBus {
  private val channel = Channel<UiMessage>(Channel.BUFFERED)
  val messages: Flow<UiMessage> = channel.receiveAsFlow()

  fun say(message: UiMessage) {
    channel.trySend(message)
  }
}

class TodoViewModel(
  private val repository: TodoRepository,
  private val prefs: ListPrefs,
  private val bus: MessageBus = MessageBus(),
  private val lists: ListsRepository? = null,
) : ViewModel() {
  /** The user's lists' names, so "add sunscreen to packing" can go on Packing. */
  private val listNames: StateFlow<List<String>>? = lists?.observeNames()?.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  private val hideDone = MutableStateFlow(prefs.hideDone)

  /** Today, checked each minute so the groups move on at midnight. */
  private val today: Flow<LocalDate> =
    flow {
        while (true) {
          emit(repository.now().toLocalDate())
          delay(60_000)
        }
      }
      .distinctUntilChanged()

  val state: StateFlow<TodoUiState> =
    combine(repository.observeList(), hideDone, today) { items, hide, today ->
        val shown = ItemGroups.visible(items, today, hide)
        TodoUiState(ItemGroups.byDay(shown, today), ItemGroups.doneCount(items, today), hide, loaded = true)
      }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TodoUiState())

  val messages: Flow<UiMessage> = bus.messages

  fun today(): LocalDate = repository.now().toLocalDate()

  fun say(message: UiMessage) = bus.say(message)

  fun setHideDone(hide: Boolean) {
    prefs.hideDone = hide
    hideDone.value = hide
  }

  /** The checkbox: an open item is done, and a done one is open again. Both can be undone from the bar. */
  fun toggleDone(item: Item) {
    if (item.done) reopen(item) else finish(item)
  }

  fun finish(item: Item) =
    viewModelScope.launch {
      if (repository.finish(item.id) != null) {
        say(UiMessage(Messages.markedDone(item.title)) { repository.reopen(item.id) })
      }
    }

  fun reopen(item: Item) =
    viewModelScope.launch {
      if (repository.reopen(item.id)) {
        say(UiMessage(Messages.reopened(item.title)) { repository.finish(item.id) })
      }
    }

  fun reschedule(item: Item, date: LocalDate) =
    viewModelScope.launch {
      val before = repository.snapshot(item.id) ?: return@launch
      val moved = repository.reschedule(item.id, date) ?: return@launch
      say(UiMessage(Messages.moved(moved.title, date, moved.dueTime)) { repository.restore(before) })
    }

  fun rename(item: Item, title: String) {
    if (title.isBlank() || title.trim() == item.title) return
    viewModelScope.launch {
      val before = repository.snapshot(item.id) ?: return@launch
      val renamed = repository.rename(item.id, title) ?: return@launch
      say(UiMessage(Messages.renamed(renamed.title)) { repository.restore(before) })
    }
  }

  fun stopReminders(item: Item) =
    viewModelScope.launch {
      val before = repository.snapshot(item.id) ?: return@launch
      repository.stopReminders(item.id) ?: return@launch
      say(UiMessage(Messages.noMoreReminders(item.title)) { repository.restore(before) })
    }

  fun delete(item: Item) =
    viewModelScope.launch {
      val deleted = repository.delete(item.id) ?: return@launch
      say(UiMessage(Messages.deleted(item.title)) { repository.undoDelete(deleted) })
    }

  /**
   * Quick capture: reads the line on the phone and adds what it makes, saying so in the PC's words. Returns false
   * when the line can't be used yet, so it stays in the box with a hint.
   */
  fun capture(text: String): Boolean {
    if (lists != null) {
      // "buy milk" and "add milk to shopping" go on the list, as the PC's sorter sends them.
      ListCaptureRules.read(text, listNames?.value.orEmpty(), repository.now())?.let { toList ->
        viewModelScope.launch {
          val added = lists.addFromCapture(toList)
          say(UiMessage(added.message, if (added.added.isEmpty()) null else ({ lists.undoAdd(added) })))
        }
        return true
      }
    }
    return when (val result = QuickCapture.parse(text, repository.now())) {
      CaptureResult.Empty -> false
      is CaptureResult.Hint -> {
        say(UiMessage(result.message))
        false
      }
      is CaptureResult.Added -> {
        viewModelScope.launch {
          val added = repository.add(result.capture.toItem())
          say(UiMessage(result.capture.confirmation) { repository.delete(added.id) })
        }
        true
      }
    }
  }

  /** Runs a message's Undo. */
  fun undo(message: UiMessage) {
    val undo = message.undo ?: return
    viewModelScope.launch { undo() }
  }
}
