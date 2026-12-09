package io.github.dl4p1n.waypoint

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import io.github.dl4p1n.waypoint.core.find.FindAnywhere
import io.github.dl4p1n.waypoint.ui.budget.BudgetScreen
import io.github.dl4p1n.waypoint.ui.budget.budgetEntries
import io.github.dl4p1n.waypoint.ui.find.FindScreen
import io.github.dl4p1n.waypoint.ui.history.HistoryScreen
import io.github.dl4p1n.waypoint.ui.history.historyEntries
import io.github.dl4p1n.waypoint.ui.lists.ListsScreen
import io.github.dl4p1n.waypoint.ui.lists.listsEntries
import io.github.dl4p1n.waypoint.ui.notes.NotesScreen
import io.github.dl4p1n.waypoint.ui.notes.notesEntries
import io.github.dl4p1n.waypoint.ui.settings.SettingsScreen
import io.github.dl4p1n.waypoint.ui.settings.settingsEntries
import io.github.dl4p1n.waypoint.ui.todo.TodoPage
import io.github.dl4p1n.waypoint.ui.week.WeekScreen
import io.github.dl4p1n.waypoint.ui.week.weekEntries

/**
 * One page in the page list: its route, its name there, its screen, and any screens of its own that open over it
 * (registered by the page's own package, so a page's sub-screens never touch this file).
 */
class Page(
  val route: Route,
  val label: String,
  val entries: EntryProviderScope<NavKey>.() -> Unit = {},
  val content: @Composable () -> Unit,
)

/** The pages, in the order the page list shows them, as on the PC. Adding or removing a page is one line here. */
val Pages: List<Page> =
  listOf(
    Page(Route.Todo, "To do") { TodoPage() },
    Page(Route.Week, "Week", { weekEntries() }) { WeekScreen() },
    Page(Route.Lists, "Lists", { listsEntries() }) { ListsScreen() },
    Page(Route.Notes, "Notes", { notesEntries() }) { NotesScreen() },
    Page(Route.Budget, "Budget", { budgetEntries() }) { BudgetScreen() },
    Page(Route.History, "History", { historyEntries() }) { HistoryScreen() },
    Page(Route.Settings, "Settings", { settingsEntries() }) { SettingsScreen() },
    Page(Route.Find, FindAnywhere.TITLE) { FindScreen() },
  )
