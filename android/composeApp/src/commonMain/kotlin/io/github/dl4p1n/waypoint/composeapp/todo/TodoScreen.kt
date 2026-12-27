package io.github.dl4p1n.waypoint.composeapp.todo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.composeapp.localNow
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointColors
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.sessions.SessionCard
import io.github.dl4p1n.waypoint.composeapp.ui.ActionMenu
import io.github.dl4p1n.waypoint.composeapp.ui.BottomSheet
import io.github.dl4p1n.waypoint.composeapp.ui.CenterDialog
import io.github.dl4p1n.waypoint.composeapp.ui.BarNote
import io.github.dl4p1n.waypoint.composeapp.ui.CaptureBar
import io.github.dl4p1n.waypoint.composeapp.ui.DoneBox
import io.github.dl4p1n.waypoint.composeapp.ui.EmptyLine
import io.github.dl4p1n.waypoint.composeapp.ui.Figure
import io.github.dl4p1n.waypoint.composeapp.ui.Figures
import io.github.dl4p1n.waypoint.composeapp.ui.FlatButton
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.Input
import io.github.dl4p1n.waypoint.composeapp.ui.MenuLine
import io.github.dl4p1n.waypoint.composeapp.ui.MenuOption
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.PanelRow
import io.github.dl4p1n.waypoint.composeapp.ui.PlusGlyph
import io.github.dl4p1n.waypoint.composeapp.ui.RowEnd
import io.github.dl4p1n.waypoint.composeapp.ui.RowMore
import io.github.dl4p1n.waypoint.composeapp.ui.SquareButton
import io.github.dl4p1n.waypoint.composeapp.ui.SubHeading
import io.github.dl4p1n.waypoint.composeapp.ui.TickBox
import io.github.dl4p1n.waypoint.composeapp.ui.TitleAndDetail
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBar
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.calmItem
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.composeapp.ui.MenuOptionLine
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.waiting.followUpOptions
import io.github.dl4p1n.waypoint.composeapp.waiting.StillWaitingMenu
import io.github.dl4p1n.waypoint.composeapp.waiting.WaitingForm
import io.github.dl4p1n.waypoint.composeapp.waiting.WaitingModel
import io.github.dl4p1n.waypoint.composeapp.waiting.rememberCopyFollowUp
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.session.SavedSpots
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.history.HistoryRules
import io.github.dl4p1n.waypoint.sessions.Activation
import io.github.dl4p1n.waypoint.sessions.SessionModel
import io.github.dl4p1n.waypoint.todo.EditWords
import io.github.dl4p1n.waypoint.todo.TodoBar
import io.github.dl4p1n.waypoint.todo.TodoGroup
import io.github.dl4p1n.waypoint.todo.TodoMark
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoRows
import io.github.dl4p1n.waypoint.todo.TodoState
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/**
 * To do on the iPhone, laid out as the Android app's To do: the top bar ("To do", today's date), the Light "Up
 * next" title, the figures strip (what's left today and the next thing at a time), then the rows by day, each day a
 * panel under its heading (Scheduled first), with Hide done on the first heading. The Undo bar sits over the capture
 * box at the bottom. A row is its done box (a dose's is its Took it), its title with the detail line, when it is on the
 * right, and the ⋯ for Rename, Edit, Mark as a dose and Delete. The + beside the date and Edit open the form
 * ([EditScreen]), which the shell shows over the page; due today or overdue gets a red bar, an exam coming up a white one. The logic is the shared
 * TodoModel.
 *
 * With [waiting], the ⋯ also has Android's Waiting on lines: Waiting on someone... for an open task or deadline, and
 * for one that's waiting, Copy follow-up draft, Still waiting and Not waiting anymore; a waiting row says who it's
 * waiting on and until when, and one not due back yet stays off the list until its day, as on Android.
 *
 * The calendars' events are rows here too, with the ⋯ of their own Android has ([EventMenu]): their name and date come
 * from the calendar, so they aren't renamed, edited or deleted here.
 *
 * [onSaveSpot] opens Save my spot, whose button sits under the figures as it does under Android's suggestion.
 */
@Composable
fun TodoScreen(model: TodoModel, topBar: PageBar, waiting: WaitingModel? = null, onSaveSpot: (() -> Unit)? = null, sessions: SessionModel? = null) {
  val all by model.state.collectAsState()
  val waitState = waiting?.state?.collectAsState()?.value
  val waits = waitState?.byItem.orEmpty()
  var menuFor by remember { mutableStateOf<ItemEntity?>(null) }
  var eventFor by remember { mutableStateOf<EventPick?>(null) }
  var renaming by remember { mutableStateOf<ItemEntity?>(null) }
  var waitFormFor by remember { mutableStateOf<ItemEntity?>(null) }
  var stillFor by remember { mutableStateOf<Waiting?>(null) }
  val copy = waiting?.let { rememberCopyFollowUp(it) }
  // One bar at a time: the newest news, To do's or Waiting on's, closes the other.
  LaunchedEffect(waitState?.bar) { if (waitState?.bar != null) model.closeBar() }
  LaunchedEffect(all.bar) { if (all.bar != null) waiting?.closeBar() }
  val colors = WaypointTheme.colors
  val now by produceState(localNow()) {
    while (true) {
      delay(30_000)
      value = localNow()
    }
  }
  // As on Android's To do, a row waiting on someone stays off until its follow-up day; Waiting on lists them all.
  val state = remember(all, waits, now.date) { all.copy(groups = TodoRows.withoutQuietWaits(all.groups, waits, now.date)) }

  Box(Modifier.fillMaxSize().background(colors.background)) {
    Column(Modifier.fillMaxSize()) {
      topBar(TodoWords.TO_DO) {
        if (state.topDate.isNotEmpty()) BarNote(state.topDate)
        SquareButton(EditWords.ADD_WITH_DETAILS, { model.openEdit() }, Modifier.size(48.dp)) { PlusGlyph() }
      }
      LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "title") { PageTitle(TodoWords.PAGE_TITLE) }
        if (state.loaded) item(key = "figures") { Figures(figures(state, now), calmItem().padding(top = 14.dp)) }
        if (state.loaded && onSaveSpot != null) {
          item(key = "save-spot") {
            Row(calmItem().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp)) { OutlinedButton(SavedSpots.TITLE, onSaveSpot, small = true) }
          }
        }
        if (sessions != null) item(key = "session") { SessionCard(sessions) }
        if (state.isEmpty) item(key = "empty") { EmptyLine(TodoWords.EMPTY, calmItem().padding(top = 16.dp)) }
        state.groups.forEachIndexed { index, group ->
          val toggle: (@Composable RowScope.() -> Unit)? = if (index == 0) ({ HideDone(state, model::setHideDone) }) else null
          groupItems(group, state, toggle, waits, onToggle = model::toggleDone, onMenu = { if (it.id in state.events) eventFor = EventPick(it) else menuFor = it })
        }
      }
      // Waiting on's own bar, after a change from the ⋯.
      Appearing(waitState?.bar?.takeIf { state.bar == null }) { bar -> UndoBar(bar.text, showUndo = false, onUndo = {}, onClose = { waiting?.closeBar() }) }
      Appearing(state.bar) { bar -> TodoUndoBar(bar, model) }
      CaptureBar(TodoWords.CAPTURE_HINT, onAdd = model::add, description = "Add to To do", multiLine = true)
    }

    EventMenu(eventFor, model, onSub = { eventFor = it }, onClose = { eventFor = null })
    RowMenu(
      menuFor,
      matched = menuFor?.let { it.id in all.matched } ?: false,
      waits =
        if (waiting != null) {
          { item, close ->
            WaitLines(
              item,
              waits[item.id],
              waiting,
              onCopy = { wait ->
                close()
                copy?.invoke(wait)
              },
              onStill = { wait ->
                close()
                stillFor = wait
              },
              onForm = {
                close()
                waitFormFor = item
              },
              onStopped = close,
            )
          }
        } else {
          null
        },
      onStart = sessions?.let { { item, tiny -> menuFor = null; it.start(item.id, tiny) } },
      onTookIt = { item ->
        menuFor = null
        model.toggleDone(item)
      },
      onRename = { item ->
        menuFor = null
        renaming = item
      },
      onEdit = { item ->
        menuFor = null
        model.openEdit(item.id)
      },
      onDose = { item ->
        menuFor = null
        model.setDose(item, !Doses.isDose(item))
      },
      onDelete = { item ->
        menuFor = null
        model.delete(item)
      },
      onNotTheSame = { item ->
        menuFor = null
        model.notTheSame(item)
      },
      onClose = { menuFor = null },
    )
    RenameSheet(
      renaming,
      onSave = { item, title ->
        model.rename(item, title)
        renaming = null
      },
      onClose = { renaming = null },
    )
    if (waiting != null) {
      WaitingForm(waitFormFor, waiting, onClose = { waitFormFor = null })
      StillWaitingMenu(stillFor, waiting, onClose = { stillFor = null })
    }
  }
}

/** To do's bar: what happened, Undo, and a correction's "Also for 2 like it" when other series share the title. */
@Composable
internal fun TodoUndoBar(bar: TodoBar, model: TodoModel) {
  UndoBar(bar.text, if (bar.undo != null) "Undo" else null, onAction = model::undo, onClose = model::closeBar, second = bar.also?.label, onSecond = model::runAlso)
}

/**
 * The figures strip, from what's on To do: how many open items are due today, and the next one today at a time
 * that hasn't passed (a dash when there's none). The iPhone has no budget yet, so it has no money figure.
 */
internal fun figures(state: TodoState, now: LocalDateTime): List<Figure> {
  val today = state.today ?: return emptyList()
  val open = state.groups.flatMap { it.rows }.filter { !it.done && it.dueOn == today }
  val next =
    open
      .filter { item -> item.dueAt.let { it != null && (now.date != today || it >= LocalTime(now.hour, now.minute)) } }
      .minByOrNull { it.dueAt!! }
  val left = Figure(open.size.toString(), "left today")
  if (next == null) return listOf(left, Figure("–", "nothing else at a time today"))
  val (clock, half) = TodoWords.time(next.dueAt!!).split(' ').let { it[0] to it.getOrNull(1) }
  return listOf(left, Figure(clock, "next: ${next.title}", unit = half))
}

/** Hide done, on the first day's heading: the small check box and "Hide 2 done" in quiet words. */
@Composable
private fun HideDone(state: TodoState, onHideDone: (Boolean) -> Unit) {
  Row(
    Modifier.heightIn(min = 44.dp).focusOutline().toggleable(state.hideDone, role = Role.Checkbox, onValueChange = onHideDone).padding(start = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    TickBox(state.hideDone, size = 16.dp)
    Words(state.hideDoneLabel, WaypointTheme.type.labelMedium, color = WaypointTheme.colors.quiet)
  }
}

/** A day: its heading, then "Scheduled" and its panel, then "To do" and its panel, each sub-heading only when it helps. */
private fun LazyListScope.groupItems(
  group: TodoGroup,
  state: TodoState,
  trailing: (@Composable RowScope.() -> Unit)?,
  waits: Map<Long, Waiting>,
  onToggle: (ItemEntity) -> Unit,
  onMenu: (ItemEntity) -> Unit,
) {
  val overdue = group.label == "Overdue"
  item(key = "group-${group.label}") { Box(calmItem()) { GroupHeading(group.label, trailing) } }
  if (group.showsScheduledHeading) item(key = "scheduled-${group.label}") { Box(calmItem()) { SubHeading(TodoWords.SCHEDULED) } }
  group.scheduled.forEachIndexed { at, row ->
    item(key = row.id) { ItemRow(row, state.events[row.id], state.today, overdue, last = at == group.scheduled.lastIndex, waits[row.id], onToggle, onMenu, calmItem()) }
  }
  if (group.showsTodoHeading) item(key = "todo-${group.label}") { Box(calmItem()) { SubHeading(TodoWords.TO_DO) } }
  group.todo.forEachIndexed { at, row -> item(key = row.id) { ItemRow(row, state.events[row.id], state.today, overdue, last = at == group.todo.lastIndex, waits[row.id], onToggle, onMenu, calmItem()) } }
}

/** The bar a row gets: red when it's due today (as Android's Urgent) or overdue, white for an exam soon, else none. */
internal fun markColor(item: ItemEntity, today: LocalDate?, colors: WaypointColors): Color? {
  if (item.done || today == null) return null
  val mark = TodoRows.mark(item, today)
  return when {
    !mark.standsOut -> null
    mark == TodoMark.Soon -> colors.soon
    else -> colors.urgent
  }
}

/** When, on the row's right: its time, or for an overdue row the day it was due. */
private fun whenText(item: ItemEntity, overdue: Boolean): String? =
  if (overdue) item.dueOn?.let(TodoWords::day) else item.dueAt?.let(TodoWords::time)

/**
 * A row in its day's panel: the bar, the box, the title (SemiBold when marked, grey and crossed out when done) with
 * its detail line, when on the right, and the ⋯. Only the box finishes a row.
 */
@Composable
private fun ItemRow(
  item: ItemEntity,
  event: CalendarTodoRow?,
  today: LocalDate?,
  overdue: Boolean,
  last: Boolean,
  wait: Waiting?,
  onToggle: (ItemEntity) -> Unit,
  onMenu: (ItemEntity) -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = WaypointTheme.colors
  val mark = markColor(item, today, colors)
  // As on Android, the wait comes after the rest: "Waiting on Prof. Quill until Thu, Nov 12".
  val detail = listOfNotNull(TodoRows.underTitle(item, event).ifEmpty { null }, WaitingOn.detail(wait)).joinToString("  ·  ")
  // The box says the whole row, the bar's meaning too ("Overdue", "Due today"), since the bar is only seen.
  val spoken = TodoRows.spokenName(item.title, detail, whenText(item, overdue), today?.let { TodoRows.mark(item, it) })
  PanelRow(last = last, modifier = modifier, mark = mark, padding = PaddingValues(start = 4.dp, end = 0.dp)) {
    Box(
      Modifier.size(44.dp)
        .focusOutline()
        .toggleable(value = item.done, role = Role.Checkbox, onValueChange = { onToggle(item) })
        .semantics {
          contentDescription = spoken
          stateDescription = if (item.done) "Done" else "Not done"
        },
      contentAlignment = Alignment.Center,
    ) {
      DoneBox(done = item.done)
    }
    TitleAndDetail(
      item.title,
      detail,
      Modifier.padding(start = 8.dp, top = 10.dp, bottom = 10.dp),
      titleStyle = WaypointTheme.type.bodyLarge.copy(fontWeight = if (mark != null) FontWeight.SemiBold else FontWeight.Normal),
      titleColor = if (item.done) colors.finished else colors.text,
      strike = item.done,
    )
    RowEnd(whenText(item, overdue))
    RowMore("More for ${item.title}") { onMenu(item) }
  }
}

/**
 * The row's ⋯ for [item], while it isn't null: a sheet sliding up from the bottom with what can be done to it here,
 * in Android's order: Took it for a dose, Rename, Edit, Mark as a dose (or Not a dose) for one that repeats, then
 * [waits] (Waiting on's lines, when there are any), then Delete set apart. One that shows for a calendar event too
 * ([matched]) ends with Not the same.
 */
@Composable
private fun BoxScope.RowMenu(
  item: ItemEntity?,
  matched: Boolean,
  waits: (@Composable (item: ItemEntity, close: () -> Unit) -> Unit)? = null,
  onStart: ((ItemEntity, tiny: Boolean) -> Unit)? = null,
  onTookIt: (ItemEntity) -> Unit,
  onRename: (ItemEntity) -> Unit,
  onEdit: (ItemEntity) -> Unit,
  onDose: (ItemEntity) -> Unit,
  onDelete: (ItemEntity) -> Unit,
  onNotTheSame: (ItemEntity) -> Unit,
  onClose: () -> Unit,
) {
  BottomSheet(item, onClose, heading = { it.title }) { shown ->
    val dose = Doses.isDose(shown)
    if (dose && !shown.done) MenuLine(Doses.TOOK_IT) { onTookIt(shown) }
    if (onStart != null && !dose && !shown.done) {
      MenuLine(Activation.START_NOW) { onStart(shown, false) }
      MenuLine(Activation.START_TINY) { onStart(shown, true) }
    }
    MenuLine("Rename") { onRename(shown) }
    if (!shown.done) MenuLine(EditWords.EDIT_TITLE) { onEdit(shown) }
    if (Doses.canMark(shown)) MenuLine(if (dose) Doses.NOT_A_DOSE else Doses.MARK_AS_DOSE) { onDose(shown) }
    waits?.invoke(shown, onClose)
    Rule(Modifier.padding(vertical = 4.dp))
    MenuLine("Delete") { onDelete(shown) }
    if (matched) {
      Rule(Modifier.padding(vertical = 4.dp))
      MenuLine(CalendarCorrections.NOT_THE_SAME) { onNotTheSame(shown) }
    }
    MenuLine("Cancel", onClose)
    Spacer(Modifier.height(8.dp))
  }
}

/** A calendar event whose ⋯ is open, and which of its lists shows. */
private data class EventPick(val item: ItemEntity, val sub: EventSub = EventSub.None)

private sealed interface EventSub {
  data object None : EventSub

  data object Types : EventSub

  /** Remind me before's choices. [current] is the series' own, null when it has none, for No reminder. */
  data class Remind(val current: Int?) : EventSub
}

/**
 * A calendar event's ⋯, in Android's order: Mark done (or Reopen), What is this? (its type, or Hide this series),
 * Remind me before and Copy title. The two with choices swap the menu for them, as on Week.
 */
@Composable
private fun BoxScope.EventMenu(pick: EventPick?, model: TodoModel, onSub: (EventPick) -> Unit, onClose: () -> Unit) {
  @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
  val scope = rememberCoroutineScope()
  ActionMenu(
    pick,
    onClose,
    heading = { it.item.title },
    options = { shown ->
      val item = shown.item
      when (val sub = shown.sub) {
        EventSub.None ->
          listOf(
            MenuOption(if (item.done) "Reopen" else "Mark done", { model.toggleDone(item) }),
            MenuOption("${CalendarCorrections.WHAT_IS_THIS} ›", { onSub(EventPick(item, EventSub.Types)) }, startsGroup = true),
            MenuOption("${CalendarCorrections.REMIND_BEFORE} ›", { scope.launch { onSub(EventPick(item, EventSub.Remind(model.seriesRemindBefore(item)))) } }),
            MenuOption(HistoryRules.COPY_TITLE, {
              clipboard.setText(AnnotatedString(item.title))
              model.say(TodoWords.copied(item.title))
            }),
          )
        EventSub.Types ->
          CalendarCorrections.TYPES.map { type -> MenuOption(CalendarCorrections.name(type), { model.correct(item, type) }) } +
            MenuOption(CalendarCorrections.HIDE_SERIES, { model.correct(item, null) }, startsGroup = true)
        is EventSub.Remind ->
          CalendarCorrections.REMIND_CHOICES.map { minutes -> MenuOption(CalendarCorrections.remindChoice(minutes), { model.remindBefore(item, minutes) }) } +
            listOfNotNull(MenuOption(CalendarCorrections.NO_REMINDER, { model.remindBefore(item, null) }, startsGroup = true).takeIf { sub.current != null })
      }
    },
  )
}

/** Rename [item], while it isn't null: the title in a box with the keyboard up, Save and Cancel, as Android's rename. */
@Composable
private fun BoxScope.RenameSheet(item: ItemEntity?, onSave: (ItemEntity, String) -> Unit, onClose: () -> Unit) {
  CenterDialog(item, onClose, heading = { "Rename" }) { shown ->
    var field by remember(shown.id) { mutableStateOf(TextFieldValue(shown.title, TextRange(shown.title.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(shown.id) { focus.requestFocus() }
    Input(field, { field = it }, Modifier.fillMaxWidth().focusRequester(focus), description = "Title", onAction = { onSave(shown, field.text) })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
      FlatButton("Cancel", onClose)
      FlatButton("Save", { onSave(shown, field.text) }, main = true)
    }
  }
}

/**
 * Waiting on's part of the ⋯, as Android's: for a top item that's waiting, Copy follow-up draft, Still waiting and
 * Not waiting anymore; for an open task or deadline that isn't, Waiting on someone....
 */
@Composable
private fun WaitLines(
  item: ItemEntity,
  wait: Waiting?,
  model: WaitingModel,
  onCopy: (Waiting) -> Unit,
  onStill: (Waiting) -> Unit,
  onForm: () -> Unit,
  onStopped: () -> Unit,
) {
  when {
    wait != null && item.parentItemId == null ->
      followUpOptions(wait, model, onCopy = { onCopy(wait) }, onStill = { onStill(wait) }).forEach { option ->
        MenuOptionLine(option) {
          // Copy and Still waiting close the menu themselves; Not waiting anymore closes it here.
          option.onClick()
          if (option.text == WaitingOn.NOT_WAITING) onStopped()
        }
      }
    wait == null && WaitingOn.canWait(item) -> MenuLine(WaitingOn.WAITING_ON_SOMEONE, onForm)
  }
}

