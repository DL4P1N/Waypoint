package io.github.dl4p1n.waypoint.composeapp.settings

import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.calendar.LeavePlace
import io.github.dl4p1n.waypoint.calendar.LeaveSettings
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.CheckRow
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.savingClick
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import kotlinx.coroutines.launch

/** Settings, Time to leave's words that aren't Android's per-calendar ones (CalendarCorrections). */
object LeaveWords {
  const val TITLE = "Time to leave"
  const val NOTHING = "No calendars or regular classes yet. They come from your PC when you sync."
}

/**
 * Settings, Time to leave: Android's per-calendar Minutes to get there and Time to leave, here for each calendar in
 * use and each regular class, exam or appointment (work shifts get none, since you work from home). Save keeps them,
 * they sync, and the notifications follow straight away (the refill watches these tables).
 */
@Composable
internal fun LeaveSection(settings: LeaveSettings) {
  val places by remember(settings) { settings.observe() }.collectAsState(emptyList())
  GroupHeading(LeaveWords.TITLE)
  Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End)) {
    Note(CalendarCorrections.OPTIONS_NOTE, Modifier.padding(bottom = 8.dp))
    if (places.isEmpty()) Note(LeaveWords.NOTHING)
  }
  for ((at, place) in places.withIndex()) LeavePlaceRow(settings, place, last = at == places.lastIndex)
}

/** One calendar's or regular entry's name, its Minutes to get there and Save, then its Time to leave switch. */
@Composable
private fun LeavePlaceRow(settings: LeaveSettings, place: LeavePlace, last: Boolean) {
  val scope = rememberCoroutineScope()
  var travel by remember(place) { mutableStateOf(place.travelText) }
  var leave by remember(place) { mutableStateOf(place.leaveAlerts) }
  var status by remember(place.key) { mutableStateOf<String?>(null) }
  fun save() {
    scope.launch { status = settings.save(place, travel, leave).text }
  }
  Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 10.dp)) {
    Words(place.name, WaypointTheme.type.bodyLarge)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Words(CalendarCorrections.TRAVEL, WaypointTheme.type.bodyMedium, Modifier.weight(1f), color = WaypointTheme.colors.secondaryText)
      Field(
        travel,
        { text -> travel = text.filter(Char::isDigit).take(3) },
        Modifier.width(96.dp),
        hint = "0",
        description = "${CalendarCorrections.TRAVEL}, ${place.name}",
        keyboardType = KeyboardType.Number,
        onAction = ::save,
      )
      OutlinedButton("Save", onClick = savingClick(::save), description = "Save ${place.name}")
    }
  }
  CheckRow(
    CalendarCorrections.LEAVE,
    leave,
    onCheckedChange = { on ->
      leave = on
      save()
    },
    last = last,
  )
  Appearing(status) { text -> Column(Modifier.padding(start = PageMargins.Start, end = PageMargins.End)) { StatusWords(text) } }
}
