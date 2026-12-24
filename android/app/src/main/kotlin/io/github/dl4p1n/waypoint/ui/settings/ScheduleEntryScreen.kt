package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.CalmChange
import io.github.dl4p1n.waypoint.ui.common.AppearWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.R
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.ScheduleDraft
import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.core.calendar.ScheduleForm
import io.github.dl4p1n.waypoint.data.calendar.ScheduleReply
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.BackButton
import io.github.dl4p1n.waypoint.ui.common.ChoiceChip
import io.github.dl4p1n.waypoint.ui.common.CheckRow
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.PageTopBar
import io.github.dl4p1n.waypoint.ui.common.PickDateDialog
import io.github.dl4p1n.waypoint.ui.common.PickTimeDialog
import io.github.dl4p1n.waypoint.ui.common.PrimaryButton
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** The regular schedule's form, over Settings. An id of 0 adds a new entry. */
@Serializable data class ScheduleEntryKey(val id: Long = 0) : androidx.navigation3.runtime.NavKey

object ScheduleFormTags {
  const val NAME = "schedule-name"
  const val PLACE = "schedule-place"
  const val TRAVEL = "schedule-travel"
  const val STARTS = "schedule-starts"
  const val ENDS = "schedule-ends"
  const val SAVE = "schedule-save"
  const val PROBLEM = "schedule-problem"
  const val LEAVE = "schedule-leave"

  fun day(day: DayOfWeek) = "schedule-day-${day.name}"

  fun type(type: EventType) = "schedule-type-${type.name}"
}

@Composable
fun ScheduleEntryScreen(key: ScheduleEntryKey) {
  val app = WaypointApp.of(LocalContext.current)
  val nav = LocalAppNav.current
  var loaded by remember { mutableStateOf<ScheduleEntry?>(null) }
  var ready by remember { mutableStateOf(key.id == 0L) }
  LaunchedEffect(key.id) {
    if (key.id != 0L) {
      loaded = app.schedule.entry(key.id)
      ready = true
    }
  }
  if (!ready) return
  ScheduleEntryForm(
    initial = loaded,
    onSave = { draft ->
      app.schedule.saveEntry(draft, key.id.takeIf { it != 0L }).also { if (it.ok) app.alarms.rearm() }
    },
    onDone = { message ->
      app.messages.say(io.github.dl4p1n.waypoint.ui.todo.UiMessage(message))
      nav?.close(key)
    },
    onClose = { nav?.close(key) },
  )
}

/** The form itself. [onSave] answers with the problem, or with what was saved, after which [onDone] closes it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScheduleEntryForm(initial: ScheduleEntry?, onSave: suspend (ScheduleDraft) -> ScheduleReply, onDone: (String) -> Unit, onClose: () -> Unit) {
  val scope = rememberCoroutineScope()
  var draft by remember { mutableStateOf(initial?.let(ScheduleDraft::of) ?: ScheduleDraft()) }
  var problem by remember { mutableStateOf<String?>(null) }
  var picking by remember { mutableStateOf<String?>(null) }
  // Set while Save is being written, and once it's saved: the form is closing, so a second tap has nothing to do.
  var saving by remember { mutableStateOf(false) }
  val colors = WaypointTheme.colors
  Scaffold(
    topBar = {
      PageTopBar(
        title = initial?.let { ScheduleForm.changeTitle(it.name) } ?: ScheduleForm.ADD_TITLE,
        navigationIcon = { BackButton("Back", Modifier.padding(start = PageMargins.Start - 4.dp, end = 4.dp), onBack = onClose) },
      )
    },
    containerColor = colors.background,
    contentColor = colors.text,
  ) { padding ->
    Column(
      Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      WaypointField(
        draft.name,
        { name -> draft = draft.copy(name = name) },
        ScheduleForm.NAME_HINT,
        Modifier.fillMaxWidth().testTag(ScheduleFormTags.NAME),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
      )

      Label(ScheduleForm.TYPE)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ScheduleForm.TYPES.forEach { type ->
          ChoiceChip(
            ScheduleForm.typeName(type),
            selected = draft.type == type,
            onClick = { draft = draft.copy(type = type, planNight = ScheduleEntry.plansNightByDefault(type)) },
            modifier = Modifier.testTag(ScheduleFormTags.type(type)),
          )
        }
      }

      Label(ScheduleForm.DAYS)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DayOfWeek.entries.forEach { day ->
          ChoiceChip(
            ScheduleForm.dayShort(day),
            selected = day in draft.days,
            onClick = { draft = draft.copy(days = if (day in draft.days) draft.days - day else draft.days + day) },
            modifier = Modifier.testTag(ScheduleFormTags.day(day)),
          )
        }
      }

      Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        TimeButton(ScheduleForm.STARTS, draft.start, Modifier.weight(1f).testTag(ScheduleFormTags.STARTS)) { picking = "start" }
        TimeButton(ScheduleForm.ENDS, draft.end, Modifier.weight(1f).testTag(ScheduleFormTags.ENDS)) { picking = "end" }
      }

      Label(ScheduleForm.PLACE_HINT)
      WaypointField(draft.place, { place -> draft = draft.copy(place = place) }, ScheduleForm.PLACE_HINT, Modifier.fillMaxWidth().testTag(ScheduleFormTags.PLACE))
      Label(ScheduleForm.TRAVEL_HINT)
      WaypointField(
        draft.travel,
        { travel -> draft = draft.copy(travel = travel.filter { it.isDigit() }.take(3)) },
        ScheduleForm.TRAVEL_HINT,
        Modifier.fillMaxWidth().testTag(ScheduleFormTags.TRAVEL),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
      )

      CalmChange(ScheduleForm.offersLeave(draft.type)) { leave ->
        if (leave) {
          CheckRow(ScheduleForm.LEAVE, draft.leaveAlerts, { draft = draft.copy(leaveAlerts = it) }, modifier = Modifier.testTag(ScheduleFormTags.LEAVE))
        } else Note(ScheduleForm.WORK_NOTE)
      }
      CheckRow(ScheduleForm.PLAN_NIGHT, draft.planNight, { draft = draft.copy(planNight = it) })

      Label(ScheduleForm.TERM)
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SecondaryButton("${ScheduleForm.FIRST_DAY}: ${draft.startsOn?.let(Formats::day) ?: "not set"}", onClick = { picking = "first" }, modifier = Modifier.weight(1f))
        SecondaryButton("${ScheduleForm.LAST_DAY}: ${draft.endsOn?.let(Formats::day) ?: "not set"}", onClick = { picking = "last" }, modifier = Modifier.weight(1f))
      }
      Appear(draft.startsOn != null || draft.endsOn != null) {
        io.github.dl4p1n.waypoint.ui.common.LinkButton("Clear the first and last day", onClick = { draft = draft.copy(startsOn = null, endsOn = null) })
      }

      AppearWith(problem) {
        Text(
          it,
          style = MaterialTheme.typography.bodyMedium,
          color = colors.text,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(ScheduleFormTags.PROBLEM),
        )
      }
      Note(ScheduleForm.NOTE)
      PrimaryButton(
        "Save",
        onClick = {
          if (!saving) {
            saving = true
            scope.launch {
              var saved = false
              try {
                val reply = onSave(draft)
                saved = reply.ok
                if (reply.ok) onDone(reply.text) else problem = reply.text
              } finally {
                if (!saved) saving = false
              }
            }
          }
        },
        enabled = !saving,
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 8.dp).testTag(ScheduleFormTags.SAVE),
      )
    }
  }
  when (picking) {
    "start" -> PickTimeDialog(draft.start, onPicked = { draft = draft.copy(start = it, end = draft.end ?: it.plusHours(1)) }, onDismiss = { picking = null })
    "end" -> PickTimeDialog(draft.end ?: draft.start, onPicked = { draft = draft.copy(end = it) }, onDismiss = { picking = null })
    "first" -> PickDateDialog(draft.startsOn ?: LocalDate.now(), onPicked = { draft = draft.copy(startsOn = it) }, onDismiss = { picking = null })
    "last" -> PickDateDialog(draft.endsOn ?: draft.startsOn ?: LocalDate.now(), onPicked = { draft = draft.copy(endsOn = it) }, onDismiss = { picking = null })
  }
}

@Composable
private fun TimeButton(label: String, time: LocalTime?, modifier: Modifier, onClick: () -> Unit) {
  SecondaryButton("$label: ${time?.let(Formats::time) ?: "pick a time"}", onClick = onClick, modifier = modifier)
}
