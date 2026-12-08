package io.github.dl4p1n.waypoint

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import io.github.dl4p1n.waypoint.ui.edit.EditRoute
import io.github.dl4p1n.waypoint.ui.edit.EditViewModel
import io.github.dl4p1n.waypoint.ui.setup.SetupNote
import io.github.dl4p1n.waypoint.ui.todo.CaptureBar
import io.github.dl4p1n.waypoint.ui.todo.ItemMenu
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
    // Each screen keeps its own state and ViewModel, which go when the screen is closed.
    entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
    entryProvider =
      entryProvider {
        entry<Main> {
          val todo = viewModel { TodoViewModel(app.repository, app.settings, app.messages) }
          TodoRoute(
            todo,
            onOpen = { backStack.add(Edit(it.id)) },
            bottomBar = { CaptureBar(onAdd = todo::capture) },
            topNote = { SetupNote(say = { todo.say(UiMessage(it)) }) },
            menu = { ItemMenu(it, todo) },
            onAdd = { backStack.add(Edit()) },
          )
        }
        entry<Edit> { key ->
          val edit = viewModel { EditViewModel(app.repository, app.messages, key.itemId) }
          EditRoute(edit, onClose = { if (backStack.lastOrNull() == key) backStack.removeLastOrNull() })
        }
      },
  )
}
