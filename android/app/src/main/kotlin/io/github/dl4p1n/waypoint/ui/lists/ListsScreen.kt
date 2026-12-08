package io.github.dl4p1n.waypoint.ui.lists

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import io.github.dl4p1n.waypoint.ui.common.EmptyPage
import io.github.dl4p1n.waypoint.ui.common.PageScaffold

/** The Lists page. A placeholder for now: its own agent fills it in, in this package only. */
@Composable
fun ListsScreen() {
  PageScaffold(title = "Lists") { padding -> EmptyPage(padding) }
}

/**
 * Screens that open over the Lists page, such as a form. Register each with entry<YourKey> { ... } here, with its
 * key in this package, and open it with LocalAppNav.current?.open(YourKey(...)).
 */
fun EntryProviderScope<NavKey>.listsEntries() {}
