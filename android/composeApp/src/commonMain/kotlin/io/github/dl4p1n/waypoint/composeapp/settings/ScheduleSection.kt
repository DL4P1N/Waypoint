package io.github.dl4p1n.waypoint.composeapp.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.calendar.ScheduleFields
import io.github.dl4p1n.waypoint.calendar.ScheduleRules
import io.github.dl4p1n.waypoint.calendar.ScheduleStore
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.CheckRow
import io.github.dl4p1n.waypoint.composeapp.ui.ChoiceChip
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayDialog
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayRequest
import io.github.dl4p1n.waypoint.composeapp.ui.PickTimeDialog
import io.github.dl4p1n.waypoint.composeapp.ui.PickTimeRequest
import io.github.dl4p1n.waypoint.composeapp.ui.PrimaryButton
import io.github.dl4p1n.waypoint.composeapp.ui.WeekdayPicker
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.savingClick
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/** Which of the form's times or days a picker is open for. */
internal enum class SchedulePick { Start, End, First, Last }

/**
 * What Settings holds for the regular schedule's form, kept by the page so the time and day pickers can sit over the
 * whole screen while the form is in the list.
 */
internal class ScheduleEditing {
  /** Whether the form is open, and for which entry: null adds one. */
  var open by mutableStateOf(false)
  var id by mutableStateOf<Long?>(null)
  var fields by mutableStateOf(ScheduleFields())
  var picking by mutableStateOf<SchedulePick?>(null)
  var problem by mutableStateOf<String?>(null)
  /** What the last save or delete said, and how to take a delete back. */
  var status by mutableStateOf<String?>(null)
  var undo by mutableStateOf<(suspend () -> Unit)?>(null)

  fun start(id: Long?, entry: ScheduleEntry?) {
    this.id = id
    fields = entry?.let(ScheduleFields::of) ?: ScheduleFields()
    problem = null
    status = null
    undo = null
    open = true
  }

  fun close() {
    open = false
    picking = null
    problem = null
  }
}

/**
 * Settings, Regular schedule: anything that happens every week, as on Android (ScheduleSection and its form), with
 * the shared rules and words. Each entry has Edit and Delete, a delete can be undone, and the form opens in the list.
 * [afterChange] refills the notifications, since classes and Time to leave come from these rows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScheduleSection(store: ScheduleStore, editing: ScheduleEditing, afterChange: suspend () -> Unit) {
  val scope = rememberCoroutineScope()
  val entries by remember(store) { store.observeEntries() }.collectAsState(emptyList())
  val colors = WaypointTheme.colors
  val side = Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End)
  GroupHeading(ScheduleRules.TITLE)
  Column(side) {
    if (entries.isEmpty()) Note(ScheduleRules.EMPTY)
    for ((id, entry) in entries) {
      Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Words(ScheduleRules.label(entry), WaypointTheme.type.bodyLarge)
        Words(ScheduleRules.detail(entry), WaypointTheme.type.bodyMedium, color = colors.secondaryText)
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton("Edit", onClick = { editing.start(id, entry) }, small = true, description = "Edit ${entry.name}")
          OutlinedButton(
            "Delete",
            onClick = {
              scope.launch {
                if (editing.id == id) editing.close()
                val reply = store.delete(id)
                if (!reply.ok) return@launch
                editing.status = reply.text
                editing.undo = reply.undo
                afterChange()
              }
            },
            small = true,
            description = "Delete ${entry.name}",
          )
        }
      }
    }
    if (entries.isNotEmpty()) Note(ScheduleRules.LIST_NOTE, Modifier.padding(bottom = 8.dp))
    Appearing(editing.status) { text ->
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).padding(top = 10.dp)) { StatusWords(text) }
        editing.undo?.let { undo ->
          LinkButton(
            "Undo",
            onClick = {
              scope.launch {
                undo()
                editing.undo = null
                editing.status = null
                afterChange()
              }
            },
          )
        }
      }
    }
    if (!editing.open) OutlinedButton(ScheduleRules.ADD_BUTTON, onClick = { editing.start(null, null) }, modifier = Modifier.padding(top = 6.dp))
  }
  if (!editing.open) return

  val fields = editing.fields
  fun change(next: ScheduleFields) {
    editing.fields = next
    editing.problem = null
  }
  fun save() {
    scope.launch {
      val reply = store.save(editing.fields, editing.id)
      if (!reply.ok) {
        editing.problem = reply.text
        return@launch
      }
      editing.close()
      editing.status = reply.text
      editing.undo = null
      afterChange()
    }
  }
  Column(side.padding(top = 12.dp)) {
    Words(editing.id?.let { ScheduleRules.changeTitle(fields.name.trim().ifEmpty { "it" }) } ?: ScheduleRules.ADD_TITLE, WaypointTheme.type.titleSmall)
    Field(fields.name, { change(fields.copy(name = it.take(ScheduleRules.MAX_NAME + 1))) }, Modifier.fillMaxWidth().padding(top = 8.dp), hint = ScheduleRules.NAME_HINT)
    FieldLabel(ScheduleRules.TYPE)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      for (type in ScheduleRules.TYPES) ChoiceChip(ScheduleRules.typeName(type), selected = fields.type == type, onClick = { change(fields.copy(type = type)) })
    }
    FieldLabel(ScheduleRules.DAYS)
    WeekdayPicker(fields.days, { change(fields.copy(days = it)) })
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(timeWords(ScheduleRules.STARTS, fields.start), onClick = savingClick { editing.picking = SchedulePick.Start }, modifier = Modifier.weight(1f))
      OutlinedButton(timeWords(ScheduleRules.ENDS, fields.end), onClick = savingClick { editing.picking = SchedulePick.End }, modifier = Modifier.weight(1f))
    }
    Field(fields.place, { change(fields.copy(place = it)) }, Modifier.fillMaxWidth().padding(top = 12.dp), hint = ScheduleRules.PLACE_HINT)
    Field(
      fields.travel,
      { text -> change(fields.copy(travel = text.filter(Char::isDigit).take(3))) },
      Modifier.fillMaxWidth().padding(top = 8.dp),
      hint = ScheduleRules.TRAVEL_HINT,
      keyboardType = KeyboardType.Number,
    )
  }
  if (ScheduleRules.offersLeave(fields.type)) {
    CheckRow(ScheduleRules.LEAVE, fields.leaveAlerts, onCheckedChange = { change(fields.copy(leaveAlerts = it)) }, last = false)
  } else {
    Column(side.padding(top = 8.dp)) { Note(ScheduleRules.WORK_NOTE) }
  }
  CheckRow(ScheduleRules.PLAN_NIGHT, fields.planNight, onCheckedChange = { change(fields.copy(planNight = it)) }, last = true)
  Column(side) {
    FieldLabel(ScheduleRules.TERM)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(dayWords(ScheduleRules.FIRST_DAY, fields.startsOn), onClick = savingClick { editing.picking = SchedulePick.First }, modifier = Modifier.weight(1f))
      OutlinedButton(dayWords(ScheduleRules.LAST_DAY, fields.endsOn), onClick = savingClick { editing.picking = SchedulePick.Last }, modifier = Modifier.weight(1f))
    }
    if (fields.startsOn != null || fields.endsOn != null) LinkButton(ScheduleRules.CLEAR_TERM, onClick = { change(fields.copy(startsOn = null, endsOn = null)) })
    Appearing(editing.problem) { text -> Words(text, WaypointTheme.type.bodyMedium, Modifier.padding(top = 8.dp), color = colors.urgent) }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      PrimaryButton("Save", onClick = savingClick(::save), modifier = Modifier.weight(1f))
      OutlinedButton("Cancel", onClick = savingClick { editing.close() }, modifier = Modifier.weight(1f))
    }
    Note(ScheduleRules.NOTE, Modifier.padding(top = 8.dp))
  }
}

private fun timeWords(label: String, time: LocalTime?) = "$label: ${time?.let(TodoWords::time) ?: ScheduleRules.NOT_SET}"

private fun dayWords(label: String, day: LocalDate?) = "$label: ${day?.let(TodoWords::day) ?: ScheduleRules.NOT_SET}"

/** The form's time and day pickers, over the whole page. A start with no end yet sets the end an hour later. */
@Composable
internal fun BoxScope.ScheduleDialogs(editing: ScheduleEditing, today: LocalDate) {
  val fields = editing.fields
  val pick = editing.picking
  PickTimeDialog(
    when (pick) {
      SchedulePick.Start -> PickTimeRequest(ScheduleRules.STARTS, fields.start)
      SchedulePick.End -> PickTimeRequest(ScheduleRules.ENDS, fields.end ?: fields.start)
      else -> null
    },
    onPicked = { time ->
      editing.fields = if (pick == SchedulePick.Start) fields.copy(start = time, end = fields.end ?: ScheduleTimes.hourAfter(time)) else fields.copy(end = time)
      editing.problem = null
      editing.picking = null
    },
    onDismiss = { editing.picking = null },
  )
  PickDayDialog(
    when (pick) {
      SchedulePick.First -> PickDayRequest(ScheduleRules.FIRST_DAY, fields.startsOn ?: today, asksForTime = false, confirm = "Choose")
      SchedulePick.Last -> PickDayRequest(ScheduleRules.LAST_DAY, fields.endsOn ?: fields.startsOn ?: today, asksForTime = false, confirm = "Choose")
      else -> null
    },
    today = today,
    onPicked = { date: LocalDate, _ ->
      editing.fields = if (pick == SchedulePick.First) fields.copy(startsOn = date) else fields.copy(endsOn = date)
      editing.problem = null
      editing.picking = null
    },
    onDismiss = { editing.picking = null },
  )
}

internal object ScheduleTimes {
  /** An hour on, stopping at the last minute of the day. */
  fun hourAfter(time: LocalTime): LocalTime = if (time.hour >= 23) LocalTime(23, 59) else LocalTime(time.hour + 1, time.minute)
}
