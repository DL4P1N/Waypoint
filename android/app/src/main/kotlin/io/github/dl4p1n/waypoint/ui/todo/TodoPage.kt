package io.github.dl4p1n.waypoint.ui.todo

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.dl4p1n.waypoint.Edit
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.data.FilterRepository
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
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
  TodoRoute(
    todo,
    onOpen = { nav?.open(Edit(it.id)) },
    bottomBar = { CaptureBar(onAdd = todo::capture) },
    topNote = {
      SetupNote(say = { todo.say(UiMessage(it)) })
      TonightCard(say = { todo.say(UiMessage(it)) })
    },
    onAdd = { nav?.open(Edit()) },
  )
}
