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
import io.github.dl4p1n.waypoint.ui.home.HomeScreen
import io.github.dl4p1n.waypoint.ui.lists.ListsScreen
import io.github.dl4p1n.waypoint.ui.lists.listsEntries
import io.github.dl4p1n.waypoint.ui.notes.NotesScreen
import io.github.dl4p1n.waypoint.ui.notes.notesEntries
import io.github.dl4p1n.waypoint.ui.settings.BedtimePage
import io.github.dl4p1n.waypoint.ui.settings.SettingsScreen
import io.github.dl4p1n.waypoint.ui.settings.settingsEntries
import io.github.dl4p1n.waypoint.ui.todo.TodoPage
import io.github.dl4p1n.waypoint.ui.week.WeekScreen
import io.github.dl4p1n.waypoint.ui.week.weekEntries

/**
 * One page: its route, its name, its screen, and any screens of its own that open over it (registered by the page's
 * own package, so a page's sub-screens never touch this file).
 */
class Page(
  val route: Route,
  val label: String,
  val entries: EntryProviderScope<NavKey>.() -> Unit = {},
  val content: @Composable () -> Unit,
)

/** Every page. The bottom bar holds the first four through [Tab]; More opens the rest. Adding a page is one line here. */
val Pages: List<Page> =
  listOf(
    Page(Route.Home, "Home") { HomeScreen() },
    Page(Route.Todo, "To do") { TodoPage() },
    Page(Route.Week, "Week", { weekEntries() }) { WeekScreen() },
    Page(Route.Budget, "Budget", { budgetEntries() }) { BudgetScreen() },
    Page(Route.Lists, "Lists", { listsEntries() }) { ListsScreen() },
    Page(Route.Notes, "Notes", { notesEntries() }) { NotesScreen() },
    Page(Route.History, "History", { historyEntries() }) { HistoryScreen() },
    Page(Route.Settings, "Settings", { settingsEntries() }) { SettingsScreen() },
    Page(Route.Bedtime, "Bedtime") { BedtimePage() },
    Page(Route.Find, FindAnywhere.TITLE) { FindScreen() },
  )

/** The bottom bar's five buttons, in order. More has no page of its own: it lifts a sheet with the rest. */
enum class Tab(val label: String, val route: Route?) {
  Home("Home", Route.Home),
  Todo("To do", Route.Todo),
  Week("Week", Route.Week),
  Budget("Budget", Route.Budget),
  More("More", null);

  companion object {
    /** The button lit for a page: its own, or More for a page More opened. */
    fun of(route: Route): Tab = entries.firstOrNull { it.route == route } ?: More
  }
}

/** What More's sheet lists, grouped as in the mockup: Plan, then Keep, then Settings under a rule. Find is at its top. */
enum class MoreItem(val label: String, val route: Route) {
  Find(FindAnywhere.TITLE, Route.Find),
  WaitingOn("Waiting on", Route.Todo),
  Bedtime("Bedtime", Route.Bedtime),
  Lists("Lists", Route.Lists),
  Notes("Notes", Route.Notes),
  History("History", Route.History),
  Settings("Settings", Route.Settings);

  companion object {
    val Plan = listOf(WaitingOn, Bedtime)
    val Keep = listOf(Lists, Notes, History)
  }
}
