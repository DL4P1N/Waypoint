package io.github.dl4p1n.waypoint.ui.todo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.dl4p1n.waypoint.Edit
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.capture.CaptureActivity
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.Messages
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.CalendarTodo
import io.github.dl4p1n.waypoint.data.FilterRepository
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.ui.budget.BudgetMoneyLine
import io.github.dl4p1n.waypoint.ui.budget.rememberWeekMoneyFigure
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.MoreButton
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuItem
import io.github.dl4p1n.waypoint.ui.evening.TonightCard
import io.github.dl4p1n.waypoint.ui.session.Sessions
import io.github.dl4p1n.waypoint.ui.setup.SetupNote
import io.github.dl4p1n.waypoint.ui.week.rememberNextCommitmentFigure
import java.time.ZoneId
import kotlinx.coroutines.flow.map

/** The To do page as the shell shows it, wired to the app's data and to Edit. */
@Composable
fun TodoPage() {
  val app = WaypointApp.of(LocalContext.current)
  val nav = LocalAppNav.current
  val todo =
    viewModel {
      val today = app.repository.now().toLocalDate()
      TodoViewModel(
        app.repository,
        app.settings,
        app.messages,
        filterStore = FilterRepository(app.database, TodoRepository.systemNow),
        lists = app.lists,
        calendarRows =
          app.schedule.observeOccurrences(today.minusDays(30), today.plusDays(CalendarTodo.EXAM_DAYS + 1)).map { rows ->
            CalendarTodo.rows(rows, app.repository.now().toLocalDate(), ZoneId.systemDefault())
          },
        calendarDone = { id, done -> app.schedule.setDone(id, done) },
        extras = TodoExtras(app.doses, app.waiting, app.feedback),
        calendar = app.calendarHooks(),
      )
    }
  val suggestion = viewModel { SuggestionViewModel(app.repository, app.suggestion, app.messages, sessionGoing = { app.sessions.active() != null }) }
  val context = LocalContext.current
  val starter = SessionStarter { id, method -> Sessions.start(context, id, method = method) }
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
    topNote = {
      SetupNote(say = { todo.say(UiMessage(it)) })
      TonightCard(say = { todo.say(UiMessage(it)) })
    },
    menu = { item -> if (CalendarTodo.isCalendarRow(item)) CalendarRowMenu(item, todo) else ItemMenu(item, todo, onEdit = { nav?.open(Edit(it.id)) }) },
    onAdd = { nav?.open(Edit()) },
    // The next commitment (gap #42) and what's left to spend this week, after "left today".
    figures = { listOfNotNull(rememberNextCommitmentFigure(app.schedule, now = { app.repository.now() }), rememberWeekMoneyFigure()) },
    cards = { setupCard ->
      SuggestionArea(suggestion, starter, onSaveSpot = { Sessions.saveSpot(context) }, setupCard = setupCard)
      // The PC's one money line sits under the buttons, before the night's card.
      BudgetMoneyLine()
    },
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
