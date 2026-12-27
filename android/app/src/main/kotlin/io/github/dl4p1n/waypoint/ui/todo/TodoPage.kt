package io.github.dl4p1n.waypoint.ui.todo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.dl4p1n.waypoint.suggest.SuggestionAround
import io.github.dl4p1n.waypoint.Edit
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.capture.CaptureActivity
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.data.FilterRepository
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.ui.common.AppNav
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.MoreButton
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuItem
import io.github.dl4p1n.waypoint.ui.session.Sessions
import io.github.dl4p1n.waypoint.ui.setup.SetupNote
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.dl4p1n.waypoint.Route

/** Asks To do for something when it's next shown: [waiting] picks the Waiting on entry. */
object TodoRequests {
  val waiting = MutableStateFlow(false)
}

/** To do with only the items waiting on someone, from More's Waiting on and Home's. */
fun AppNav.showWaitingOn() {
  TodoRequests.waiting.value = true
  goTo(Route.Todo)
}

/** The To do page as the shell shows it, wired to the app's data and to Edit. */
@Composable
fun TodoPage() {
  val app = WaypointApp.of(LocalContext.current)
  val nav = LocalAppNav.current
  val todo =
    viewModel {
      TodoViewModel(
        app.repository,
        app.settings,
        app.messages,
        filterStore = FilterRepository(app.database, TodoRepository.systemNow),
        lists = app.lists,
        calendarRows = CalendarTodo.rowsByDay(CalendarTodo.days(app.repository::now), app.schedule::observeOccurrences, ZoneId.systemDefault()),
        calendarDone = { id, done -> app.schedule.setDone(id, done) },
        extras = TodoExtras(app.doses, app.waiting, app.feedback),
        calendar = app.calendarHooks(),
        budget = app.budget,
      )
    }
  val suggestion = viewModel {
    SuggestionViewModel(app.repository, app.suggestion, app.messages, session = { app.sessions.active() }, around = SuggestionAround(app.database, app.evening::shiftsOn, { app.evening.bedtimeSchedule() }))
  }
  val context = LocalContext.current
  val starter = SessionStarter { id, method -> Sessions.start(context, id, method = method) }
  val paused by remember { app.sessions.observePausedItem() }.collectAsStateWithLifecycle(null)
  // Waiting on, from More or Home's Waiting on: only the waits show.
  val wantsWaiting by TodoRequests.waiting.collectAsStateWithLifecycle()
  LaunchedEffect(wantsWaiting) {
    if (wantsWaiting) {
      todo.pickWaiting()
      TodoRequests.waiting.value = false
    }
  }
  // Back from a session or Save my spot, what's going may have changed.
  LifecycleResumeEffect(suggestion) {
    suggestion.refresh()
    // A filter picked on Week is open here too.
    todo.takeUpRememberedFilter()
    onPauseOrDispose {}
  }
  TodoRoute(
    todo,
    onOpen = { nav?.open(Edit(it.id)) },
    bottomBar = { CaptureBar(onAdd = todo::capture, drafts = CaptureActivity.pending) },
    topNote = { SetupNote(say = { todo.say(UiMessage(it)) }) },
    menu = { item -> if (CalendarTodo.isCalendarRow(item)) CalendarRowMenu(item, todo) else ItemMenu(item, todo, onEdit = { nav?.open(Edit(it.id)) }, onStart = { it, tiny -> Sessions.start(context, it.id, tiny) }, paused = item.id == paused) },
    onAdd = { nav?.open(Edit()) },
    // To do is only tasks: money, bedtime and the figures strip are on Home.
    cards = { setupCard -> SuggestionArea(suggestion, starter, onSaveSpot = { Sessions.saveSpot(context) }, onOpenSession = { Sessions.open(context) }, setupCard = setupCard) },
  )
}

/**
 * A calendar event's ⋯: Mark done (or Reopen), What is this? (its type, or Hide this series), Remind me before and
 * Copy title. Its date
 * and name come from the calendar, so there's no Reschedule, Rename or Delete, as on the PC.
 */
@Composable
fun CalendarRowMenu(item: Item, viewModel: TodoViewModel) {
  val context = LocalContext.current
  var open by remember { mutableStateOf(false) }
  var types by remember { mutableStateOf(false) }
  var remind by remember { mutableStateOf(false) }
  val close = {
    open = false
    types = false
    remind = false
  }
  val current by produceState<Int?>(null, remind) { value = if (remind) viewModel.seriesRemindBefore(CalendarTodo.occurrenceId(item)) else null }
  Box {
    MoreButton(onClick = { open = true }, description = "More for ${item.title}", modifier = Modifier.testTag(TodoTags.menu(item.id)))
    WaypointMenu(expanded = open, onDismissRequest = close) {
      if (types) {
        WhatIsThisLines { type ->
          close()
          viewModel.correct(CalendarTodo.occurrenceId(item), type)
        }
        return@WaypointMenu
      }
      if (remind) {
        RemindBeforeLines(current) { minutes ->
          close()
          viewModel.remindBefore(CalendarTodo.occurrenceId(item), minutes)
        }
        return@WaypointMenu
      }
      WaypointMenuItem(if (item.done) "Reopen" else "Mark done", onClick = {
        close()
        viewModel.setCalendarDone(item, !item.done)
      })
      MenuLine(CalendarCorrections.WHAT_IS_THIS, submenu = true, modifier = Modifier.testTag(TodoTags.WHAT_IS_THIS)) { types = true }
      MenuLine(CalendarCorrections.REMIND_BEFORE, submenu = true, modifier = Modifier.testTag(TodoTags.REMIND_BEFORE)) { remind = true }
      WaypointMenuItem("Copy title", onClick = {
        close()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(item.title, item.title))
        viewModel.say(UiMessage(Messages.copied(item.title)))
      })
    }
  }
}
