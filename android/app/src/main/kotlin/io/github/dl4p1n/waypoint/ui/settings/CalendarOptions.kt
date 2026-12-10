package io.github.dl4p1n.waypoint.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.HiddenSeries
import io.github.dl4p1n.waypoint.core.calendar.UnsureSeries
import io.github.dl4p1n.waypoint.ui.common.CheckRow
import io.github.dl4p1n.waypoint.ui.common.ChoiceChip
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.PrimaryButton
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

object CalendarOptionTags {
  const val CHECK_THESE = "calendar-check-these"
  const val HIDDEN = "calendar-hidden"

  fun options(id: Long) = "calendar-options-$id"

  fun usually(id: Long, type: EventType?) = "calendar-usually-$id-${type?.name ?: "Mixed"}"

  fun travel(id: Long) = "calendar-travel-$id"

  fun reminders(id: Long) = "calendar-reminders-$id"

  fun leave(id: Long) = "calendar-leave-$id"

  fun save(id: Long) = "calendar-save-$id"

  fun check(calendarId: Long, eventUid: String) = "calendar-check-$calendarId-$eventUid"

  fun checkType(calendarId: Long, eventUid: String, type: EventType?) = "calendar-check-$calendarId-$eventUid-${type?.name ?: "Hide"}"

  fun showAgain(ruleId: Long) = "calendar-show-again-$ruleId"
}

/** What a calendar's options are set to while they're being changed. */
data class CalendarOptionsDraft(val usually: EventType?, val travel: String, val reminders: Boolean, val leaveAlerts: Boolean) {
  companion object {
    fun of(info: CalendarInfo) = CalendarOptionsDraft(info.usually, info.travelMinutes.takeIf { it > 0 }?.toString().orEmpty(), info.reminders, info.leaveAlerts)
  }
}

/**
 * A calendar's own options, under its row in Settings, Schedule: Usually, Minutes to get there, Reminders from this
 * calendar and Time to leave. Save keeps them, and they're used straight away.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CalendarOptions(info: CalendarInfo, onSave: (CalendarOptionsDraft) -> Unit) {
  var draft by remember(info) { mutableStateOf(CalendarOptionsDraft.of(info)) }
  val colors = WaypointTheme.colors
  Column(Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp).testTag(CalendarOptionTags.options(info.id))) {
    Label(CalendarCorrections.USUALLY)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      (listOf<EventType?>(null) + CalendarCorrections.TYPES).forEach { type ->
        ChoiceChip(
          type?.let(CalendarCorrections::name) ?: CalendarCorrections.MIXED,
          selected = draft.usually == type,
          onClick = { draft = draft.copy(usually = type) },
          modifier = Modifier.testTag(CalendarOptionTags.usually(info.id, type)),
        )
      }
    }
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(CalendarCorrections.TRAVEL, style = MaterialTheme.typography.bodyLarge, color = colors.text, modifier = Modifier.weight(1f))
      WaypointField(
        value = draft.travel,
        onValueChange = { draft = draft.copy(travel = it.filter(Char::isDigit).take(3)) },
        placeholder = "0",
        modifier = Modifier.width(96.dp).semantics { contentDescription = CalendarCorrections.TRAVEL }.testTag(CalendarOptionTags.travel(info.id)),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
      )
    }
    CheckRow(CalendarCorrections.REMINDERS, draft.reminders, { draft = draft.copy(reminders = it) }, modifier = Modifier.testTag(CalendarOptionTags.reminders(info.id)))
    CheckRow(CalendarCorrections.LEAVE, draft.leaveAlerts, { draft = draft.copy(leaveAlerts = it) }, modifier = Modifier.testTag(CalendarOptionTags.leave(info.id)))
    Note(CalendarCorrections.OPTIONS_NOTE)
    PrimaryButton("Save", onClick = { onSave(draft) }, modifier = Modifier.padding(top = 4.dp).testTag(CalendarOptionTags.save(info.id)))
  }
}

/** Check these · 3: series Waypoint wasn't sure about, each with the six types and Hide. Only shown when there are any. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CheckThese(series: List<UnsureSeries>, onPick: (UnsureSeries, EventType?) -> Unit) {
  if (series.isEmpty()) return
  val colors = WaypointTheme.colors
  Column(Modifier.fillMaxWidth().testTag(CalendarOptionTags.CHECK_THESE)) {
    Label(CalendarCorrections.checkTitle(series.size), Modifier.padding(top = 16.dp))
    Note(CalendarCorrections.CHECK_NOTE)
    for (s in series) {
      Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag(CalendarOptionTags.check(s.calendarId, s.eventUid))) {
        Text(s.line, style = MaterialTheme.typography.bodyLarge, color = colors.text)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          for (type in CalendarCorrections.TYPES) {
            SecondaryButton(
              CalendarCorrections.name(type),
              onClick = { onPick(s, type) },
              quiet = type != s.guess,
              modifier = Modifier.testTag(CalendarOptionTags.checkType(s.calendarId, s.eventUid, type)),
            )
          }
          LinkButton(CalendarCorrections.HIDE, onClick = { onPick(s, null) }, modifier = Modifier.testTag(CalendarOptionTags.checkType(s.calendarId, s.eventUid, null)))
        }
      }
    }
  }
}

/** Hidden: each hidden series with Show again. Only shown when there are any. */
@Composable
fun HiddenList(hidden: List<HiddenSeries>, onShowAgain: (HiddenSeries) -> Unit) {
  if (hidden.isEmpty()) return
  val colors = WaypointTheme.colors
  Column(Modifier.fillMaxWidth().testTag(CalendarOptionTags.HIDDEN)) {
    Label(CalendarCorrections.HIDDEN_TITLE, Modifier.padding(top = 16.dp))
    for (h in hidden) {
      Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(h.line, style = MaterialTheme.typography.bodyLarge, color = colors.text, modifier = Modifier.weight(1f))
        LinkButton(CalendarCorrections.SHOW_AGAIN, onClick = { onShowAgain(h) }, modifier = Modifier.testTag(CalendarOptionTags.showAgain(h.ruleId)))
      }
    }
  }
}
