package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.calendar.AlsoLikeIt
import io.github.dl4p1n.waypoint.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.calendar.CorrectionReply
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.capture.CaptureResult
import io.github.dl4p1n.waypoint.core.capture.QuickCapture
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.doses.Doses
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/**
 * The bar at the top of To do after a change: what happened, and Undo when it can be taken back. [also] is a second
 * action, a correction's "Also for 2 like it".
 */
data class TodoBar(val text: String, val undo: (suspend () -> Unit)? = null, val also: AlsoLikeIt? = null)

/** Everything To do shows, worked out from the rows and the phone's date. */
data class TodoState(
  val loaded: Boolean = false,
  val today: LocalDate? = null,
  val groups: List<TodoGroup> = emptyList(),
  val hideDone: Boolean = false,
  val doneCount: Int = 0,
  val bar: TodoBar? = null,
  /** The calendar events among the rows, by the row's id ([CalendarTodoRow.id]), for their type's name and course. */
  val events: Map<Long, CalendarTodoRow> = emptyMap(),
  /** Typed items that show for a calendar event too, whose menu has Not the same. */
  val matched: Set<Long> = emptySet(),
) {
  val isEmpty: Boolean get() = loaded && groups.isEmpty()
  val topDate: String get() = today?.let(TodoWords::topDate).orEmpty()
  val hideDoneLabel: String get() = TodoRows.hideDoneLabel(doneCount)
}

/**
 * To do's screen logic with no UI in it, for any Compose screen to draw: the rows by day from [TodoStore], Hide done,
 * and add, Done and its undo, rename and delete, each followed by the bar that says what happened (with Undo), as on
 * the Android app and the PC. A dose's box is its Took it ([doses]), and [edit] is the add and edit form while it's
 * open. Work runs in [scope], which the screen's owner keeps for as long as the screen lives.
 *
 * With [calendar], the calendars' events are rows here too, under the same days as the PC and Android list them. Their
 * box is Done and their menu is their own ([correct], [remindBefore]); they can't be renamed, edited or deleted.
 */
class TodoModel(
  private val store: TodoStore,
  private val doses: DoseStore,
  private val scope: CoroutineScope,
  private val calendar: TodoCalendar? = null,
  private val today: () -> LocalDate,
) {
  private val hideDone = MutableStateFlow(false)
  private val bar = MutableStateFlow<TodoBar?>(null)
  private val editing = MutableStateFlow<EditModel?>(null)

  // The day the groups were last worked out for. A new one has them worked out again, though no row changed.
  private val checkedDay = MutableStateFlow(today())

  /** The add and edit form, while it's open. */
  val edit: StateFlow<EditModel?> = editing.asStateFlow()

  /** What To do is made of on one day: the typed items, the calendars' events and which typed items stand for one. */
  private class Listed(val typed: List<ItemEntity>, val events: List<CalendarTodoRow> = emptyList(), val matched: Set<Long> = emptySet()) {
    val rows: List<ItemEntity> = typed + events.map { it.toItem() }
  }

  /** The events are picked for a day, so a new day reads its own. */
  @OptIn(ExperimentalCoroutinesApi::class)
  private val listed: Flow<Listed> =
    checkedDay.flatMapLatest { day ->
      if (calendar == null) store.observe().map { Listed(it) }
      else combine(store.observe(), calendar.rows(day), calendar.matchedItems) { typed, events, matched -> Listed(typed, events, matched) }
    }

  val state: StateFlow<TodoState> =
    combine(listed, hideDone, bar) { listed, hide, bar ->
        val day = today()
        val rows = listed.rows
        TodoState(
          loaded = true,
          today = day,
          groups = TodoRows.byDay(TodoRows.visible(rows, day, hide), day),
          hideDone = hide,
          doneCount = TodoRows.doneCount(rows, day),
          bar = bar,
          events = listed.events.associateBy { it.id },
          matched = listed.matched,
        )
      }
      .stateIn(scope, SharingStarted.Eagerly, TodoState())

  /**
   * Looks at the phone's date now. The rows are only read again when one changes, so an app left open past midnight,
   * or brought back to the front the next morning, would keep yesterday as Today: its owner calls this then.
   */
  fun checkDay() {
    checkedDay.value = today()
  }

  /**
   * Adds a typed line, read for its day, time and repeat as the Android app reads it, and says what it made ("Added
   * Dentist to To do, for Fri, Dec 18 at 3:00 PM") with Undo. False for a blank line, or one that only gets a hint
   * ("Try a time like 3pm or 15:30."), which leaves the box as it is to fix. "Did I take my meds?" is answered from
   * the taken times kept; one that names nothing marked as a dose is read like anything else typed.
   */
  fun add(text: String): Boolean {
    if (Doses.parseQuestion(text) == null) return addLine(text)
    scope.launch {
      val answer = doses.reply(text)
      if (answer != null) say(answer) else addLine(text)
    }
    return true
  }

  private fun addLine(text: String): Boolean {
    // "dentist friday 3pm and gym saturday at 9am" is two things, each added with its own day and time, as on the PC.
    QuickCapture.parseApart(text, store.now())?.let { several ->
      scope.launch {
        val added = several.map { store.add(it) }
        say(several.joinToString(". ") { it.confirmation }) { added.forEach { store.delete(it.id) } }
      }
      return true
    }
    return when (val result = QuickCapture.parse(text, store.now())) {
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
  }

  /**
   * The box: Done for an open row, and the box again takes Done back. A dose's box is its Took it, kept once for its
   * day, with no Undo, as on the PC; a second one says when it was already marked.
   */
  fun toggleDone(item: ItemEntity) {
    scope.launch { toggle(item) }
  }

  internal suspend fun toggle(item: ItemEntity) {
    if (CalendarTodo.isCalendarRow(item.id)) return toggleEvent(item)
    if (item.done) {
      val reopened = store.reopen(item.id) ?: return
      say(TodoWords.reopened(reopened.title))
      return
    }
    if (Doses.isDose(item)) {
      doses.catchUp()
      doses.take(item.id)?.let { return say(it.text) }
    }
    val done = store.finish(item.id) ?: return
    say(TodoWords.markedDone(done.title)) { store.reopen(done.id) }
  }

  /** Done on a calendar event, or open again, each with Undo, as on Android. */
  private suspend fun toggleEvent(row: ItemEntity) {
    val events = calendar ?: return
    val id = CalendarTodo.occurrenceId(row.id)
    val done = !row.done
    events.setDone(id, done)
    say(if (done) TodoWords.markedDone(row.title) else TodoWords.reopened(row.title)) { events.setDone(id, !done) }
  }

  // A calendar event's menu.

  /** What is this?: every occurrence of the row's series is [type] from now on, or hidden when [type] is null. */
  fun correct(row: ItemEntity, type: EventType?) = fix(row) { it.correct(CalendarTodo.occurrenceId(row.id), type) }

  /** Remind me before: one reminder for every occurrence of the series, in place of its type's own, or none. */
  fun remindBefore(row: ItemEntity, minutes: Int?) = fix(row) { it.remindBefore(CalendarTodo.occurrenceId(row.id), minutes) }

  /** The series' own Remind me before, for the menu's No reminder. Null when it has none. */
  suspend fun seriesRemindBefore(row: ItemEntity): Int? = calendar?.takeIf { CalendarTodo.isCalendarRow(row.id) }?.seriesRemindBefore(CalendarTodo.occurrenceId(row.id))

  /** Not the same: the typed item and the calendar event it matched show on their own, for good. */
  fun notTheSame(item: ItemEntity) {
    scope.launch { calendar?.notTheSame(item.id, item.title)?.let(::say) }
  }

  private fun fix(row: ItemEntity, change: suspend (TodoCalendar) -> CorrectionReply?) {
    val events = calendar?.takeIf { CalendarTodo.isCalendarRow(row.id) } ?: return
    scope.launch { change(events)?.let(::say) }
  }

  private fun say(reply: CorrectionReply) {
    bar.value = TodoBar(reply.text, reply.undo, reply.also)
  }

  /** The bar's second action: the bar goes, and what it did shows in its place. */
  fun runAlso() {
    val also = bar.value?.also ?: return
    bar.value = null
    scope.launch { say(also.run()) }
  }

  /** Mark as a dose, or Not a dose. */
  fun setDose(item: ItemEntity, dose: Boolean) {
    if (CalendarTodo.isCalendarRow(item.id)) return
    scope.launch { say(doses.setDose(item.id, dose)) }
  }

  /** Opens the add form, or the Edit form for the item with [id]. */
  fun openEdit(id: Long = 0) {
    if (CalendarTodo.isCalendarRow(id)) return
    editing.value = EditModel(store, this, scope, id) { closed -> editing.compareAndSet(closed, null) }
  }

  fun rename(item: ItemEntity, title: String) {
    if (CalendarTodo.isCalendarRow(item.id) || title.isBlank() || title.trim() == item.title) return
    scope.launch {
      val before = store.find(item.id) ?: return@launch
      // Saved twice (Done on the keyboard tapped twice): the bar's Undo stays the first one's, back to the old name.
      if (before.title == title.trim()) return@launch
      val renamed = store.rename(item.id, title) ?: return@launch
      say(TodoWords.renamed(renamed.title)) { store.restore(before) }
    }
  }

  fun delete(item: ItemEntity) {
    if (CalendarTodo.isCalendarRow(item.id)) return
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

  /** Shows [text] on the bar, with Undo when it can be taken back. */
  fun say(text: String, undo: (suspend () -> Unit)? = null) {
    bar.value = TodoBar(text, undo)
  }
}
