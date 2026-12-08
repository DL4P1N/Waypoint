package io.github.dl4p1n.waypoint.ui.history

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import io.github.dl4p1n.waypoint.ui.common.EmptyPage
import io.github.dl4p1n.waypoint.ui.common.PageScaffold

/** The History page. A placeholder for now: its own agent fills it in, in this package only. */
@Composable
fun HistoryScreen() {
  PageScaffold(title = "History") { padding -> EmptyPage(padding) }
}

/**
 * Screens that open over the History page, such as a form. Register each with entry<YourKey> { ... } here, with its
 * key in this package, and open it with LocalAppNav.current?.open(YourKey(...)).
 */
fun EntryProviderScope<NavKey>.historyEntries() {}
