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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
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
import io.github.dl4p1n.waypoint.nav.AfterSwipe
import io.github.dl4p1n.waypoint.nav.BarGlide
import io.github.dl4p1n.waypoint.nav.PageSwipe
import io.github.dl4p1n.waypoint.ui.common.reducedMotion
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.ViewModel
import io.github.dl4p1n.waypoint.ui.common.LocalPageShown
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner

object NavTags {
  const val BOTTOM_BAR = "bottom-bar"
  const val MORE_SHEET = "more-sheet"
  const val SCRIM = "more-scrim"
  const val BUDGET_DOT = "budget-dot"
  const val BAR_TRACK = "bar-track"
  const val PAGES = "tab-pages"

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

private class BooleanHolder(var value: Boolean)

/**
 * The app's frame: the page showing, and the bottom bar under it with Home, To do, Week, Budget and More. More lifts
 * a sheet over the page with the rest, grouped as Plan (Waiting on, Bedtime) and Keep (Lists, Notes, History), then
 * Settings, with Find at its top. Home, To do, Week and Budget are one pager: a sideways swipe moves between them,
 * with the bar's underline following. Back from any page comes Home, and Back from Home leaves the app. A screen
 * opened over a page (Edit, an open list, a note) has the whole screen, never swipes, and the bar slides away while
 * it's open.
 */
@Composable
fun MainNavigation() {
  val app = WaypointApp.of(LocalContext.current)
  val backStack = rememberNavBackStack(Route.Home)
  // A stack saved by an older version had Home under To do, Week or Budget: they're one page now, so Home goes.
  remember(backStack) { if (backStack.size > 1 && backStack[0] == Route.Home && backStack[1] in TabRoutes) backStack.removeAt(0) }
  var moreOpen by rememberSaveable { mutableStateOf(false) }
  val moves = remember { MoveHolder() }
  val top = backStack.lastOrNull()
  val current = backStack.lastOrNull { it is Route } as? Route ?: Route.Home
  val shell = viewModel { ShellViewModel(HomeSources(app)) }
  val glance by shell.state.collectAsStateWithLifecycle()

  // Home, To do, Week and Budget are one pager, swiped between; the page at the bottom of the stack is its page.
  val base = backStack.firstOrNull() as? Route ?: Route.Home
  val baseIndex = TabRoutes.indexOf(base).coerceAtLeast(0)
  val pager = rememberPagerState(initialPage = baseIndex) { TabRoutes.size }
  // Kept by the activity, not the composition, so turning the phone (or any other change that recreates it) keeps
  // each page's ViewModels.
  val stores = viewModel { PageStores(TabRoutes.size) }
  val reduce by rememberUpdatedState(reducedMotion())

  val nav =
    remember(backStack) {
      object : AppNav {
        override fun open(key: NavKey) {
          // A page from the bar is shown as one, never stacked over another.
          if (key is Route && key in TabRoutes) return goTo(key)
          moreOpen = false
          moves.move = Move.Push
          backStack.add(key)
        }

        override fun back() {
          if (backStack.size <= 1) {
            if (backStack.lastOrNull() != Route.Home) goTo(Route.Home)
            return
          }
          moves.move = if (backStack.last() is Route) Move.Switch else Move.Pop
          backStack.removeAt(backStack.lastIndex)
        }

        override fun close(key: NavKey) {
          if (backStack.lastOrNull() == key) back()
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

  // A tapped budget notification: Budget comes forward, and shows the section it's about. A screen open over the page
  // stays open, as for something shared, so nothing typed there is lost.
  val openBudget by app.openBudget.collectAsStateWithLifecycle()
  LaunchedEffect(openBudget) {
    val section = openBudget ?: return@LaunchedEffect
    app.budgetSection.value = section
    moreOpen = false
    moves.move = Move.Switch
    showUnderScreens(backStack, Route.Budget)
    app.openBudget.value = null
  }

  // Something shared to Waypoint, or the Quick Settings tile: To do comes forward, where its capture box takes it. A
  // screen open over the page stays open, with To do under it (see showTodoForCapture).
  val captureDraft by CaptureActivity.pending.collectAsStateWithLifecycle()
  LaunchedEffect(captureDraft) {
    if (captureDraft == null) return@LaunchedEffect
    moreOpen = false
    moves.move = Move.Switch
    showTodoForCapture(backStack)
  }

  // The pages swiped: the underline follows the swipe, and where it settles becomes the page showing.
  // A page picked on the bar while a swipe is under way wins: once the swipe lets go, the pager goes to the pick
  // rather than making the page it settled on the one showing. The rules are PageSwipe's, the same as the iPhone's.
  val dragged by pager.interactionSource.collectIsDraggedAsState()
  var swiping by remember { mutableStateOf(false) }
  var pickedMidSwipe by remember { mutableStateOf(false) }
  fun swipeUnderWay() = PageSwipe.underWay(dragged, swiping, pager.isScrollInProgress)
  suspend fun slideTo(index: Int) {
    if (reduce) pager.scrollToPage(index)
    else pager.animateScrollToPage(index, animationSpec = tween(BarGlide.GLIDE_MS, easing = Motion.Standard))
  }
  LaunchedEffect(pager) {
    snapshotFlow { dragged to PageSwipe.atRest(dragged, pager.isScrollInProgress, pager.currentPageOffsetFraction) }
      .collect { (held, atRest) ->
        val showing = TabRoutes.indexOf(backStack.lastOrNull())
        if (held) {
          swiping = showing >= 0
        } else if (atRest && swiping) {
          val picked = pickedMidSwipe
          swiping = false
          pickedMidSwipe = false
          when (PageSwipe.whenSettled(pager.currentPage, showing, picked)) {
            AfterSwipe.Stay -> {}
            // Only the page: More, opened while the swipe was settling, stays open over it.
            AfterSwipe.ShowSettled -> {
              moves.move = Move.Switch
              showPage(backStack, TabRoutes[pager.currentPage])
            }
            // Its own coroutine: a new swipe that interrupts the slide mustn't stop this watching.
            AfterSwipe.SlideToPick -> launch { slideTo(showing) }
          }
        }
      }
  }
  // A page picked another way (the bar, a link): the pager slides there, or is simply there when it comes back from
  // a page or screen over it. It's left alone while hidden, so a page fading out doesn't turn as it goes.
  val pagerShown = top in TabRoutes
  val wasShown = remember { BooleanHolder(pagerShown) }
  LaunchedEffect(baseIndex, pagerShown) {
    val slide = wasShown.value
    wasShown.value = pagerShown
    if (!pagerShown) {
      // A page or screen covers the pager, and any swipe still settling is over.
      swiping = false
      pickedMidSwipe = false
      return@LaunchedEffect
    }
    // A finger on the pages, or the fling after it, holds the pager, so the pick waits for the swipe to settle.
    if (swipeUnderWay()) {
      swiping = true
      pickedMidSwipe = true
      return@LaunchedEffect
    }
    swiping = false
    if (PageSwipe.isOn(baseIndex, pager.currentPage, pager.currentPageOffsetFraction)) return@LaunchedEffect
    if (slide) slideTo(baseIndex) else pager.scrollToPage(baseIndex)
  }

  val colors = WaypointTheme.colors
  CompositionLocalProvider(LocalAppNav provides nav) {
    // Back from To do, Week or Budget comes Home, as when Home was under them. Registered before the pages, so a
    // page's own Back (closing its search) is asked first.
    BackHandler(enabled = backStack.size == 1 && top != Route.Home) { nav.goTo(Route.Home) }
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
            current = Tab.of(current),
            // The underline follows a swipe, until a pick on the bar takes over.
            swipe = if (swiping && !pickedMidSwipe) ({ BarGlide.pagerPosition(pager.currentPage, pager.currentPageOffsetFraction, TabRoutes.size) }) else null,
            budgetAlert = glance.paymentsToSort > 0,
            onPick = { tab ->
              val route = tab.route
              if (route != null && swipeUnderWay()) pickedMidSwipe = true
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
                if (page.route in TabRoutes) {
                  // All four are the one pager, so moving between them keeps it (and swipes) in place.
                  addEntryProvider(page.route, contentKey = TAB_PAGES) {
                    TabPages(pager, stores, swipeable = PageSwipe.allowed(free = !moreOpen, swiping))
                  }
                } else {
                  addEntryProvider(page.route) { page.content() }
                }
                page.entries(this)
              }
              // Screens any page can open.
              entry<Edit> { key ->
                val edit = viewModel { EditViewModel(app.repository, app.doses, app.messages, key.itemId, createSavedStateHandle()) }
                EditRoute(edit, onClose = { nav.close(key) })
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

/** The pages on the bar, in its order: one pager, swiped between. */
internal val TabRoutes: List<Route> = Tab.entries.mapNotNull { it.route }

/** The content key the bar's pages share, so they're one entry: the pager. */
private const val TAB_PAGES = "tab-pages"

/**
 * Shows [page]. A page on the bar is the stack's only page (the pager's page), and Back from it comes Home. Any other
 * page goes over Home, so Back comes home. Either way everything over it is cleared.
 */
internal fun showPage(backStack: NavBackStack<NavKey>, page: NavKey) {
  if (backStack.size == 1 && backStack.first() == page) return
  val bottom = if (page in TabRoutes) page else Route.Home
  if (backStack.firstOrNull() != bottom) {
    if (backStack.isEmpty()) backStack.add(bottom) else backStack[0] = bottom
  }
  while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
  if (page != bottom) backStack.add(page)
}

/**
 * Something shared to Waypoint, or the Quick Settings tile: To do becomes the page, where its capture box takes the
 * draft. A screen open over the page (a half-filled Edit, an open list or note) stays open on top, with To do under
 * it, so nothing typed there is lost and Back from it lands on To do with the draft in the box. With only pages open,
 * To do simply shows.
 */
internal fun showTodoForCapture(backStack: NavBackStack<NavKey>) = showUnderScreens(backStack, Route.Todo)

/** Shows [page], one on the bar, keeping any screens open over the pages on top of it. */
internal fun showUnderScreens(backStack: NavBackStack<NavKey>, page: Route) {
  val screens = backStack.takeLastWhile { it !is Route }
  if (screens.isEmpty() || screens.size == backStack.size) return showPage(backStack, page)
  val keep = backStack.size - screens.size
  // The pages under the screens go, and the page takes their place.
  if (keep > 1) repeat(keep - 1) { backStack.removeAt(1) }
  if (backStack[0] != page) backStack[0] = page
}

/**
 * Home, To do, Week and Budget side by side, swiped between. Each keeps its own ViewModels in [stores] (To do and Week
 * both have a To do model, with different settings). A sideways scroll inside a page (a row of chips) keeps to the page
 * and never turns it; screens opened over a page are their own entries, so they never swipe. [swipeable] is off while
 * More's sheet is over the page, once any swipe under way is done.
 */
@Composable
private fun TabPages(pager: PagerState, stores: PageStores, swipeable: Boolean) {
  HorizontalPager(
    pager,
    Modifier.fillMaxSize().testTag(NavTags.PAGES),
    userScrollEnabled = swipeable,
    key = { TabRoutes[it].toString() },
  ) { index ->
    val page = Pages.first { it.route == TabRoutes[index] }
    // Only the page showing is read out, and only it takes the app's messages; a neighbour composed ahead of a swipe
    // stays silent.
    val shown = index == pager.currentPage
    CompositionLocalProvider(LocalViewModelStoreOwner provides stores[index], LocalPageShown provides shown) {
      Box(Modifier.fillMaxSize().then(if (shown) Modifier else Modifier.clearAndSetSemantics {}).nestedScroll(KeepSidewaysInPage)) { page.content() }
    }
  }
}

/** Takes what's left of a sideways scroll or fling inside a page, so it never reaches the pager. */
private val KeepSidewaysInPage =
  object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = Offset(available.x, 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = Velocity(available.x, 0f)
  }

/**
 * A ViewModel store for each of the pager's pages. It's a ViewModel of the activity's, so the pages' ViewModels outlive
 * the phone turning, and go when the activity is finished for good.
 */
internal class PageStores(count: Int) : ViewModel() {
  private val owners =
    List(count) {
      object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
      }
    }

  operator fun get(index: Int): ViewModelStoreOwner = owners[index]

  override fun onCleared() = owners.forEach { it.viewModelStore.clear() }
}
