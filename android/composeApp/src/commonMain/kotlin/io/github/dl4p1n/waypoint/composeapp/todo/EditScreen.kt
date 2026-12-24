package io.github.dl4p1n.waypoint.composeapp.todo

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.ActionMenu
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.BackGlyph
import io.github.dl4p1n.waypoint.composeapp.ui.ChoiceChip
import io.github.dl4p1n.waypoint.composeapp.ui.DayPicking
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.FoldingRows
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.Loaded
import io.github.dl4p1n.waypoint.composeapp.ui.MenuOption
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayDialog
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayRequest
import io.github.dl4p1n.waypoint.composeapp.ui.PickTimeDialog
import io.github.dl4p1n.waypoint.composeapp.ui.PickTimeRequest
import io.github.dl4p1n.waypoint.composeapp.ui.PrimaryButton
import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.SquareButton
import io.github.dl4p1n.waypoint.composeapp.ui.ToggleRow
import io.github.dl4p1n.waypoint.composeapp.ui.TopBar
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.blockTaps
import io.github.dl4p1n.waypoint.composeapp.ui.calmColor
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.todo.EditModel
import io.github.dl4p1n.waypoint.todo.EditState
import io.github.dl4p1n.waypoint.todo.EditWords
import io.github.dl4p1n.waypoint.todo.ItemDraft
import io.github.dl4p1n.waypoint.todo.ItemForm
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus

/** Every target on this screen is at least this tall (look.md: 48dp on the phones). */
private val Target = 48.dp

/** In from the screen's sides, as the pages' panels are. */
private val Sides = Modifier.padding(start = PageMargins.Start, end = PageMargins.End)

/** Which time the time picker is open for. */
private enum class TimeOf { Start, End }

/**
 * The add and edit form on the iPhone, with the Android app's fields and words: the title, its type, date, time (and
 * end, for an event), repeat and how often, Remind me, Keep reminding me, and a saved item's steps, then Add or Save
 * at the bottom, over the keyboard. What stops a save is said just above the button. The ⋯ has Mark done (or Took it,
 * or Reopen), Stop reminders and Delete. The logic is the shared [EditModel]; the shell shows this over the page
 * while one is open.
 */
@Composable
fun EditScreen(model: EditModel) {
  val state by model.state.collectAsState()
  val colors = WaypointTheme.colors
  val focus = LocalFocusManager.current
  var menuOpen by remember { mutableStateOf(false) }
  var pickingDay by remember { mutableStateOf(false) }
  var pickingTime by remember { mutableStateOf<TimeOf?>(null) }
  val draft = state.draft
  // The box it was opened from (capture, Find) lets go of the keyboard.
  LaunchedEffect(Unit) { focus.clearFocus() }

  Box(Modifier.fillMaxSize().blockTaps().background(colors.background)) {
    Column(Modifier.fillMaxSize()) {
      TopBar(
        lead = { SquareButton("Back", model::close, Modifier.size(Target)) { BackGlyph() } },
        label = if (model.itemId == 0L) EditWords.ADD_TITLE else EditWords.EDIT_TITLE,
        labelColor = colors.text,
        heading = true,
      ) {
        state.original?.let { item ->
          SquareButton("More for ${item.title}", { menuOpen = true }, Modifier.size(Target)) { Words("⋯", WaypointTheme.type.bodyLarge.copy(fontSize = 18.sp)) }
        }
      }
      Loaded(state.loaded, Modifier.fillMaxWidth().weight(1f)) {
        Column(
          Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            // A tap beside the fields puts the keyboard away; the number one has no key for it.
            .pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }
            .padding(top = 8.dp, bottom = 24.dp)
        ) {
          Field(
            draft.title,
            { title -> model.edit { it.copy(title = title) } },
            Sides.fillMaxWidth(),
            label = EditWords.TITLE,
            singleLine = false,
            imeAction = ImeAction.Default,
            minHeight = Target,
          )
          Section(EditWords.TYPE)
          Chips(ItemForm.kinds, draft.kind, { it.name }, model::setKind)

          Section(EditWords.DATE)
          DateChoices(draft, model.today(), model::setDate) {
            focus.clearFocus()
            pickingDay = true
          }

          val starts = if (draft.kind == ItemKind.Event) EditWords.STARTS else EditWords.TIME
          Section(starts)
          TimeChoice(starts, draft.time, EditWords.ADD_A_TIME, onPick = {
            focus.clearFocus()
            pickingTime = TimeOf.Start
          }) {
            model.edit { it.copy(time = null) }
          }
          Reveal(ItemForm.hasEnd(draft.kind)) {
            Column {
              Section(EditWords.ENDS)
              TimeChoice(EditWords.ENDS, draft.endTime, EditWords.ADD_AN_END_TIME, onPick = {
                focus.clearFocus()
                pickingTime = TimeOf.End
              }) {
                model.edit { it.copy(endTime = null) }
              }
            }
          }

          Section(EditWords.REPEAT)
          Chips(ItemForm.repeats, draft.repeatUnit, EditWords::repeatLabel) { unit -> model.edit { it.copy(repeatUnit = unit) } }
          Appearing(draft.repeatUnit) { unit -> RepeatEvery(unit, draft.repeatInterval) { n -> model.edit { it.copy(repeatInterval = n) } } }

          Section(EditWords.REMIND_ME)
          val choices = ItemForm.remindChoices(draft.kind)
          Chips(choices, choices.firstOrNull { it.minutesBefore == draft.remindBeforeMinutes }, { it.label }) { choice ->
            model.edit { it.copy(remindBeforeMinutes = choice.minutesBefore) }
          }
          Box(Modifier.padding(top = 16.dp)) {
            ToggleRow(EditWords.KEEP_REMINDING, draft.keepReminding, { on -> model.edit { it.copy(keepReminding = on) } }, last = true)
          }

          if (state.canHaveSteps) Steps(model)
        }
      }
      SaveBar(state, isNew = model.itemId == 0L) {
        focus.clearFocus()
        model.save()
      }
    }

    ActionMenu(menuOpen, { menuOpen = false }, heading = state.original?.title, options = menuOptions(state, model))
    PickDayDialog(
      if (pickingDay) PickDayRequest(draft.title, draft.date ?: model.today(), asksForTime = false, confirm = DayPicking.CHOOSE) else null,
      model.today(),
      onPicked = { day, _ -> model.setDate(day) },
      onDismiss = { pickingDay = false },
    )
    PickTimeDialog(
      pickingTime?.let { PickTimeRequest(initial = if (it == TimeOf.Start) draft.time else draft.endTime) },
      onPicked = { time ->
        val which = pickingTime
        model.edit { if (which == TimeOf.End) it.copy(endTime = time) else it.copy(time = time) }
      },
      onDismiss = { pickingTime = null },
    )
  }
}

private fun menuOptions(state: EditState, model: EditModel): List<MenuOption> =
  listOfNotNull(
    MenuOption(model.finishLabel(), model::finishOrReopen),
    if (state.mayHaveReminders) MenuOption("Stop reminders", model::stopReminders) else null,
    MenuOption("Delete", model::delete, startsGroup = true),
  )

/** The label over a part of the form, which VoiceOver can jump between. */
@Composable
private fun Section(label: String) {
  Words(label, WaypointTheme.type.titleSmall, Sides.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp).semantics { heading() }, color = WaypointTheme.colors.secondaryText)
}

@Composable
private fun <T> Chips(options: List<T>, selected: T?, label: (T) -> String, onPick: (T) -> Unit) {
  FlowRow(Sides.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    options.forEach { option -> ChoiceChip(label(option), option == selected, { onPick(option) }, Modifier.heightIn(min = Target)) }
  }
}

/** No date (for a task only), Today and Tomorrow at a tap, and the calendar for anything else. */
@Composable
private fun DateChoices(draft: ItemDraft, today: LocalDate, onPick: (LocalDate?) -> Unit, onCalendar: () -> Unit) {
  val quick = buildList<Pair<String, LocalDate?>> {
    if (draft.kind == ItemKind.Task) add(EditWords.NO_DATE to null)
    add(EditWords.TODAY to today)
    add(EditWords.TOMORROW to today.plus(1, DateTimeUnit.DAY))
  }
  val other = draft.date?.takeIf { date -> quick.none { it.second == date } }
  FlowRow(Sides.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    quick.forEach { (label, date) -> ChoiceChip(label, draft.date == date, { onPick(date) }, Modifier.heightIn(min = Target)) }
    ChoiceChip(other?.let(TodoWords::day) ?: "${DayPicking.TITLE}...", other != null, onCalendar, Modifier.heightIn(min = Target))
  }
}

/** A time, or the words to add one; the ✕ beside it takes it off again. [of] names it for VoiceOver ("Ends, 3:00 PM"). */
@Composable
private fun TimeChoice(of: String, time: LocalTime?, empty: String, onPick: () -> Unit, onClear: () -> Unit) {
  Row(Sides.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    val shown = time?.let(TodoWords::time)
    OutlinedButton(shown ?: empty, onPick, Modifier.heightIn(min = Target), description = shown?.let { "$of, $it" } ?: empty)
    Reveal(time != null, sideways = true) {
      LinkButton("✕", onClear, Modifier.padding(start = 4.dp).size(Target), description = "Clear ${shown.orEmpty()}".trim())
    }
  }
}

/** "Every 2 weeks", under the repeat choices once there is one. */
@Composable
private fun RepeatEvery(unit: RecurrenceUnit, interval: Int, onChange: (Int) -> Unit) {
  var typed by remember(interval) { mutableStateOf(interval.toString()) }
  Row(Sides.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Words(EditWords.EVERY, WaypointTheme.type.bodyLarge)
    Field(
      typed,
      { text ->
        typed = text.filter { it in '0'..'9' }.take(2)
        typed.toIntOrNull()?.takeIf { it > 0 }?.let(onChange)
      },
      Modifier.width(80.dp),
      description = EditWords.howMany(unit),
      keyboardType = KeyboardType.Number,
      minHeight = Target,
    )
    Words(EditWords.repeatWord(unit, interval), WaypointTheme.type.bodyLarge)
  }
}

/** An item's steps, and a box to add one by hand. Each is kept as soon as it's added, whether or not the form is saved. */
@Composable
private fun Steps(model: EditModel) {
  val steps by remember(model) { model.steps }.collectAsState(emptyList())
  val colors = WaypointTheme.colors
  var typed by remember { mutableStateOf("") }
  val add = {
    if (typed.isNotBlank()) {
      model.addStep(typed)
      typed = ""
    }
  }
  Section(EditWords.STEPS)
  FoldingRows(steps, key = { it.id }) { step, _ ->
    Words(
      step.title,
      WaypointTheme.type.bodyLarge,
      Sides.fillMaxWidth().padding(vertical = 6.dp),
      color = calmColor(if (step.done) colors.finished else colors.text),
      strike = step.done,
    )
  }
  Row(Sides.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Field(typed, { typed = it }, Modifier.weight(1f), hint = EditWords.ADD_A_STEP, several = true, onAction = add, minHeight = Target)
    OutlinedButton(EditWords.ADD, add, Modifier.heightIn(min = Target), enabled = typed.isNotBlank(), description = EditWords.ADD_A_STEP)
  }
}

/** What's wrong, if anything, over the form's one main button, so it's seen wherever the form is scrolled to. */
@Composable
private fun SaveBar(state: EditState, isNew: Boolean, onSave: () -> Unit) {
  val colors = WaypointTheme.colors
  Column(Modifier.fillMaxWidth().background(colors.background)) {
    Rule()
    Appearing(state.problem) { problem ->
      Words(problem, WaypointTheme.type.bodyLarge, Sides.fillMaxWidth().padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = colors.urgent)
    }
    PrimaryButton(
      if (isNew) EditWords.ADD else EditWords.SAVE,
      onSave,
      Sides.padding(vertical = 10.dp).fillMaxWidth().heightIn(min = Target),
      enabled = state.loaded && !state.saving,
    )
  }
}
