package io.github.dl4p1n.waypoint

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import io.github.dl4p1n.waypoint.ui.setup.SetupNote
import io.github.dl4p1n.waypoint.ui.todo.CaptureBar
import io.github.dl4p1n.waypoint.ui.todo.TodoRoute
import io.github.dl4p1n.waypoint.ui.todo.TodoViewModel
import io.github.dl4p1n.waypoint.ui.todo.UiMessage

@Composable
fun MainNavigation() {
  val app = WaypointApp.of(LocalContext.current)
  val backStack = rememberNavBackStack(Main)

  NavDisplay(
    backStack = backStack,
    onBack = { backStack.removeLastOrNull() },
    entryProvider =
      entryProvider {
        entry<Main> {
          val todo = viewModel { TodoViewModel(app.repository, app.settings) }
          TodoRoute(
            todo,
            onOpen = {},
            bottomBar = { CaptureBar(onAdd = todo::capture) },
            topNote = { SetupNote(say = { todo.say(UiMessage(it)) }) },
          )
        }
      },
  )
}
