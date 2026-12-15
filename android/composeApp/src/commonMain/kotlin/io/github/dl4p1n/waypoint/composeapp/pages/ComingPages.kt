package io.github.dl4p1n.waypoint.composeapp.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.nav.Page
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.EmptyLine
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle

/*
 * The pages that haven't moved to the iPhone yet. Each is one composable that PageContent (WaypointApp.kt) routes
 * to, so bringing a page over is: write its screen, call it from the function here (or route PageContent straight
 * to it and delete the function), and set the page `live` in nav/Pages.kt. Until then each shows the same plain
 * page: its name, and that it isn't on the iPhone yet. No made-up figures.
 */

/** Week: the week's schedule and free time. */
@Composable
fun WeekPage(topBar: PageBar) = ComingSoon(Page.Week, topBar)

/** Budget: safe to spend, categories, payments to sort out. When it lands, it also sets the bar's alert dot. */
@Composable
fun BudgetPage(topBar: PageBar) = ComingSoon(Page.Budget, topBar)

/** Waiting on: what others owe an answer, with nudges. */
@Composable
fun WaitingOnPage(topBar: PageBar) = ComingSoon(Page.WaitingOn, topBar)

/** Bedtime: tonight's bedtime and wind-down. */
@Composable
fun BedtimePage(topBar: PageBar) = ComingSoon(Page.Bedtime, topBar)

/** History: what was done, and when. */
@Composable
fun HistoryPage(topBar: PageBar) = ComingSoon(Page.History, topBar)

/** Find: one search over everything. */
@Composable
fun FindPage(topBar: PageBar) = ComingSoon(Page.Find, topBar)

/** Settings. */
@Composable
fun SettingsPage(topBar: PageBar) = ComingSoon(Page.Settings, topBar)

/** A page that isn't on the iPhone yet: its top bar and title, and one honest line. */
@Composable
private fun ComingSoon(page: Page, topBar: PageBar) {
  Column(Modifier.fillMaxSize().background(WaypointTheme.colors.background)) {
    topBar(page.label) {}
    PageTitle(page.label)
    EmptyLine("${page.label} isn't on the iPhone yet. It's coming.", Modifier.padding(top = 4.dp))
  }
}
