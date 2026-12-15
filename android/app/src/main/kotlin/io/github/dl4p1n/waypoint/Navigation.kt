package io.github.dl4p1n.waypoint

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay
import io.github.dl4p1n.waypoint.capture.CaptureActivity
import io.github.dl4p1n.waypoint.ui.common.AppNav
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.Motion
import io.github.dl4p1n.waypoint.ui.edit.EditRoute
import io.github.dl4p1n.waypoint.ui.edit.EditViewModel
import io.github.dl4p1n.waypoint.ui.home.HomeSources
import io.github.dl4p1n.waypoint.ui.home.ShellViewModel
import io.github.dl4p1n.waypoint.ui.nav.BottomBar
import io.github.dl4p1n.waypoint.ui.nav.MoreSheet
import io.github.dl4p1n.waypoint.ui.settings.SyncPair
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.todo.showWaitingOn

object NavTags {
  const val BOTTOM_BAR = "bottom-bar"
  const val MORE_SHEET = "more-sheet"
  const val SCRIM = "more-scrim"
  const val BUDGET_DOT = "budget-dot"

  fun tab(tab: Tab) = "tab-${tab.name}"

  fun more(item: MoreItem) = "more-${item.name}"
}

/** How the last change to the back stack moved, so the screens animate to match. */
private enum class Move {
  /** A page from the bottom bar or More: a quick crossfade with a few dp of rise. */
  Switch,

  /** A screen opened over a page: it slides in from the end. */
  Push,

  /** Back from that screen: the reverse. */
  Pop,
}

private class MoveHolder(var move: Move = Move.Switch)

/**
 * The app's frame: the page showing, and the bottom bar under it with Home, To do, Week, Budget and More. More lifts
 * a sheet over the page with the rest, grouped as Plan (Waiting on, Bedtime) and Keep (Lists, Notes, History), then
 * Settings, with Find at its top. Home is always at the bottom of the stack, so Back from any page comes Home, and
 * Back from Home leaves the app. A screen opened over a page (Edit, an open list, a note) has the whole screen, and
 * the bar slides away while it's open.
 */
@Composable
fun MainNavigation() {
  val app = WaypointApp.of(LocalContext.current)
  val backStack = rememberNavBackStack(Route.Home)
  var moreOpen by rememberSaveable { mutableStateOf(false) }
  val moves = remember { MoveHolder() }
  val top = backStack.lastOrNull()
  val current = backStack.lastOrNull { it is Route } as? Route ?: Route.Home
  val shell = viewModel { ShellViewModel(HomeSources(app)) }
  val glance by shell.state.collectAsStateWithLifecycle()

  val nav =
    remember(backStack) {
      object : AppNav {
        override fun open(key: NavKey) {
          moreOpen = false
          moves.move = Move.Push
          backStack.add(key)
        }

        override fun back() {
          if (backStack.size <= 1) return
          moves.move = if (backStack.last() is Route) Move.Switch else Move.Pop
          backStack.removeAt(backStack.lastIndex)
        }

        override fun goTo(page: NavKey) {
          moreOpen = false
          moves.move = Move.Switch
          showPage(backStack, page)
        }

        override fun openMore() {
          moreOpen = true
        }
      }
    }

  // A pairing link the camera app opened (and the app took) opens Pair with your PC, which reads it.
  val pairLink by app.pairLink.collectAsStateWithLifecycle()
  LaunchedEffect(pairLink) { if (pairLink != null && backStack.lastOrNull() != SyncPair) nav.open(SyncPair) }

  // Something shared to Waypoint, or the Quick Settings tile: To do comes forward, where its capture box takes it.
  val captureDraft by CaptureActivity.pending.collectAsStateWithLifecycle()
  LaunchedEffect(captureDraft) { if (captureDraft != null) nav.goTo(Route.Todo) }

  val colors = WaypointTheme.colors
  CompositionLocalProvider(LocalAppNav provides nav) {
    Scaffold(
      containerColor = colors.background,
      contentColor = colors.text,
      // Each page keeps the status bar's room itself; the bar keeps the gesture bar's.
      contentWindowInsets = WindowInsets(0),
      bottomBar = {
        AnimatedVisibility(
          visible = top is Route,
          enter = expandVertically(Motion.enter(Motion.LONG), expandFrom = Alignment.Top) + fadeIn(Motion.enter(Motion.LONG)),
          exit = shrinkVertically(Motion.exit(Motion.MEDIUM), shrinkTowards = Alignment.Top) + fadeOut(Motion.exit()),
        ) {
          BottomBar(
            active = if (moreOpen) Tab.More else Tab.of(current),
            budgetAlert = glance.paymentsToSort > 0,
            onPick = { tab ->
              val route = tab.route
              when {
                route == null -> moreOpen = !moreOpen
                route == current && moreOpen -> moreOpen = false
                else -> nav.goTo(route)
              }
            },
          )
        }
      },
    ) { padding ->
      Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
        NavDisplay(
          backStack = backStack,
          onBack = { if (moreOpen) moreOpen = false else nav.back() },
          // Each screen keeps its own state and ViewModel, which go when the screen is closed.
          entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
          transitionSpec = { if (moves.move == Move.Push) pushIn() else switchIn() },
          popTransitionSpec = { if (moves.move == Move.Pop) popOut() else switchIn() },
          // Back's swipe shows the page underneath following the finger, as a pop does.
          predictivePopTransitionSpec = { popOut() },
          entryProvider =
            entryProvider {
              Pages.forEach { page ->
                addEntryProvider(page.route) { page.content() }
                page.entries(this)
              }
              // Screens any page can open.
              entry<Edit> { key ->
                val edit = viewModel { EditViewModel(app.repository, app.messages, key.itemId) }
                EditRoute(edit, onClose = { if (backStack.lastOrNull() == key) nav.back() })
              }
            },
        )

        // More: the page behind dims, and the sheet rises from the bar.
        AnimatedVisibility(visible = moreOpen, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit(Motion.MEDIUM))) {
          Box(
            Modifier.fillMaxSize()
              .background(colors.scrim)
              .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { moreOpen = false }
              .semantics { contentDescription = "Close More" }
              .testTag(NavTags.SCRIM)
          )
        }
        AnimatedVisibility(
          visible = moreOpen,
          modifier = Modifier.align(Alignment.BottomCenter),
          enter = slideInVertically(Motion.enter(Motion.LONG)) { it } + fadeIn(Motion.enter(Motion.SHORT)),
          exit = slideOutVertically(Motion.exit(Motion.MEDIUM)) { it } + fadeOut(Motion.exit(Motion.MEDIUM)),
        ) {
          MoreSheet(
            glance,
            onPick = { item -> if (item == MoreItem.WaitingOn) nav.showWaitingOn() else nav.goTo(item.route) },
          )
        }
      }
    }
    // Back closes More first. Registered after the pages', so it's asked first.
    BackHandler(enabled = moreOpen) { moreOpen = false }
  }
}

/** A page switch: the new page fades in over a few dp of rise while the old one fades quickly away. */
private fun AnimatedContentTransitionScope<Scene<NavKey>>.switchIn(): ContentTransform =
  (fadeIn(Motion.enter(Motion.MEDIUM, delay = 40)) + slideInVertically(Motion.enter(Motion.MEDIUM)) { it / 60 }) togetherWith fadeOut(Motion.exit(90))

/** A screen opened over a page slides in a little from the end while the page drifts back and fades. */
private fun AnimatedContentTransitionScope<Scene<NavKey>>.pushIn(): ContentTransform =
  (slideInHorizontally(Motion.enter(Motion.LONG)) { it / 5 } + fadeIn(Motion.enter(Motion.MEDIUM))) togetherWith
    (slideOutHorizontally(Motion.exit(Motion.LONG)) { -it / 12 } + fadeOut(Motion.exit(Motion.SHORT)))

/** Back from that screen: the reverse, with the screen leaving on top. */
private fun AnimatedContentTransitionScope<Scene<NavKey>>.popOut(): ContentTransform =
  ((slideInHorizontally(Motion.enter(Motion.LONG)) { -it / 12 } + fadeIn(Motion.enter(Motion.MEDIUM))) togetherWith
      (slideOutHorizontally(Motion.exit(Motion.MEDIUM)) { it / 5 } + fadeOut(Motion.exit(Motion.MEDIUM))))
    .apply { targetContentZIndex = -1f }

/** Shows [page] with Home under it, so Back comes home. Picking Home clears everything over it. */
internal fun showPage(backStack: NavBackStack<NavKey>, page: NavKey) {
  if (backStack.lastOrNull() == page) return
  while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
  if (backStack.firstOrNull() != Route.Home) {
    backStack.clear()
    backStack.add(Route.Home)
  }
  if (page != Route.Home) backStack.add(page)
}
