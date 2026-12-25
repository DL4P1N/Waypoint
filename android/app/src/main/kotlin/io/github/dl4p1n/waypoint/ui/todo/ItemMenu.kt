package io.github.dl4p1n.waypoint.ui.todo

import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.dialogIn
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.ui.common.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.ui.feedback.FeedbackNoteDialog
import io.github.dl4p1n.waypoint.ui.waiting.WaitingDialog
import io.github.dl4p1n.waypoint.ui.waiting.copyFollowUp
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.core.PickDate
import io.github.dl4p1n.waypoint.core.Reschedule
import io.github.dl4p1n.waypoint.core.RescheduleChoice
import io.github.dl4p1n.waypoint.core.RowAction
import io.github.dl4p1n.waypoint.core.RowActionGroup
import io.github.dl4p1n.waypoint.core.RowActions
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.core.NEW_FILTER
import io.github.dl4p1n.waypoint.core.NAME_HINT
import io.github.dl4p1n.waypoint.core.ADD
import io.github.dl4p1n.waypoint.core.REMOVE_FILTER
import io.github.dl4p1n.waypoint.core.moveChoices
import io.github.dl4p1n.waypoint.data.extras.isDose
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.ui.common.ButtonPair
import io.github.dl4p1n.waypoint.ui.common.MoreButton
import io.github.dl4p1n.waypoint.ui.common.PickDayDialog
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuDivider
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.launch
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate

/** Which list a menu is showing: its own lines, or one of its submenus. */
private enum class MenuPage { Main, Reschedule, Filters, StillWaiting }

private enum class OpenDialog { None, PickDate, Rename, Waiting, WaitUntil, Feedback }

/**
 * A row's ⋯ and its menu, in the PC's order and words: doing it, changing it, copying it, and Delete last, each part
 * set apart by a rule. Reschedule and Move to filter open their own short lists in the same menu. When the row is one
 * of several selected, the menu is the selection's instead. [onStart] opens a Start session on the row, with a tiny
 * step first or not, and picks up the one that's [paused] on it; without it the menu has no way to start. [trigger] is
 * what opens it: the row's ⋯, or a Week block.
 */
@Composable
fun ItemMenu(
  item: Item,
  viewModel: TodoViewModel,
  onEdit: (Item) -> Unit = {},
  onStart: ((Item, tinyStep: Boolean) -> Unit)? = null,
  paused: Boolean = false,
  trigger: @Composable (open: () -> Unit) -> Unit = { open -> MoreButton(onClick = open, description = "More for ${item.title}", modifier = Modifier.testTag(TodoTags.menu(item.id))) },
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val matched by viewModel.matchedItems.collectAsStateWithLifecycle()
  val context = LocalContext.current
  var expanded by remember { mutableStateOf(false) }
  var page by remember { mutableStateOf(MenuPage.Main) }
  var dialog by remember { mutableStateOf(OpenDialog.None) }
  var feedbackId by remember { mutableStateOf<Long?>(null) }
  val scope = rememberCoroutineScope()
  val several = state.selection.isSeveral(item.id)
  val waiting = state.waiting[item.id]
  val close = {
    expanded = false
    page = MenuPage.Main
  }

  Box {
    // The row's ⋯ by default; the Week page's blocks open the same menu themselves.
    trigger {
      // A row outside the selection means this row on its own.
      if (!several) viewModel.clearSelection()
      expanded = true
    }
    if (several) {
      SeveralMenu(viewModel, expanded, onClose = close)
    } else {
      WaypointMenu(expanded = expanded, onDismissRequest = close) {
        when (page) {
          MenuPage.Main -> {
            var last: RowActionGroup? = null
            for (action in RowActions.forItem(item, state.canMove(item), waiting = waiting != null, feedback = state.offersWaiting, start = onStart != null, paused = paused && onStart != null)) {
              if (!state.offersWaiting && action in extrasOnly) continue
              val group = RowActions.groupOf(action)
              if (last != null && group != last) WaypointMenuDivider()
              last = group
              MenuLine(RowActions.label(action, expanded = item.id in state.expanded, dose = Doses.isDose(item)), submenu = RowActions.hasSubmenu(action)) {
                when (action) {
                  RowAction.Reschedule -> page = MenuPage.Reschedule
                  RowAction.MoveToFilter -> page = MenuPage.Filters
                  RowAction.StillWaiting -> page = MenuPage.StillWaiting
                  else -> {
                    close()
                    when (action) {
                      RowAction.Done -> if (Doses.isDose(item) && state.offersWaiting) viewModel.tookIt(item) else viewModel.finish(item)
                      RowAction.PickUp, RowAction.Start -> onStart?.invoke(item, false)
                      RowAction.SmallerStep -> onStart?.invoke(item, true)
                      RowAction.Dose -> viewModel.setDose(item, !Doses.isDose(item))
                      RowAction.WaitOn -> dialog = OpenDialog.Waiting
                      RowAction.CopyDraft -> waiting?.let { viewModel.say(UiMessage(copyFollowUp(context, it))) }
                      RowAction.NotWaiting -> viewModel.stopWaiting(item)
                      RowAction.DidntHelp ->
                        scope.launch {
                          feedbackId = viewModel.didntHelp(item)
                          if (feedbackId != null) dialog = OpenDialog.Feedback
                        }
                      RowAction.Reopen -> viewModel.reopen(item)
                      RowAction.Rename -> dialog = OpenDialog.Rename
                      RowAction.Edit -> onEdit(item)
                      RowAction.StopReminders -> viewModel.stopReminders(item)
                      RowAction.FullText -> viewModel.toggleFullText(item)
                      RowAction.Copy -> copy(context, item, viewModel)
                      RowAction.Delete -> viewModel.delete(item)
                      else -> Unit
                    }
                  }
                }
              }
            }
            // A typed item that stands in for a calendar event (plan 2.5) can be split from it, for good.
            if (item.id in matched) {
              WaypointMenuDivider()
              MenuLine(CalendarCorrections.NOT_THE_SAME, modifier = Modifier.testTag(TodoTags.NOT_THE_SAME)) {
                close()
                viewModel.notTheSame(item)
              }
            }
          }
          MenuPage.Reschedule ->
            RescheduleLines { choice ->
              close()
              val date = RowActions.dateFor(choice, viewModel.today())
              if (date == null) dialog = OpenDialog.PickDate else viewModel.reschedule(item, date)
            }
          MenuPage.Filters ->
            TodoFilters.moveChoices(item, state.allFilters).forEach { filter ->
              MenuLine(filter.name) {
                close()
                viewModel.moveToFilter(item, filter)
              }
            }
          MenuPage.StillWaiting -> {
            MenuLine(WaitingOn.A_FEW_MORE_DAYS) {
              close()
              viewModel.stillWaiting(item, null)
            }
            MenuLine(WaitingOn.NEXT_WEEK) {
              close()
              viewModel.stillWaiting(item, viewModel.today().plusDays(7))
            }
            MenuLine(WaitingOn.PICK_A_DATE) {
              close()
              dialog = OpenDialog.WaitUntil
            }
          }
        }
      }
    }
  }

  val today = viewModel.today()
  when (dialog) {
    OpenDialog.None -> Unit
    OpenDialog.PickDate ->
      PickDayDialog(
        title = item.title,
        initial = item.dueDate ?: today,
        today = today,
        initialTime = item.dueTime,
        asksForTime = Reschedule.asksForTime(item),
        onPicked = { date, time -> viewModel.reschedule(item, date, time) },
        onDismiss = { dialog = OpenDialog.None },
      )
    OpenDialog.Rename -> RenameDialog(item, onRename = { viewModel.rename(item, it) }, onDismiss = { dialog = OpenDialog.None })
    OpenDialog.Waiting ->
      WaitingDialog(
        title = item.title,
        today = today,
        save = { form -> viewModel.markWaiting(item, form.who, form.followUp, form.email) },
        onDismiss = { dialog = OpenDialog.None },
      )
    OpenDialog.WaitUntil ->
      PickDayDialog(
        title = waiting?.title ?: item.title,
        initial = WaitingOn.defaultFollowUp(today.toKotlinLocalDate()).toJavaLocalDate(),
        today = today,
        asksForTime = false,
        confirm = WaitingOn.WAIT_UNTIL_THEN,
        onPicked = { date, _ -> viewModel.stillWaiting(item, date) },
        onDismiss = { dialog = OpenDialog.None },
      )
    OpenDialog.Feedback ->
      FeedbackNoteDialog(
        about = item.title,
        onNote = { note -> feedbackId?.let { viewModel.noteFeedback(it, note) } },
        onDismiss = { dialog = OpenDialog.None },
      )
  }
}

/** What only the app's own To do offers: a test of the rows on their own has no doses, waits or feedback to keep. */
private val extrasOnly = setOf(RowAction.Dose, RowAction.WaitOn, RowAction.CopyDraft, RowAction.StillWaiting, RowAction.NotWaiting, RowAction.DidntHelp)

/**
 * The menu for several selected rows: Mark N done, Reschedule N, Delete N, and Clear selection, each running every
 * row through its own path, with one Undo for all of them.
 */
@Composable
fun SeveralMenu(viewModel: TodoViewModel, expanded: Boolean, onClose: () -> Unit) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  var page by remember { mutableStateOf(MenuPage.Main) }
  var picking by remember { mutableStateOf<List<Item>?>(null) }
  val items = state.selectedItems
  val close = {
    page = MenuPage.Main
    onClose()
  }
  WaypointMenu(expanded = expanded, onDismissRequest = close) {
    if (page == MenuPage.Reschedule) {
      RescheduleLines { choice ->
        close()
        val date = RowActions.dateFor(choice, viewModel.today())
        if (date == null) picking = items else viewModel.rescheduleSeveral(date)
      }
    } else {
      RowActions.forSeveral(items).forEach { action ->
        MenuLine(RowActions.labelForSeveral(action, items.size), submenu = action == RowAction.Reschedule) {
          when (action) {
            RowAction.Done -> {
              close()
              viewModel.finishSeveral()
            }
            RowAction.Reschedule -> page = MenuPage.Reschedule
            else -> {
              close()
              viewModel.deleteSeveral()
            }
          }
        }
      }
      WaypointMenuDivider()
      MenuLine(RowActions.CLEAR_SELECTION) {
        close()
        viewModel.clearSelection()
      }
    }
  }
  picking?.let { moving ->
    val today = viewModel.today()
    PickDayDialog(
      title = PickDate.severalTitle(moving.size),
      // No time box, so each one keeps its own time.
      initial = moving.mapNotNull { it.dueDate }.minOrNull() ?: today,
      today = today,
      asksForTime = false,
      onPicked = { date, _ -> viewModel.rescheduleSeveral(date) },
      onDismiss = { picking = null },
    )
  }
}

@Composable
private fun RescheduleLines(onPick: (RescheduleChoice) -> Unit) {
  RescheduleChoice.entries.forEach { choice -> MenuLine(choice.label) { onPick(choice) } }
}

/** One line of a menu, 48 dp tall, with the PC's › when it opens a list of its own. */
@Composable
fun MenuLine(text: String, submenu: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
  val colors = WaypointTheme.colors
  DropdownMenuItem(
    text = { Text(text, style = MaterialTheme.typography.bodyLarge) },
    onClick = onClick,
    trailingIcon = if (submenu) ({ Text("›", style = MaterialTheme.typography.titleLarge, color = colors.quiet) }) else null,
    colors = MenuDefaults.itemColors(textColor = colors.text, trailingIconColor = colors.quiet),
    contentPadding = PaddingValues(horizontal = 16.dp),
    modifier = modifier.heightIn(min = 48.dp),
  )
}

/** What is this?'s choices for a calendar event: the six types, then Hide this series (null). */
@Composable
fun WhatIsThisLines(onPick: (EventType?) -> Unit) {
  for (type in CalendarCorrections.TYPES) {
    MenuLine(CalendarCorrections.name(type), modifier = Modifier.testTag(TodoTags.type(type))) { onPick(type) }
  }
  WaypointMenuDivider()
  MenuLine(CalendarCorrections.HIDE_SERIES, modifier = Modifier.testTag(TodoTags.HIDE_SERIES)) { onPick(null) }
}

/**
 * Remind me before's choices for a calendar event's series: 15 minutes, 1 hour, The evening before, and No reminder
 * when the series has one ([current]).
 */
@Composable
fun RemindBeforeLines(current: Int?, onPick: (Int?) -> Unit) {
  for (minutes in CalendarCorrections.REMIND_CHOICES) {
    MenuLine(CalendarCorrections.remindChoice(minutes), modifier = Modifier.testTag(TodoTags.remind(minutes))) { onPick(minutes) }
  }
  if (current != null) {
    WaypointMenuDivider()
    MenuLine(CalendarCorrections.NO_REMINDER, modifier = Modifier.testTag(TodoTags.NO_REMINDER)) { onPick(null) }
  }
}

/** The PC's small one-field window: a title, a box, and Cancel then the main action, square and flat. */
@Composable
fun OneFieldDialog(
  title: String,
  initial: String,
  placeholder: String,
  confirm: String,
  onConfirm: (String) -> Unit,
  onDismiss: () -> Unit,
  problemOf: (String) -> String? = { null },
) {
  val colors = WaypointTheme.colors
  var text by remember { mutableStateOf(initial) }
  var problem by remember { mutableStateOf<String?>(null) }
  val go = {
    problem = problemOf(text)
    if (problem == null && text.isNotBlank()) onConfirm(text)
  }
  Dialog(onDismissRequest = onDismiss) {
    Surface(color = colors.background, contentColor = colors.text, shape = RectangleShape, modifier = Modifier.dialogIn().border(1.dp, colors.rule)) {
      Column(Modifier.widthIn(max = 400.dp).padding(18.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 12.dp))
        WaypointField(
          value = text,
          onValueChange = {
            text = it
            problem = null
          },
          placeholder = placeholder,
          keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
          keyboardActions = KeyboardActions(onDone = { go() }),
          modifier = Modifier.fillMaxWidth().testTag(TodoTags.DIALOG_FIELD),
        )
        AppearWith(problem) {
          Text(
            it,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.secondaryText,
            modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
          )
        }
        ButtonPair(confirm = confirm, onConfirm = go, onDismiss = onDismiss, confirmEnabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
      }
    }
  }
}

@Composable
private fun RenameDialog(item: Item, onRename: (String) -> Unit, onDismiss: () -> Unit) {
  OneFieldDialog(
    title = RowActions.RENAME,
    initial = item.title,
    placeholder = "Title",
    confirm = RowActions.RENAME,
    onConfirm = {
      onRename(it)
      onDismiss()
    },
    onDismiss = onDismiss,
  )
}

/** The PC's New filter window: a name such as Work, and Add. A name already used is said under the box. */
@Composable
fun NewFilterDialog(viewModel: TodoViewModel, onDismiss: () -> Unit) {
  val scope = rememberCoroutineScope()
  OneFieldDialog(
    title = TodoFilters.NEW_FILTER,
    initial = "",
    placeholder = TodoFilters.NAME_HINT,
    confirm = TodoFilters.ADD,
    problemOf = viewModel::filterProblem,
    onConfirm = { name -> scope.launch { if (viewModel.createFilter(name) == null) onDismiss() } },
    onDismiss = onDismiss,
  )
}

/** A filter's own menu, from a long press on it: Remove filter, for one of the user's own. */
@Composable
fun FilterMenu(expanded: Boolean, onRemove: () -> Unit, onDismiss: () -> Unit) {
  WaypointMenu(expanded = expanded, onDismissRequest = onDismiss) {
    MenuLine(TodoFilters.REMOVE_FILTER) {
      onDismiss()
      onRemove()
    }
  }
}

/** Copies the title, as the PC's Copy title does. Android 13 and up shows its own note, so the bar only speaks before that. */
private fun copy(context: Context, item: Item, viewModel: TodoViewModel) {
  context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(item.title, item.title))
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) viewModel.say(UiMessage(Messages.copied(item.title)))
}

/** For a filter's chip: what [TodoFilter] it is, for tests. */
internal fun TodoFilter?.tagKey(): String = this?.id?.toString() ?: "all"
