package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.endsAt
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus

/** What a row's menu can do. The menu's words are in [RowActions.label]. */
enum class RowAction {
  /** Pick up where I left off, on the row of the session that's paused. */
  PickUp,
  Done,
  Reopen,

  /** Start now, and Start with a tiny step. */
  Start,
  SmallerStep,
  Reschedule,
  Rename,
  Edit,
  MoveToFilter,
  StopReminders,

  /** Mark as a dose, or Not a dose. */
  Dose,

  /** Waiting on someone..., for an open task or deadline. */
  WaitOn,

  /** A wait's own lines: Copy follow-up draft, Still waiting, Not waiting anymore. */
  CopyDraft,
  StillWaiting,
  NotWaiting,
  FullText,
  Copy,

  /** This didn't help..., which keeps a note for Settings. */
  DidntHelp,
  Delete,
}

/** The parts of a row's menu, top to bottom, with a rule between each. */
enum class RowActionGroup {
  Do,
  Change,
  FollowUp,
  Copy,
  Feedback,
  Remove,
}

/** Where Reschedule can move a row to. Pick a date opens the month. */
enum class RescheduleChoice(val label: String) {
  Today("Today"),
  Tomorrow("Tomorrow"),
  NextWeek("Next week"),
  PickADate("Pick a date..."),
}

/**
 * What a row's menu needs to know of the row, however the phone holds it (the database's ItemEntity, or the Android
 * app's own Item): whether it's done, has a long capture's whole text, is a step under another, can be marked as a
 * dose, and can wait on someone.
 */
data class RowFacts(val done: Boolean, val hasBody: Boolean, val isStep: Boolean, val canMarkDose: Boolean, val canWait: Boolean) {
  companion object {
    fun of(item: ItemEntity) = RowFacts(item.done, !item.body.isNullOrBlank(), item.parentItemId != null, Doses.canMark(item), WaitingOn.canWait(item))
  }
}

/**
 * What a row's menu offers, in order, ported from the PC's RowActions, for both phones: from doing it, to changing it,
 * to copying it, with Delete last and set apart.
 */
object RowActions {
  const val MARK_DONE = "Mark done"
  const val REOPEN = "Reopen"
  const val RESCHEDULE = "Reschedule"
  const val RENAME = "Rename"
  const val EDIT = "Edit"
  const val MOVE_TO_FILTER = "Move to filter"
  const val STOP_REMINDERS = "Stop reminders"
  const val SHOW_FULL_TEXT = "Show full text"
  const val HIDE_FULL_TEXT = "Hide full text"
  const val COPY_TITLE = "Copy title"
  const val DELETE = "Delete"
  const val CLEAR_SELECTION = "Clear selection"
  const val START_NOW = "Start now"
  const val START_TINY = "Start with a tiny step"
  const val PICK_UP = "Pick up where I left off"
  const val DIDNT_HELP = "This didn't help..."

  /**
   * [canMove] is true when there's a filter of the user's own to put it in. [waiting] is true when the item is waiting
   * on someone, and [feedback] adds This didn't help..., as To do's own menu does. [start] adds Start now and Start
   * with a tiny step, where a session can be opened, and [paused] is true on the row of the session that's paused.
   */
  fun forRow(
    row: RowFacts,
    canMove: Boolean = false,
    waiting: Boolean = false,
    feedback: Boolean = false,
    start: Boolean = false,
    paused: Boolean = false,
  ): List<RowAction> {
    val fullText = listOfNotNull(RowAction.FullText.takeIf { row.hasBody })
    if (row.done) return listOf(RowAction.Reopen) + fullText + listOf(RowAction.Copy, RowAction.Delete)
    return buildList {
      if (paused) add(RowAction.PickUp)
      add(RowAction.Done)
      if (start) addAll(listOf(RowAction.Start, RowAction.SmallerStep))
      add(RowAction.Reschedule)
      add(RowAction.Rename)
      add(RowAction.Edit)
      if (row.canMarkDose) add(RowAction.Dose)
      if (canMove && !row.isStep) add(RowAction.MoveToFilter)
      add(RowAction.StopReminders)
      // "Waiting on someone..." is one more way to change it. A wait's own follow-up lines get a part of their own.
      if (waiting && !row.isStep) addAll(listOf(RowAction.CopyDraft, RowAction.StillWaiting, RowAction.NotWaiting))
      else if (row.canWait) add(RowAction.WaitOn)
      addAll(fullText)
      add(RowAction.Copy)
      if (feedback) add(RowAction.DidntHelp)
      add(RowAction.Delete)
    }
  }

  /** [forRow] for one of the database's rows. */
  fun forItem(
    item: ItemEntity,
    canMove: Boolean = false,
    waiting: Boolean = false,
    feedback: Boolean = false,
    start: Boolean = false,
    paused: Boolean = false,
  ): List<RowAction> = forRow(RowFacts.of(item), canMove, waiting, feedback, start, paused)

  /**
   * What the menu offers when several rows are selected. Done and Reschedule only when every one would offer it on
   * its own; Delete covers open and done rows together, the way each row's own Delete would.
   */
  fun forSeveralRows(rows: Collection<RowFacts>): List<RowAction> {
    if (rows.isEmpty()) return emptyList()
    val each = rows.map { forRow(it) }
    return listOf(RowAction.Done, RowAction.Reschedule, RowAction.Delete).filter { action -> each.all { action in it } }
  }

  /** [forSeveralRows] for the database's rows. */
  fun forSeveral(items: Collection<ItemEntity>): List<RowAction> = forSeveralRows(items.map(RowFacts::of))

  fun groupOf(action: RowAction): RowActionGroup =
    when (action) {
      RowAction.PickUp, RowAction.Done, RowAction.Reopen, RowAction.Start, RowAction.SmallerStep -> RowActionGroup.Do
      RowAction.FullText, RowAction.Copy -> RowActionGroup.Copy
      RowAction.CopyDraft, RowAction.StillWaiting, RowAction.NotWaiting -> RowActionGroup.FollowUp
      RowAction.DidntHelp -> RowActionGroup.Feedback
      RowAction.Delete -> RowActionGroup.Remove
      else -> RowActionGroup.Change
    }

  /** The menu's word for an action on one row. [expanded] is whether its full text is showing, and [dose] whether it's a dose. */
  fun label(action: RowAction, expanded: Boolean = false, dose: Boolean = false): String =
    when (action) {
      RowAction.Done -> if (dose) Doses.TOOK_IT else MARK_DONE
      RowAction.Reopen -> REOPEN
      RowAction.PickUp -> PICK_UP
      RowAction.Start -> START_NOW
      RowAction.SmallerStep -> START_TINY
      RowAction.Reschedule -> RESCHEDULE
      RowAction.Rename -> RENAME
      RowAction.Edit -> EDIT
      RowAction.MoveToFilter -> MOVE_TO_FILTER
      RowAction.StopReminders -> STOP_REMINDERS
      RowAction.FullText -> if (expanded) HIDE_FULL_TEXT else SHOW_FULL_TEXT
      RowAction.Copy -> COPY_TITLE
      RowAction.Dose -> if (dose) Doses.NOT_A_DOSE else Doses.MARK_AS_DOSE
      RowAction.WaitOn -> WaitingOn.WAITING_ON_SOMEONE
      RowAction.CopyDraft -> WaitingOn.COPY_DRAFT
      RowAction.StillWaiting -> WaitingOn.STILL_WAITING
      RowAction.NotWaiting -> WaitingOn.NOT_WAITING
      RowAction.DidntHelp -> DIDNT_HELP
      RowAction.Delete -> DELETE
    }

  /** "Mark 3 done", "Reschedule 3", "Delete 3". */
  fun labelForSeveral(action: RowAction, count: Int): String =
    when (action) {
      RowAction.Done -> "Mark $count done"
      RowAction.Reschedule -> "Reschedule $count"
      else -> "Delete $count"
    }

  /** Whether the action opens a list of its own, shown with a chevron. */
  fun hasSubmenu(action: RowAction): Boolean = action == RowAction.Reschedule || action == RowAction.MoveToFilter || action == RowAction.StillWaiting

  /** The day each Reschedule choice means. Pick a date has none. */
  fun dateFor(choice: RescheduleChoice, today: LocalDate): LocalDate? =
    when (choice) {
      RescheduleChoice.Today -> today
      RescheduleChoice.Tomorrow -> today.plus(1, DateTimeUnit.DAY)
      RescheduleChoice.NextWeek -> today.plus(7, DateTimeUnit.DAY)
      RescheduleChoice.PickADate -> null
    }

  fun markedSeveral(count: Int) = "Marked $count done."

  fun deletedSeveral(count: Int) = "Deleted $count."

  /** "Moved 3 to Friday, Nov 14." */
  fun movedSeveral(count: Int, date: LocalDate) = "Moved $count to ${TodoWords.longDay(date)}."
}

/**
 * Which rows are selected. A tap on a row's words picks it alone, which shows a long capture's whole text, and a
 * second tap lets go, as a click does on the PC. A long press starts picking several, the PC's Ctrl-click: after it,
 * each tap or long press adds a row or takes it away, until none are left or the selection is cleared.
 */
data class RowSelection(val ids: Set<Long> = emptySet(), val picking: Boolean = false) {
  val count: Int get() = ids.size

  /** Whether the several-rows menu applies: more than one row, and this one among them. */
  fun isSeveral(id: Long): Boolean = ids.size > 1 && id in ids

  operator fun contains(id: Long): Boolean = id in ids

  fun tap(id: Long): RowSelection =
    when {
      picking -> toggle(id)
      ids == setOf(id) -> RowSelection()
      else -> RowSelection(setOf(id))
    }

  fun longPress(id: Long): RowSelection = if (picking) toggle(id) else RowSelection(setOf(id), picking = true)

  /** After the list changes, anything no longer shown drops out, so an action can't reach a hidden row. */
  fun keep(shown: Set<Long>): RowSelection {
    val left = ids intersect shown
    return if (left == ids) this else RowSelection(left, picking && left.isNotEmpty())
  }

  private fun toggle(id: Long): RowSelection {
    val next = if (id in ids) ids - id else ids + id
    return RowSelection(next, next.isNotEmpty())
  }

  companion object {
    val None = RowSelection()
  }
}

/** Moving a row to a new day, and a new time when one was picked. */
object Reschedule {
  /** Only something that doesn't repeat gets a time box: a repeating one keeps its usual time. */
  fun asksForTime(repeats: Boolean): Boolean = !repeats

  fun asksForTime(item: ItemEntity): Boolean = asksForTime(!item.recurrence.isNullOrBlank())

  /**
   * When something that ran from [start] to [end] ends once its start moves to [newStart]: it keeps its length, as on
   * the PC. With no start to count from, the end stays.
   */
  fun endAfter(start: LocalTime?, end: LocalTime?, newStart: LocalTime): LocalTime? {
    if (end == null || start == null) return end
    val day = 24 * 60 * 60
    val second = ((newStart.toSecondOfDay() + end.toSecondOfDay() - start.toSecondOfDay()) % day + day) % day
    return LocalTime.fromSecondOfDay(second)
  }

  /**
   * The item moved to [date] and, when given, [time]. An event keeps its length when its start moves. A repeating item
   * never takes a new time here.
   */
  fun moved(item: ItemEntity, date: LocalDate, time: LocalTime?): ItemEntity {
    if (time == null || !asksForTime(item)) return item.copy(dueDate = StoredForms.storeDate(date))
    return item.copy(dueDate = StoredForms.storeDate(date), dueTime = StoredForms.storeTime(time), endTime = StoredForms.storeTime(endAfter(item.dueAt, item.endsAt, time)))
  }
}
