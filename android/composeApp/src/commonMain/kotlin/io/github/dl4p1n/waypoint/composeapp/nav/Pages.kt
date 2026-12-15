package io.github.dl4p1n.waypoint.composeapp.nav

import androidx.compose.ui.graphics.vector.ImageVector
import io.github.dl4p1n.waypoint.composeapp.ui.WaypointIcons

/** The bottom bar's five buttons, in order. More opens the sheet with the rest; the others open their page. */
enum class Tab(val label: String, val icon: ImageVector) {
  Home("Home", WaypointIcons.Home),
  Todo("To do", WaypointIcons.Todo),
  Week("Week", WaypointIcons.Week),
  Budget("Budget", WaypointIcons.Budget),
  More("More", WaypointIcons.More);

  /** The page the button opens, or null for More, which opens the sheet. */
  val page: Page?
    get() =
      when (this) {
        Home -> Page.Home
        Todo -> Page.Todo
        Week -> Page.Week
        Budget -> Page.Budget
        More -> null
      }
}

/**
 * Every page the iPhone app can show, as the Android app's B layout groups them: four on the bottom bar, the rest in
 * More (Plan: Waiting on, Bedtime; Keep: Lists, Notes, History; then Settings, and Find at the sheet's top). [tab]
 * is the bar button that's lit while the page shows. [live] pages have their real screen on the iPhone; the others
 * show a plain "isn't on the iPhone yet" page until theirs moves over. To bring one over: write its screen and route
 * it in `PageContent` (WaypointApp.kt), in place of its stand-in in pages/ComingPages.kt, and set [live].
 */
enum class Page(val label: String, val tab: Tab, val icon: ImageVector, val live: Boolean = false) {
  Home("Home", Tab.Home, WaypointIcons.Home, live = true),
  Todo("To do", Tab.Todo, WaypointIcons.Todo, live = true),
  Week("Week", Tab.Week, WaypointIcons.Week, live = true),
  Budget("Budget", Tab.Budget, WaypointIcons.Budget, live = true),
  WaitingOn("Waiting on", Tab.More, WaypointIcons.WaitingOn, live = true),
  Bedtime("Bedtime", Tab.More, WaypointIcons.Bedtime, live = true),
  Lists("Lists", Tab.More, WaypointIcons.Lists, live = true),
  Notes("Notes", Tab.More, WaypointIcons.Notes, live = true),
  History("History", Tab.More, WaypointIcons.History, live = true),
  Find("Find", Tab.More, WaypointIcons.Find, live = true),
  Settings("Settings", Tab.More, WaypointIcons.Settings, live = true);

  companion object {
    /** A page by its name or label, any case, spaces ignored ("Lists", "to do", "WaitingOn", "Waiting on"), or null. */
    fun named(asked: String): Page? {
      val wanted = asked.filterNot { it.isWhitespace() }
      return entries.firstOrNull { page -> page.name.equals(wanted, true) || page.label.filterNot { it.isWhitespace() }.equals(wanted, true) }
    }
  }
}
