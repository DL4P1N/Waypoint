package io.github.dl4p1n.waypoint.ui.todo

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.dl4p1n.waypoint.Edit
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.capture.CaptureActivity
import io.github.dl4p1n.waypoint.data.FilterRepository
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.ui.budget.BudgetMoneyLine
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.session.Sessions
import io.github.dl4p1n.waypoint.ui.evening.TonightCard
import io.github.dl4p1n.waypoint.ui.setup.SetupNote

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
        extras = TodoExtras(app.doses, app.waiting, app.feedback),
      )
    }
  val suggestion = viewModel { SuggestionViewModel(app.repository, app.suggestion, app.messages, sessionGoing = { app.sessions.active() != null }) }
  val context = LocalContext.current
  val starter = SessionStarter { id, method -> Sessions.start(context, id, method = method) }
  // Back from a session or Save my spot, what's going may have changed.
  LifecycleResumeEffect(suggestion) {
    suggestion.refresh()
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
    onAdd = { nav?.open(Edit()) },
    cards = { setupCard ->
      SuggestionArea(suggestion, starter, onSaveSpot = { Sessions.saveSpot(context) }, setupCard = setupCard)
      // The PC's one money line sits under the buttons, before the night's card.
      BudgetMoneyLine()
    },
  )
}
