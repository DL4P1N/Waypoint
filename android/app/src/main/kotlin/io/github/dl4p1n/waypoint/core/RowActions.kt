package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.core.session.Activation
import io.github.dl4p1n.waypoint.data.extras.canMark
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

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
 * What a row's menu offers, in order, ported from the PC's RowActions: from doing it, to changing it, to copying it,
 * with Delete last and set apart.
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

  /**
   * [canMove] is true when there's a filter of the user's own to put it in. [waiting] is true when the item is waiting
   * on someone, and [feedback] adds This didn't help..., as To do's own menu does. [start] adds Start now and Start
   * with a tiny step, where a session can be opened, and [paused] is true on the row of the session that's paused.
   */
  fun forItem(
    item: Item,
    canMove: Boolean = false,
    waiting: Boolean = false,
    feedback: Boolean = false,
    start: Boolean = false,
    paused: Boolean = false,
  ): List<RowAction> {
    val fullText = listOfNotNull(RowAction.FullText.takeIf { !item.body.isNullOrBlank() })
    if (item.done) return listOf(RowAction.Reopen) + fullText + listOf(RowAction.Copy, RowAction.Delete)
    return buildList {
      if (paused) add(RowAction.PickUp)
      add(RowAction.Done)
      if (start) addAll(listOf(RowAction.Start, RowAction.SmallerStep))
      add(RowAction.Reschedule)
      add(RowAction.Rename)
      add(RowAction.Edit)
      if (Doses.canMark(item)) add(RowAction.Dose)
      if (canMove && item.parentItemId == null) add(RowAction.MoveToFilter)
      add(RowAction.StopReminders)
      // "Waiting on someone..." is one more way to change it. A wait's own follow-up lines get a part of their own.
      if (waiting && item.parentItemId == null) addAll(listOf(RowAction.CopyDraft, RowAction.StillWaiting, RowAction.NotWaiting))
      else if (WaitingOn.canWait(item.kind, item.done, item.canceled, item.parentItemId != null)) add(RowAction.WaitOn)
      addAll(fullText)
      add(RowAction.Copy)
      if (feedback) add(RowAction.DidntHelp)
      add(RowAction.Delete)
    }
  }

  /**
   * What the menu offers when several rows are selected. Done and Reschedule only when every one would offer it on
   * its own; Delete covers open and done rows together, the way each row's own Delete would.
   */
  fun forSeveral(items: Collection<Item>): List<RowAction> {
    if (items.isEmpty()) return emptyList()
    val each = items.map { forItem(it) }
    return listOf(RowAction.Done, RowAction.Reschedule, RowAction.Delete).filter { action -> each.all { action in it } }
  }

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
      RowAction.PickUp -> Activation.PICK_UP
      RowAction.Start -> Activation.START_NOW
      RowAction.SmallerStep -> Activation.START_TINY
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
      RowAction.DidntHelp -> Feedback.MENU_LABEL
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
      RescheduleChoice.Tomorrow -> today.plusDays(1)
      RescheduleChoice.NextWeek -> today.plusDays(7)
      RescheduleChoice.PickADate -> null
    }

  private val longDay = DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.US)

  fun markedSeveral(count: Int) = "Marked $count done."

  fun deletedSeveral(count: Int) = "Deleted $count."

  /** "Moved 3 to Friday, Nov 14." */
  fun movedSeveral(count: Int, date: LocalDate) = "Moved $count to ${longDay.format(date)}."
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
