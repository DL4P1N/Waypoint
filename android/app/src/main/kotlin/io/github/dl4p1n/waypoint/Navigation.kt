package io.github.dl4p1n.waypoint

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.capture.CaptureActivity
import io.github.dl4p1n.waypoint.ui.settings.SyncPair
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import io.github.dl4p1n.waypoint.ui.common.AppNav
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.edit.EditRoute
import io.github.dl4p1n.waypoint.ui.edit.EditViewModel
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

object NavTags {
  const val PAGE_LIST = "page-list"

  fun page(route: Route) = "page-${route::class.simpleName}"
}

/**
 * The app's frame. The PC switches pages with a column of names down the left of its window, so the phone has the
 * same list in a side sheet, opened from the button at the top left of every page. There are six pages, more than a
 * bottom bar holds, and a side list keeps them in the PC's order and look. To do is always at the bottom of the
 * stack, so Back from any page comes home to To do, and Back from To do leaves the app.
 */
@Composable
fun MainNavigation() {
  val app = WaypointApp.of(LocalContext.current)
  val backStack = rememberNavBackStack(Route.Todo)
  val drawer = rememberDrawerState(DrawerValue.Closed)
  val scope = rememberCoroutineScope()
  val current = backStack.lastOrNull { it is Route } as? Route ?: Route.Todo

  val nav =
    remember(backStack) {
      object : AppNav {
        override fun open(key: NavKey) {
          backStack.add(key)
        }

        override fun back() {
          if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
        }

        override fun goTo(page: NavKey) {
          scope.launch { drawer.close() }
          showPage(backStack, page)
        }

        override fun openPageList() {
          scope.launch { drawer.open() }
        }
      }
    }

  // A pairing link the camera app opened (and the app took) opens Pair with your PC, which reads it.
  val pairLink by app.pairLink.collectAsStateWithLifecycle()
  LaunchedEffect(pairLink) { if (pairLink != null && backStack.lastOrNull() != SyncPair) backStack.add(SyncPair) }

  // Something shared to Waypoint, or the Quick Settings tile: To do comes forward, where its capture box takes it.
  val captureDraft by CaptureActivity.pending.collectAsStateWithLifecycle()
  LaunchedEffect(captureDraft) {
    if (captureDraft != null) {
      drawer.close()
      showPage(backStack, Route.Todo)
    }
  }

  CompositionLocalProvider(LocalAppNav provides nav) {
    ModalNavigationDrawer(
      drawerState = drawer,
      // Only an open list can be swiped shut. Swiping in from the edge is the phone's Back gesture.
      gesturesEnabled = drawer.isOpen,
      scrimColor = WaypointTheme.colors.scrim,
      drawerContent = { PageList(current, today = app.repository.now().toLocalDate(), onPick = { nav.goTo(it.route) }) },
    ) {
      NavDisplay(
        backStack = backStack,
        onBack = { nav.back() },
        // Each screen keeps its own state and ViewModel, which go when the screen is closed.
        entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
        entryProvider =
          entryProvider {
            Pages.forEach { page ->
              addEntryProvider(page.route) { page.content() }
              page.entries(this)
            }
            // Screens any page can open.
            entry<Edit> { key ->
              val edit = viewModel { EditViewModel(app.repository, app.messages, key.itemId) }
              EditRoute(edit, onClose = { if (backStack.lastOrNull() == key) backStack.removeLastOrNull() })
            }
          },
      )
    }
  }
}

/** Shows [page] with To do under it, so Back comes home. Picking To do clears everything over it. */
internal fun showPage(backStack: NavBackStack<NavKey>, page: NavKey) {
  if (backStack.lastOrNull() == page) return
  while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
  if (backStack.firstOrNull() != Route.Todo) {
    backStack.clear()
    backStack.add(Route.Todo)
  }
  if (page != Route.Todo) backStack.add(page)
}

private val dateFormat = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)

/**
 * The page list, as the PC's left column: today's date at the top like the PC's top bar, then the page names. The
 * page showing has the surface fill, a 3 dp accent bar at its start, and SemiBold.
 */
@Composable
private fun PageList(current: Route, today: LocalDate, onPick: (Page) -> Unit) {
  val colors = WaypointTheme.colors
  ModalDrawerSheet(
    drawerShape = RectangleShape,
    drawerContainerColor = colors.background,
    drawerContentColor = colors.text,
    drawerTonalElevation = 0.dp,
    modifier = Modifier.width(280.dp).border(1.dp, colors.rule).testTag(NavTags.PAGE_LIST),
  ) {
    Column(Modifier.statusBarsPadding()) {
      Text(
        today.format(dateFormat),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(start = 20.dp, end = 16.dp, top = 18.dp, bottom = 18.dp),
      )
      HorizontalDivider(color = colors.rule)
      Spacer(Modifier.height(12.dp))
      Column(Modifier.selectableGroup()) {
        Pages.forEach { page ->
          val picked = page.route == current
          Row(
            Modifier.fillMaxWidth()
              .padding(horizontal = 8.dp, vertical = 2.dp)
              .heightIn(min = 48.dp)
              .background(if (picked) colors.surface else colors.background)
              .selectable(
                selected = picked,
                onClick = { onPick(page) },
                role = Role.Tab,
                interactionSource = remember { MutableInteractionSource() },
                indication = androidx.compose.material3.ripple(color = colors.text),
              )
              .testTag(NavTags.page(page.route)),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(Modifier.width(3.dp).height(32.dp).background(if (picked) colors.accent else colors.background))
            Text(
              page.label,
              style = MaterialTheme.typography.bodyLarge,
              fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
              modifier = Modifier.padding(start = 13.dp, end = 12.dp),
            )
          }
        }
      }
    }
  }
}
