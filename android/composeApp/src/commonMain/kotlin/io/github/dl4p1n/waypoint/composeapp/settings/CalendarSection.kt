package io.github.dl4p1n.waypoint.composeapp.settings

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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.calendar.links.CalendarLinkReader
import io.github.dl4p1n.waypoint.calendar.links.CalendarLinks
import io.github.dl4p1n.waypoint.calendar.links.LinkReply
import io.github.dl4p1n.waypoint.calendar.links.LinkedCalendar
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.CheckRow
import io.github.dl4p1n.waypoint.composeapp.ui.ChoiceChips
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.LinkButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PrimaryButton
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBar
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What Settings, Calendar links needs: the shared reader, and the app's own scope, so a read that's under way finishes
 * even if the page is left. [afterChange] runs after a link is added or deleted and after options are saved (the app
 * matches typed items to the new events and sets its notifications again).
 */
class CalendarAccess(val reader: CalendarLinkReader, val scope: CoroutineScope, val afterChange: suspend () -> Unit = {})

/** What a calendar's options are set to while they're being changed: Android's CalendarOptionsDraft, with the name. */
private data class OptionsDraft(val name: String, val usually: EventType?, val travel: String, val reminders: Boolean, val leaveAlerts: Boolean) {
  companion object {
    fun of(info: CalendarInfo) = OptionsDraft(info.name, info.usually, info.travelMinutes.takeIf { it > 0 }?.toString().orEmpty(), info.reminders, info.leaveAlerts)
  }
}

/**
 * Settings, Calendar links, as on Android (Settings, Schedule): the Read calendar links switch with what it means,
 * each calendar with its host (never the link) and how its last read went, Refresh now, Options and Delete, and a box
 * to paste a new link into. What each change said shows at the top, with Undo for a delete. A calendar the PC reads is
 * listed too, without Refresh now: its events come with sync.
 */
@Composable
internal fun CalendarSection(access: CalendarAccess) {
  val reader = access.reader
  val calendars by remember(reader) { reader.observeCalendars() }.collectAsState(emptyList())
  var reading by remember(reader) { mutableStateOf(reader.readLinks) }
  var reply by remember { mutableStateOf<LinkReply?>(null) }
  var options by remember { mutableStateOf<Long?>(null) }
  var link by remember { mutableStateOf("") }
  var adding by remember { mutableStateOf(false) }
  var refreshing by remember { mutableStateOf<Long?>(null) }

  /** Runs on the app's scope; something unforeseen is said rather than closing the app. */
  fun run(work: suspend () -> Unit) {
    access.scope.launch {
      try {
        work()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        reply = LinkReply(CalendarLinks.couldNotRead(null), ok = false)
      }
    }
  }

  fun add() {
    if (adding) return
    adding = true
    run {
      try {
        val answer = reader.addLink(link)
        if (answer.ok) link = ""
        reading = reader.readLinks
        reply = answer
        if (answer.ok) access.afterChange()
      } finally {
        adding = false
      }
    }
  }

  GroupHeading(CalendarLinks.TITLE)
  Appearing(reply) { r ->
    UndoBar(
      r.text,
      action = if (r.undo != null) "Undo" else null,
      onAction = {
        run {
          r.undo?.invoke()
          reply = null
          access.afterChange()
        }
      },
      onClose = { reply = null },
    )
  }
  CheckRow(
    CalendarLinks.READ_SWITCH,
    reading,
    onCheckedChange = { on ->
      reader.readLinks = on
      reading = on
      // Turned on: whatever is due is read now, as when the app opens.
      if (on) run { reader.refresh() }
    },
    last = true,
  )
  Note(CalendarLinks.READ_NOTE, Modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp))

  for (calendar in calendars) {
    val info = calendar.info
    Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp)) {
      Words(info.name, WaypointTheme.type.bodyLarge)
      Note(listOf(info.host, calendar.status).filter { it.isNotBlank() }.joinToString("  ·  "))
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (reading && calendar.readHere) {
          val busy = refreshing == info.id
          LinkButton(
            if (busy) CalendarLinks.READING else CalendarLinks.REFRESH,
            onClick = {
              if (refreshing == null) {
                refreshing = info.id
                run {
                  try {
                    reader.refresh(force = true, only = info.id)
                  } finally {
                    refreshing = null
                  }
                }
              }
            },
            description = "${CalendarLinks.REFRESH}, ${info.name}",
          )
        }
        LinkButton("Options", onClick = { options = if (options == info.id) null else info.id }, description = "Options for ${info.name}")
        LinkButton(
          "Delete",
          onClick = {
            run {
              reply = reader.deleteCalendar(info.id)
              access.afterChange()
            }
          },
          description = "Delete ${info.name}",
        )
      }
    }
    Appearing(calendar.takeIf { options == info.id }) { shown ->
      CalendarOptions(shown) { draft ->
        run {
          val answer = reader.saveOptions(shown.info.id, draft.name, draft.usually, draft.travel, draft.reminders, draft.leaveAlerts)
          reply = answer
          if (answer.ok) {
            options = null
            access.afterChange()
          }
        }
      }
    }
  }

  Appearing(Unit.takeIf { reading }) {
    Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End, top = 12.dp)) {
      Field(
        link,
        { link = it },
        hint = CalendarLinks.HINT,
        description = CalendarLinks.HINT,
        keyboardType = KeyboardType.Uri,
        capitalization = KeyboardCapitalization.None,
        autoCorrect = false,
        onAction = ::add,
      )
      PrimaryButton(if (adding) CalendarLinks.READING else "Add", onClick = ::add, modifier = Modifier.padding(top = 8.dp), enabled = !adding)
    }
  }
}

/**
 * A calendar's own options, under its row: its name, Usually, Minutes to get there, Reminders from this calendar and
 * Time to leave. Save keeps them, they sync, and they're used straight away.
 */
@Composable
private fun CalendarOptions(calendar: LinkedCalendar, onSave: (OptionsDraft) -> Unit) {
  val info = calendar.info
  var draft by remember(info) { mutableStateOf(OptionsDraft.of(info)) }
  Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start + 12.dp, end = PageMargins.End, top = 4.dp)) {
    Field(draft.name, { draft = draft.copy(name = it.take(CalendarLinks.MAX_NAME)) }, label = CalendarLinks.NAME, description = "${CalendarLinks.NAME}, ${info.name}")
    Words(CalendarCorrections.USUALLY, WaypointTheme.type.labelMedium, Modifier.padding(top = 10.dp, bottom = 6.dp), color = WaypointTheme.colors.secondaryText)
    // Mixed is no Usually at all: the first chip, picked while none is set.
    ChoiceChips(
      listOf<EventType?>(null) + CalendarCorrections.TYPES,
      selected = draft.usually,
      onSelect = { draft = draft.copy(usually = it) },
      label = { it?.let(CalendarCorrections::name) ?: CalendarCorrections.MIXED },
    )
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Words(CalendarCorrections.TRAVEL, WaypointTheme.type.bodyMedium, Modifier.weight(1f), color = WaypointTheme.colors.secondaryText)
      Field(
        draft.travel,
        { text -> draft = draft.copy(travel = text.filter(Char::isDigit).take(3)) },
        Modifier.width(96.dp),
        hint = "0",
        description = "${CalendarCorrections.TRAVEL}, ${info.name}",
        keyboardType = KeyboardType.Number,
      )
    }
  }
  CheckRow(CalendarCorrections.REMINDERS, draft.reminders, onCheckedChange = { draft = draft.copy(reminders = it) }, last = false)
  CheckRow(CalendarCorrections.LEAVE, draft.leaveAlerts, onCheckedChange = { draft = draft.copy(leaveAlerts = it) }, last = true)
  Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start + 12.dp, end = PageMargins.End, top = 8.dp)) {
    Note(CalendarCorrections.OPTIONS_NOTE)
    PrimaryButton("Save", onClick = { onSave(draft) }, modifier = Modifier.padding(top = 8.dp))
  }
}
