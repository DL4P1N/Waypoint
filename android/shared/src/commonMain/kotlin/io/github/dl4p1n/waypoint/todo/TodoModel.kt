package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.core.capture.CaptureResult
import io.github.dl4p1n.waypoint.core.capture.QuickCapture
import io.github.dl4p1n.waypoint.data.ItemEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/** The bar at the top of To do after a change: what happened, and Undo when it can be taken back. */
data class TodoBar(val text: String, val undo: (suspend () -> Unit)? = null)

/** Everything To do shows, worked out from the rows and the phone's date. */
data class TodoState(
  val loaded: Boolean = false,
  val today: LocalDate? = null,
  val groups: List<TodoGroup> = emptyList(),
  val hideDone: Boolean = false,
  val doneCount: Int = 0,
  val bar: TodoBar? = null,
) {
  val isEmpty: Boolean get() = loaded && groups.isEmpty()
  val topDate: String get() = today?.let(TodoWords::topDate).orEmpty()
  val hideDoneLabel: String get() = TodoRows.hideDoneLabel(doneCount)
}

/**
 * To do's screen logic with no UI in it, for any Compose screen to draw: the rows by day from [TodoStore], Hide done,
 * and add, Done and its undo, rename and delete, each followed by the bar that says what happened (with Undo), as on
 * the Android app and the PC. Work runs in [scope], which the screen's owner keeps for as long as the screen lives.
 */
class TodoModel(private val store: TodoStore, private val scope: CoroutineScope, private val today: () -> LocalDate) {
  private val hideDone = MutableStateFlow(false)
  private val bar = MutableStateFlow<TodoBar?>(null)

  val state: StateFlow<TodoState> =
    combine(store.observe(), hideDone, bar) { rows, hide, bar ->
        val day = today()
        TodoState(
          loaded = true,
          today = day,
          groups = TodoRows.byDay(TodoRows.visible(rows, day, hide), day),
          hideDone = hide,
          doneCount = TodoRows.doneCount(rows, day),
          bar = bar,
        )
      }
      .stateIn(scope, SharingStarted.Eagerly, TodoState())

  /**
   * Adds a typed line, read for its day, time and repeat as the Android app reads it, and says what it made ("Added
   * Dentist to To do, for Fri, Dec 18 at 3:00 PM") with Undo. False for a blank line, or one that only gets a hint
   * ("Try a time like 3pm or 15:30."), which leaves the box as it is to fix.
   */
  fun add(text: String): Boolean =
    when (val result = QuickCapture.parse(text, store.now())) {
      CaptureResult.Empty -> false
      is CaptureResult.Hint -> {
        say(result.message)
        false
      }
      is CaptureResult.Added -> {
        scope.launch {
          val added = store.add(result.capture)
          say(result.capture.confirmation) { store.delete(added.id) }
        }
        true
      }
    }

  /** The box: Done for an open row, and the box again takes Done back. */
  fun toggleDone(item: ItemEntity) {
    scope.launch {
      if (item.done) {
        val reopened = store.reopen(item.id) ?: return@launch
        say(TodoWords.reopened(reopened.title))
      } else {
        val done = store.finish(item.id) ?: return@launch
        say(TodoWords.markedDone(done.title)) { store.reopen(done.id) }
      }
    }
  }

  fun rename(item: ItemEntity, title: String) {
    if (title.isBlank() || title.trim() == item.title) return
    scope.launch {
      val before = store.find(item.id) ?: return@launch
      // Saved twice (Done on the keyboard tapped twice): the bar's Undo stays the first one's, back to the old name.
      if (before.title == title.trim()) return@launch
      val renamed = store.rename(item.id, title) ?: return@launch
      say(TodoWords.renamed(renamed.title)) { store.restore(before) }
    }
  }

  fun delete(item: ItemEntity) {
    scope.launch {
      val deleted = store.delete(item.id) ?: return@launch
      say(TodoWords.deleted(deleted.item.title)) { store.undoDelete(deleted) }
    }
  }

  fun setHideDone(hide: Boolean) {
    hideDone.value = hide
  }

  /** The bar's Undo: takes back the change it was about, once. */
  fun undo() {
    val undo = bar.value?.undo ?: return
    bar.value = null
    scope.launch { undo() }
  }

  fun closeBar() {
    bar.value = null
  }

  private fun say(text: String, undo: (suspend () -> Unit)? = null) {
    bar.value = TodoBar(text, undo)
  }
}
