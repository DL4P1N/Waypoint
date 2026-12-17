package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.Appear
import io.github.dl4p1n.waypoint.ui.common.CalmRows
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.calendar.CalendarLinks
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.HiddenSeries
import io.github.dl4p1n.waypoint.core.calendar.UnsureSeries
import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.core.calendar.ScheduleForm
import io.github.dl4p1n.waypoint.data.calendar.CalendarRow
import io.github.dl4p1n.waypoint.data.calendar.ScheduleReply
import io.github.dl4p1n.waypoint.ui.common.CheckRow
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.PrimaryButton
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import io.github.dl4p1n.waypoint.ui.common.UndoBar
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.launch

object ScheduleTags {
  const val ADD_ENTRY = "schedule-add"
  const val READ_SWITCH = "calendar-read-switch"
  const val LINK_FIELD = "calendar-link-field"
  const val ADD_LINK = "calendar-add-link"
  const val REPLY = "schedule-reply"

  fun entry(id: Long) = "schedule-entry-$id"

  fun calendar(id: Long) = "calendar-$id"

  fun options(id: Long) = "calendar-open-options-$id"
}

/**
 * Settings, Schedule (docs/design/general-calendar-plan.md 1.3): the regular schedule, anything that happens every week, and
 * calendar links. It takes the place of the PC's Classes.
 */
@Composable
fun ScheduleSection() {
  val app = WaypointApp.of(LocalContext.current)
  val nav = LocalAppNav.current
  val scope = rememberCoroutineScope()
  val entries by remember { app.schedule.observeEntries() }.collectAsStateWithLifecycle(emptyList())
  val calendars by remember { app.schedule.observeCalendars() }.collectAsStateWithLifecycle(emptyList())
  val unsure by remember { app.schedule.observeUnsure() }.collectAsStateWithLifecycle(emptyList())
  val hidden by remember { app.schedule.observeHidden() }.collectAsStateWithLifecycle(emptyList())
  var reading by remember { mutableStateOf(app.schedule.readLinks) }
  ScheduleSectionContent(
    entries = entries,
    calendars = calendars,
    reading = reading,
    onAddEntry = { nav?.open(ScheduleEntryKey()) },
    onEditEntry = { nav?.open(ScheduleEntryKey(it)) },
    onDeleteEntry = { id ->
      app.schedule.deleteEntry(id).also { app.alarms.rearm() }
    },
    onReading = {
      reading = it
      app.calendarReading(it)
    },
    onAddLink = { link -> app.schedule.addLink(link).also { app.alarms.rearm() } },
    onRefresh = { id -> scope.launch { app.schedule.refresh(force = true, only = id) } },
    onDeleteCalendar = { id -> app.schedule.deleteCalendar(id).also { app.alarms.rearm() } },
    unsure = unsure,
    onCheck = { series, type -> app.schedule.correctSeries(series.calendarId, series.eventUid, type) },
    hidden = hidden,
    onShowAgain = { app.schedule.showAgain(it.ruleId) },
    onSaveOptions = { id, d -> app.schedule.saveOptions(id, d.usually, d.travel, d.reminders, d.leaveAlerts) },
  )
}

/** The section's rows. Each change's reply shows under it, with Undo when there's a way back. */
@Composable
fun ScheduleSectionContent(
  entries: List<Pair<Long, ScheduleEntry>>,
  calendars: List<CalendarRow>,
  reading: Boolean,
  onAddEntry: () -> Unit,
  onEditEntry: (Long) -> Unit,
  onDeleteEntry: suspend (Long) -> ScheduleReply,
  onReading: (Boolean) -> Unit,
  onAddLink: suspend (String) -> ScheduleReply,
  onRefresh: (Long) -> Unit,
  onDeleteCalendar: suspend (Long) -> ScheduleReply,
  unsure: List<UnsureSeries> = emptyList(),
  onCheck: suspend (UnsureSeries, EventType?) -> ScheduleReply = { _, _ -> ScheduleReply("", ok = false) },
  hidden: List<HiddenSeries> = emptyList(),
  onShowAgain: suspend (HiddenSeries) -> ScheduleReply = { ScheduleReply("", ok = false) },
  onSaveOptions: suspend (Long, CalendarOptionsDraft) -> ScheduleReply = { _, _ -> ScheduleReply("", ok = false) },
) {
  val scope = rememberCoroutineScope()
  var reply by remember { mutableStateOf<ScheduleReply?>(null) }
  var options by remember { mutableStateOf<Long?>(null) }
  var link by remember { mutableStateOf("") }
  var adding by remember { mutableStateOf(false) }
  val colors = WaypointTheme.colors
  Column {
    SettingsSectionTitle("Schedule")
    reply?.let { r ->
      UndoBar(
        message = r.text,
        action = if (r.undo != null) "Undo" else null,
        onAction = {
          scope.launch {
            r.undo?.invoke()
            reply = null
          }
        },
        onClose = { reply = null },
        modifier = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag(ScheduleTags.REPLY),
        second = r.also?.label,
        onSecond = {
          val also = r.also
          if (also != null) scope.launch { reply = also.run() }
        },
      )
    }

    Label(ScheduleForm.TITLE)
    Appear(entries.isEmpty()) { Note(ScheduleForm.EMPTY) }
    CalmRows(entries, key = { it.first }) { (id, entry) ->
      Row(Modifier.fillMaxWidth().padding(top = 8.dp).testTag(ScheduleTags.entry(id)), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          Text(ScheduleForm.label(entry), style = MaterialTheme.typography.bodyLarge, color = colors.text)
          Text(ScheduleForm.detail(entry), style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText)
        }
        LinkButton("Edit", onClick = { onEditEntry(id) }, modifier = Modifier.semantics { contentDescription = ScheduleForm.changeTitle(entry.name) })
        LinkButton(
          "Delete",
          onClick = { scope.launch { reply = onDeleteEntry(id) } },
          modifier = Modifier.semantics { contentDescription = "Delete ${entry.name}" },
        )
      }
    }
    SecondaryButton(ScheduleForm.ADD_BUTTON, onClick = onAddEntry, modifier = Modifier.padding(top = 12.dp).testTag(ScheduleTags.ADD_ENTRY))
    Note(ScheduleForm.LIST_NOTE)

    Label("Calendar links", Modifier.padding(top = 16.dp))
    CheckRow(CalendarLinks.READ_SWITCH, reading, onReading, modifier = Modifier.testTag(ScheduleTags.READ_SWITCH))
    Note(CalendarLinks.READ_NOTE)
    CalmRows(calendars, key = { it.info.id }) { calendar ->
      Column(Modifier.fillMaxWidth().padding(top = 10.dp).testTag(ScheduleTags.calendar(calendar.info.id))) {
        Text(calendar.info.name, style = MaterialTheme.typography.bodyLarge, color = colors.text)
        Text(
          listOf(calendar.info.host, calendar.status).filter { it.isNotBlank() }.joinToString("  ·  "),
          style = MaterialTheme.typography.bodyMedium,
          color = colors.secondaryText,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          Appear(reading, fold = false) { LinkButton("Refresh now", onClick = { onRefresh(calendar.info.id) }) }
          LinkButton(
            "Options",
            onClick = { options = if (options == calendar.info.id) null else calendar.info.id },
            modifier = Modifier.semantics { contentDescription = "Options for ${calendar.info.name}" }.testTag(ScheduleTags.options(calendar.info.id)),
          )
          LinkButton(
            "Delete",
            onClick = { scope.launch { reply = onDeleteCalendar(calendar.info.id) } },
            modifier = Modifier.semantics { contentDescription = "Delete ${calendar.info.name}" },
          )
        }
        Appear(options == calendar.info.id) {
          CalendarOptions(calendar.info) { draft -> scope.launch { reply = onSaveOptions(calendar.info.id, draft) } }
        }
      }
    }
    CheckThese(unsure) { series, type -> scope.launch { reply = onCheck(series, type) } }
    HiddenList(hidden) { h -> scope.launch { reply = onShowAgain(h) } }
    Appear(reading) { Column {
      val add = {
        if (!adding) {
          adding = true
          scope.launch {
            val answer = onAddLink(link)
            if (answer.ok) link = ""
            reply = answer
            adding = false
          }
        }
      }
      WaypointField(
        value = link,
        onValueChange = { link = it },
        placeholder = CalendarLinks.HINT,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag(ScheduleTags.LINK_FIELD),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { add() }),
      )
      PrimaryButton(if (adding) "Reading..." else "Add", onClick = { add() }, enabled = !adding, modifier = Modifier.padding(top = 8.dp).testTag(ScheduleTags.ADD_LINK))
    } }
  }
}

/** A part's label inside the section or the form ("Regular schedule", "Days"), lined up with what's under it. */
@Composable
internal fun Label(text: String, modifier: Modifier = Modifier) {
  Text(
    text,
    style = MaterialTheme.typography.labelMedium,
    color = WaypointTheme.colors.secondaryText,
    modifier = modifier.fillMaxWidth().padding(vertical = 4.dp).semantics { heading() },
  )
}
