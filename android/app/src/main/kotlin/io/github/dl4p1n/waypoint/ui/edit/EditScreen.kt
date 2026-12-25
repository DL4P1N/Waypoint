package io.github.dl4p1n.waypoint.ui.edit

import io.github.dl4p1n.waypoint.ui.common.CalmRows
import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.calmColor
import io.github.dl4p1n.waypoint.ui.common.settleIn
import io.github.dl4p1n.waypoint.ui.common.rememberArrivals
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import io.github.dl4p1n.waypoint.ui.common.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ItemRules
import io.github.dl4p1n.waypoint.core.RecurrenceUnit
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.BackButton
import io.github.dl4p1n.waypoint.ui.common.PickDayDialog
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import io.github.dl4p1n.waypoint.core.PickDate
import io.github.dl4p1n.waypoint.core.RescheduleChoice
import io.github.dl4p1n.waypoint.core.RowAction
import io.github.dl4p1n.waypoint.core.RowActions
import io.github.dl4p1n.waypoint.data.extras.isDose
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.ui.common.PickTimeDialog
import io.github.dl4p1n.waypoint.todo.EditWords
import io.github.dl4p1n.waypoint.todo.ItemDraft
import io.github.dl4p1n.waypoint.todo.ItemForm
import java.time.LocalTime
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toJavaLocalTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalTime

object EditTags {
  const val TITLE = "edit-title"
  const val SAVE = "edit-save"
  const val PROBLEM = "edit-problem"
  const val INTERVAL = "edit-interval"
  const val STEP = "edit-step"
  const val ADD_STEP = "edit-add-step"
}

@Composable
fun EditRoute(viewModel: EditViewModel, onClose: () -> Unit) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  LaunchedEffect(state.closed) { if (state.closed) onClose() }
  if (!state.loaded) return
  EditScreen(state, viewModel, onClose)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditScreen(state: EditUiState, viewModel: EditViewModel, onClose: () -> Unit) {
  val draft = state.draft
  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text(if (state.isNew) EditWords.ADD_TITLE else EditWords.EDIT_TITLE, modifier = Modifier.semantics { heading() }) },
        navigationIcon = { BackButton("Back", Modifier.padding(start = PageMargins.Start - 4.dp, end = 4.dp), onBack = onClose) },
        actions = { if (!state.isNew) EditMenu(state, viewModel) },
      )
    },
    bottomBar = {
      Surface(tonalElevation = 3.dp) {
        Button(
          onClick = viewModel::save,
          enabled = !state.saving,
          modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(16.dp).heightIn(min = 56.dp).testTag(EditTags.SAVE),
        ) {
          Text(if (state.isNew) EditWords.ADD else EditWords.SAVE, style = MaterialTheme.typography.titleMedium)
        }
      }
    },
  ) { padding ->
    Column(
      Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      OutlinedTextField(
        value = draft.title,
        onValueChange = { title -> viewModel.edit { it.copy(title = title) } },
        label = { Text(EditWords.TITLE) },
        minLines = 1,
        maxLines = 6,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.fillMaxWidth().testTag(EditTags.TITLE),
      )

      Section(EditWords.TYPE)
      Chips(ItemForm.kinds, selected = draft.kind, label = { it.name }, onPick = viewModel::setKind)

      Section(EditWords.DATE)
      DateChoices(draft, viewModel)

      Section(if (draft.kind == ItemKind.Event) EditWords.STARTS else EditWords.TIME)
      TimeChoice(draft.time?.toJavaLocalTime(), onPick = { time -> viewModel.edit { it.copy(time = time?.toKotlinLocalTime()) } }, empty = EditWords.ADD_A_TIME)
      Appear(ItemForm.hasEnd(draft.kind)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Section(EditWords.ENDS)
          TimeChoice(draft.endTime?.toJavaLocalTime(), onPick = { time -> viewModel.edit { it.copy(endTime = time?.toKotlinLocalTime()) } }, empty = EditWords.ADD_AN_END_TIME)
        }
      }

      Section(EditWords.REPEAT)
      RepeatChoices(draft, viewModel)

      Section(EditWords.REMIND_ME)
      Chips(
        ItemForm.remindChoices(draft.kind),
        selected = ItemForm.remindChoices(draft.kind).first { it.minutesBefore == draft.remindBeforeMinutes },
        label = { it.label },
        onPick = { choice -> viewModel.edit { it.copy(remindBeforeMinutes = choice.minutesBefore) } },
      )

      Row(
        Modifier.fillMaxWidth()
          .heightIn(min = 56.dp)
          .toggleable(value = draft.keepReminding, role = Role.Switch, onValueChange = { on -> viewModel.edit { it.copy(keepReminding = on) } }),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(EditWords.KEEP_REMINDING, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = draft.keepReminding, onCheckedChange = null)
      }

      Appear(state.canHaveSteps) { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Steps(viewModel) } }

      AppearWith(state.problem) {
        Text(
          it,
          color = MaterialTheme.colorScheme.error,
          style = MaterialTheme.typography.bodyLarge,
          modifier = Modifier.padding(vertical = 8.dp).testTag(EditTags.PROBLEM).semantics { liveRegion = LiveRegionMode.Polite },
        )
      }
    }
  }
}

@Composable
private fun Section(label: String) {
  Text(
    label,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(top = 12.dp).semantics { heading() },
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(options: List<T>, selected: T?, label: (T) -> String, onPick: (T) -> Unit) {
  FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    options.forEach { option ->
      FilterChip(
        selected = option == selected,
        onClick = { onPick(option) },
        label = { Text(label(option)) },
        modifier = Modifier.heightIn(min = 48.dp),
      )
    }
  }
}

/** No date (for a task only), Today and Tomorrow at a tap, and the calendar for anything else. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DateChoices(draft: ItemDraft, viewModel: EditViewModel) {
  var picking by remember { mutableStateOf(false) }
  val today = viewModel.today()
  val quick = listOfNotNull<Pair<String, LocalDate?>>(
    if (draft.kind == ItemKind.Task) EditWords.NO_DATE to null else null,
    EditWords.TODAY to today,
    EditWords.TOMORROW to today.plus(1, DateTimeUnit.DAY),
  )
  val other = draft.date?.takeIf { date -> quick.none { it.second == date } }?.toJavaLocalDate()
  FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    quick.forEach { (label, date) ->
      FilterChip(selected = draft.date == date, onClick = { viewModel.setDate(date) }, label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp))
    }
    FilterChip(
      selected = other != null,
      onClick = { picking = true },
      label = { Text(other?.let(Formats::day) ?: RescheduleChoice.PickADate.label) },
      modifier = Modifier.heightIn(min = 48.dp).semantics { if (other != null) contentDescription = "${Formats.day(other)}, pick another date" },
    )
  }
  if (picking) PickDayDialog(title = draft.title, initial = (draft.date ?: today).toJavaLocalDate(), today = today.toJavaLocalDate(), asksForTime = false, confirm = PickDate.CHOOSE, onPicked = { date, _ -> viewModel.setDate(date.toKotlinLocalDate()) }, onDismiss = { picking = false })
}

@Composable
private fun TimeChoice(time: LocalTime?, onPick: (LocalTime?) -> Unit, empty: String) {
  var picking by remember { mutableStateOf(false) }
  Row(verticalAlignment = Alignment.CenterVertically) {
    OutlinedButton(onClick = { picking = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(time?.let(Formats::time) ?: empty) }
    AppearWith(time, fold = false) { shown ->
      IconButton(onClick = { onPick(null) }) { Icon(painterResource(R.drawable.ic_close), contentDescription = "Clear ${Formats.time(shown)}") }
    }
  }
  if (picking) PickTimeDialog(time, onPicked = onPick, onDismiss = { picking = false })
}

/** None, or every so many days, weeks or months. */
@Composable
private fun RepeatChoices(draft: ItemDraft, viewModel: EditViewModel) {
  Chips(
    ItemForm.repeats,
    selected = draft.repeatUnit,
    label = EditWords::repeatLabel,
    onPick = { unit -> viewModel.edit { it.copy(repeatUnit = unit) } },
  )
  AppearWith(draft.repeatUnit) { unit -> RepeatEvery(draft, unit, viewModel) }
}

/** "Every 2 weeks", under the repeat choices once there is one. */
@Composable
private fun RepeatEvery(draft: ItemDraft, unit: RecurrenceUnit, viewModel: EditViewModel) {
  var typed by remember(draft.repeatInterval) { mutableStateOf(draft.repeatInterval.toString()) }
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(EditWords.EVERY, style = MaterialTheme.typography.bodyLarge)
    OutlinedTextField(
      value = typed,
      onValueChange = { text ->
        typed = text.filter(Char::isDigit).take(2)
        typed.toIntOrNull()?.takeIf { it > 0 }?.let { n -> viewModel.edit { it.copy(repeatInterval = n) } }
      },
      singleLine = true,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
      modifier = Modifier.width(80.dp).testTag(EditTags.INTERVAL).semantics { contentDescription = EditWords.howMany(unit) },
    )
    Text(EditWords.repeatWord(unit, draft.repeatInterval), style = MaterialTheme.typography.bodyLarge)
  }
}

@Composable
private fun EditMenu(state: EditUiState, viewModel: EditViewModel) {
  val item = state.original ?: return
  var expanded by remember { mutableStateOf(false) }
  Box {
    IconButton(onClick = { expanded = true }) { Icon(painterResource(R.drawable.ic_more), contentDescription = "More for ${item.title}") }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
      DropdownMenuItem(
        text = { Text(RowActions.label(if (item.done) RowAction.Reopen else RowAction.Done, dose = Doses.isDose(item))) },
        onClick = {
          expanded = false
          viewModel.finishOrReopen()
        },
      )
      if (ItemRules.mayHaveReminders(item)) {
        DropdownMenuItem(
          text = { Text(RowActions.STOP_REMINDERS) },
          onClick = {
            expanded = false
            viewModel.stopReminders()
          },
        )
      }
      HorizontalDivider()
      DropdownMenuItem(
        text = { Text(RowActions.DELETE) },
        onClick = {
          expanded = false
          viewModel.delete()
        },
      )
    }
  }
}

/**
 * An item's steps, and a box to add one by hand. The PC makes steps only with Break down, which asks Claude; on the
 * phone they're typed. To do shows the next open one under the item.
 */
@Composable
private fun Steps(viewModel: EditViewModel) {
  val steps by viewModel.steps.collectAsStateWithLifecycle()
  var typed by remember { mutableStateOf("") }
  val add = {
    if (typed.isNotBlank()) {
      viewModel.addStep(typed)
      typed = ""
    }
  }
  Section(EditWords.STEPS)
  // A step added fades and lifts in; the ones already there stay still.
  CalmRows(steps, key = { it.id }) { step ->
    Text(
      step.title,
      style = MaterialTheme.typography.bodyLarge,
      color = calmColor(if (step.done) WaypointTheme.colors.finished else WaypointTheme.colors.text),
      textDecoration = if (step.done) TextDecoration.LineThrough else null,
      modifier = Modifier.padding(vertical = 6.dp),
    )
  }
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    WaypointField(
      value = typed,
      onValueChange = { typed = it },
      placeholder = EditWords.ADD_A_STEP,
      keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { add() }),
      modifier = Modifier.weight(1f).testTag(EditTags.STEP),
    )
    SecondaryButton(EditWords.ADD, onClick = add, enabled = typed.isNotBlank(), modifier = Modifier.testTag(EditTags.ADD_STEP))
  }
}
