package io.github.dl4p1n.waypoint.composeapp

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Velocity
import io.github.dl4p1n.waypoint.composeapp.notify.NotificationsOffNote
import io.github.dl4p1n.waypoint.composeapp.ui.GoesBack
import io.github.dl4p1n.waypoint.composeapp.ui.LocalOverlayCount
import io.github.dl4p1n.waypoint.composeapp.ui.LocalReduceMotion
import io.github.dl4p1n.waypoint.composeapp.ui.OverlayCount
import io.github.dl4p1n.waypoint.nav.AfterSwipe
import io.github.dl4p1n.waypoint.nav.BarGlide
import io.github.dl4p1n.waypoint.nav.KeyboardWay
import io.github.dl4p1n.waypoint.nav.PageSwipe
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.dl4p1n.waypoint.composeapp.bedtime.BedtimeModel
import io.github.dl4p1n.waypoint.composeapp.bedtime.BedtimeScreen
import io.github.dl4p1n.waypoint.composeapp.bedtime.BedtimeUi
import io.github.dl4p1n.waypoint.composeapp.bedtime.TonightSection
import io.github.dl4p1n.waypoint.composeapp.find.FindModel
import io.github.dl4p1n.waypoint.composeapp.find.FindScreen
import io.github.dl4p1n.waypoint.composeapp.history.HistoryModel
import io.github.dl4p1n.waypoint.composeapp.history.HistoryScreen
import io.github.dl4p1n.waypoint.budget.BudgetModel
import io.github.dl4p1n.waypoint.composeapp.budget.BudgetScreen
import io.github.dl4p1n.waypoint.composeapp.budget.MoneyGlance
import io.github.dl4p1n.waypoint.composeapp.budget.StatementPicker
import io.github.dl4p1n.waypoint.composeapp.home.HomeLinks
import io.github.dl4p1n.waypoint.composeapp.home.HomeScreen
import io.github.dl4p1n.waypoint.composeapp.lists.ListsScreen
import io.github.dl4p1n.waypoint.composeapp.nav.BottomBar
import io.github.dl4p1n.waypoint.composeapp.nav.MoreSheet
import io.github.dl4p1n.waypoint.composeapp.nav.Page
import io.github.dl4p1n.waypoint.composeapp.nav.Tab
import io.github.dl4p1n.waypoint.composeapp.notes.NotesScreen
import io.github.dl4p1n.waypoint.composeapp.notify.NotificationPermission
import io.github.dl4p1n.waypoint.composeapp.notify.NotificationsAsk
import io.github.dl4p1n.waypoint.composeapp.settings.SettingsDeps
import io.github.dl4p1n.waypoint.composeapp.settings.SettingsScreen
import io.github.dl4p1n.waypoint.composeapp.pages.BedtimePage
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.todo.EditScreen
import io.github.dl4p1n.waypoint.composeapp.sessions.SessionCard
import io.github.dl4p1n.waypoint.composeapp.spots.SaveSpotScreen
import io.github.dl4p1n.waypoint.composeapp.todo.TodoScreen
import io.github.dl4p1n.waypoint.sessions.SessionModel
import io.github.dl4p1n.waypoint.suggest.SuggestionModel
import io.github.dl4p1n.waypoint.spots.SpotModel
import io.github.dl4p1n.waypoint.composeapp.week.WeekScreen
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import io.github.dl4p1n.waypoint.composeapp.ui.OpenedOver
import io.github.dl4p1n.waypoint.composeapp.ui.arrive
import io.github.dl4p1n.waypoint.composeapp.ui.ignoringTaps
import io.github.dl4p1n.waypoint.composeapp.ui.KeyboardStrip
import io.github.dl4p1n.waypoint.composeapp.ui.pageSlidePx
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageTopBar
import io.github.dl4p1n.waypoint.composeapp.waiting.WaitingModel
import io.github.dl4p1n.waypoint.composeapp.waiting.WaitingOnScreen
import io.github.dl4p1n.waypoint.find.FoundTarget
import io.github.dl4p1n.waypoint.find.FoundThing
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.SeriesCorrections
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import kotlinx.datetime.LocalDate
import io.github.dl4p1n.waypoint.lists.ListsModel
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import io.github.dl4p1n.waypoint.week.WeekModel

/**
 * The iPhone app, in the approved B layout: the page showing, the bottom bar (Home, To do, Week, Budget, More) under
 * it, and More's sheet over the page, above the bar. Home, To do, Week and Budget are one pager, swiped between with
 * the bar's underline following; More's pages fade up and slide a little in from the right. The bar's highlighted icon lifts with its label for a
 * moment; the sheet slides up over a fading scrim. An open list or note fills the screen with its own ← and the
 * bar steps aside for it, and for the keyboard. The home indicator's room stays under the bar (or under the page when
 * the bar is away), and the keyboard's room under whatever is at the bottom. While the keyboard is up a strip with
 * Done sits over it, and a tap on the page beside a box puts it away too (see KeyboardWay): the iPhone has no back
 * gesture for that, and the bar, the way between pages, is away until it's down.
 *
 * [startPage] picks the page, [startWithMore] opens More's sheet, and [openList] opens that list on Lists (a test
 * launch's screenshots; see Launch.kt). [waiting], [history] and [find] are the Waiting on, History and Find pages'
 * models; a thing Find found opens on its own page (To do, the list, the note, or History searched for it). [week] is
 * Week's model and [prefs] where small choices are kept (Week's filter). [bedtime] is the Bedtime page's model, which
 * also feeds Home's Tonight and More's Bedtime line; [permission] puts the notifications question at the top of To
 * do; [pageRequests] opens a page from outside, such as a tapped notification. [settings] is what
 * the Settings page reads and changes: sync, work hours and the summaries. [budget] is Budget's model:
 * the bar's Budget button gets its red dot while a payment app payment needs an answer, Home glances at it, and a
 * purchase Find found opens on Budget's Purchases. [spots] is Save my spot's form, opened from To do and tonight's
 * list. [suggestion] is what To do suggests next, with I have 15 minutes and Low energy. [statementPicker] is the phone's file picker for Budget's bank file
 * import.
 */
@Composable
fun WaypointApp(
  todo: TodoModel,
  lists: ListsModel,
  notes: NotesModel,
  waiting: WaitingModel,
  history: HistoryModel,
  find: FindModel,
  week: WeekModel,
  budget: BudgetModel,
  prefs: KeyValues,
  settings: SettingsDeps,
  startPage: Page = Page.Home,
  startWithMore: Boolean = false,
  openList: String? = null,
  bedtime: BedtimeModel? = null,
  permission: NotificationPermission? = null,
  pageRequests: Flow<Page>? = null,
  statementPicker: StatementPicker? = null,
  corrections: SeriesCorrections? = null,
  commitments: ((LocalDate) -> Flow<Commitments>)? = null,
  spots: SpotModel? = null,
  sessions: SessionModel? = null,
  suggestion: SuggestionModel? = null,
) {
  WaypointTheme(settings.look) {
    var page by remember { mutableStateOf(startPage) }
    var moreOpen by remember { mutableStateOf(startWithMore) }
    var openListId by remember { mutableStateOf<Long?>(null) }
    // A test launch's list is opened once, the first time Lists shows, not every time Lists comes back.
    var listAskedFor by remember { mutableStateOf(openList) }
    val colors = WaypointTheme.colors
    val editor by notes.editor.collectAsState()
    val listsState by lists.state.collectAsState()
    val notesState by notes.state.collectAsState()
    // The add and edit form, over whichever page opened it, with the bar stepping aside as for an open note.
    val editing by todo.edit.collectAsState()
    // Save my spot is over the page in the same way.
    val savingSpot = spots?.state?.collectAsState()?.value?.open == true
    val bedtimeState by (bedtime?.state ?: remember { MutableStateFlow(BedtimeUi()) }).collectAsState()

    val reduceMotion = LocalReduceMotion.current
    val keyboardUp = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val detailOpen = (page == Page.Lists && openListId != null) || (page == Page.Notes && editor != null) || editing != null || savingSpot
    val barShown = !detailOpen && !keyboardUp
    val focus = LocalFocusManager.current

    // Where Find was opened from, for its ←: its keyboard is up as it opens, so the bar isn't there to leave by.
    var findFrom by remember { mutableStateOf(Page.Home) }
    val go: (Page) -> Unit = {
      moreOpen = false
      if (it == Page.Find && page != Page.Find) findFrom = page
      page = it
    }

    // The pages swiped: the bar's underline follows the swipe, and where it settles becomes the page showing. A page
    // picked on the bar while a swipe is under way wins. The rules are PageSwipe's, the same as Android's.
    val pager = rememberPagerState(initialPage = TabPages.indexOf(startPage).coerceAtLeast(0)) { TabPages.size }
    val overlays = remember { OverlayCount() }
    val dragged by pager.interactionSource.collectIsDraggedAsState()
    var swiping by remember { mutableStateOf(false) }
    var pickedMidSwipe by remember { mutableStateOf(false) }
    fun swipeUnderWay() = PageSwipe.underWay(dragged, swiping, pager.isScrollInProgress)
    val reduce by rememberUpdatedState(reduceMotion)
    suspend fun slideTo(index: Int) {
      if (reduce) pager.scrollToPage(index)
      else pager.animateScrollToPage(index, animationSpec = tween(BarGlide.GLIDE_MS, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)))
    }
    LaunchedEffect(pager) {
      snapshotFlow { dragged to PageSwipe.atRest(dragged, pager.isScrollInProgress, pager.currentPageOffsetFraction) }
        .collect { (held, atRest) ->
          val showing = TabPages.indexOf(page)
          if (held) {
            swiping = showing >= 0
          } else if (atRest && swiping) {
            val picked = pickedMidSwipe
            swiping = false
            pickedMidSwipe = false
            when (PageSwipe.whenSettled(pager.currentPage, showing, picked)) {
              AfterSwipe.Stay -> {}
              // Only the page: More, opened while the swipe was settling, stays open over it.
              AfterSwipe.ShowSettled -> page = TabPages[pager.currentPage]
              // Its own coroutine: a new swipe that interrupts the slide mustn't stop this watching.
              AfterSwipe.SlideToPick -> launch { slideTo(showing) }
            }
          }
        }
    }
    // A page picked another way (the bar, a link): the pager slides there, or is simply there coming from More's pages.
    val lastPage = remember { LastPage(page) }
    LaunchedEffect(page) {
      val from = lastPage.page
      lastPage.page = page
      val index = TabPages.indexOf(page)
      if (index < 0) {
        // One of More's pages covers the pager, and any swipe still settling is over.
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
      if (PageSwipe.isOn(index, pager.currentPage, pager.currentPageOffsetFraction)) return@LaunchedEffect
      if (from !in TabPages) pager.scrollToPage(index) else slideTo(index)
    }
    if (pageRequests != null) LaunchedEffect(pageRequests) { pageRequests.collect { go(it) } }
    val links =
      remember(notes) {
        HomeLinks(
          toDo = { go(Page.Todo) },
          lists = {
            openListId = null
            go(Page.Lists)
          },
          openList = { id ->
            openListId = id
            go(Page.Lists)
          },
          notes = { go(Page.Notes) },
          openNote = { id ->
            notes.openNote(id)
            go(Page.Notes)
          },
          budget = { go(Page.Budget) },
        )
      }
    val waitingState by waiting.state.collectAsState()
    val budgetState by budget.state.collectAsState()
    val money = remember(budgetState) { MoneyGlance.of(budgetState) }
    val openFound: (FoundThing) -> Unit = { thing ->
      when (val target = thing.target) {
        is FoundTarget.TodoItem -> todo.openEdit(target.itemId)
        // A calendar event has nothing to edit, so it opens Week on its day.
        is FoundTarget.Event -> {
          week.weekOf(target.day)
          go(Page.Week)
        }
        is FoundTarget.ListEntry -> links.openList(target.listId)
        is FoundTarget.Note -> links.openNote(target.noteId)
        is FoundTarget.HistoryEntry -> {
          history.showFound(target.title)
          go(Page.History)
        }
        is FoundTarget.Purchase -> {
          budget.showPurchase(target.id)
          go(Page.Budget)
        }
      }
    }
    val counts =
      buildMap {
        if (waitingState.loaded && waitingState.waits.isNotEmpty()) put(Page.WaitingOn, waitingState.waits.size.toString())
        listsState.lists?.sumOf { it.openCount }?.takeIf { it > 0 }?.let { put(Page.Lists, "$it left") }
        if (notesState.loaded && notesState.rows.isNotEmpty()) put(Page.Notes, notesState.rows.size.toString())
        bedtimeState.schoolNight?.let { put(Page.Bedtime, TodoWords.time(it.plan.bedtime.time)) }
      }

    Column(
      Modifier.fillMaxSize()
        .background(colors.background)
        // A tap beside a box puts the keyboard away. Only taps nothing else took come here: a box, a button or a row
        // keeps its own, and a sheet's or dialog's panel does this itself (blockTaps).
        .pointerInput(focus) { detectTapGestures { focus.clearFocus() } }
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
      Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
        val pageContent: @Composable (Page) -> Unit = { shown ->
          // To do, Home and Settings have the notifications question under their top bar until it's answered. After that
          // Home and Settings say so for as long as they're off, as on Android.
          val topBar: PageBar = { title, trailing ->
            PageTopBar(title, trailing)
            if (permission != null && (shown == Page.Todo || shown == Page.Home || shown == Page.Settings)) NotificationsAsk(permission)
            if (permission != null && (shown == Page.Home || shown == Page.Settings)) NotificationsOffNote(permission)
          }
          PageContent(
            shown,
            todo,
            lists,
            notes,
            waiting,
            history,
            find,
            week,
            budget,
            money,
            statementPicker,
            prefs,
            topBar,
            links,
            openFound,
            openListId = openListId,
            onOpenList = { id ->
              openListId = id
              listAskedFor = null
            },
            listAskedFor = listAskedFor,
            settings = settings,
            openPage = go,
            bedtime = bedtime,
            onBedtime = { go(Page.Bedtime) },
            corrections = corrections,
            commitments = commitments,
            findFrom = findFrom,
            spots = spots,
            sessions = sessions,
            suggestion = suggestion,
          )
        }
        // Home, To do, Week and Budget are one pager, swiped between; a page from More fades up over it, sliding a
        // little in from the right, and going back to the pager fades it away.
        CompositionLocalProvider(LocalOverlayCount provides overlays) {
          val slide = pageSlidePx()
          AnimatedContent(targetState = page.takeIf { it !in TabPages }, modifier = Modifier.fillMaxSize().then(if (editing != null || savingSpot || moreOpen) Modifier.clearAndSetSemantics {} else Modifier), transitionSpec = { arrive(slide) }, label = "page") { shown ->
            if (shown == null) {
              TabPager(pager, swipeable = PageSwipe.allowed(free = !moreOpen && barShown && overlays.open == 0, swiping), content = pageContent)
            } else {
              pageContent(shown)
            }
          }
        }

        OpenedOver(editing) { EditScreen(it) }
        OpenedOver(spots?.takeIf { savingSpot }) { SaveSpotScreen(it) }
        MoreOverlay(moreOpen, onClose = { moreOpen = false }) { MoreSheet(current = page, counts = counts, onPick = go) }
      }

      BarSlot(barShown) {
        BottomBar(
          active = if (moreOpen) Tab.More else page.tab,
          current = page.tab,
          // The underline follows a swipe, until a pick on the bar takes over.
          swipe = if (swiping && !pickedMidSwipe) ({ BarGlide.pagerPosition(pager.currentPage, pager.currentPageOffsetFraction, TabPages.size) }) else null,
          onPick = { tab ->
            val target = tab.page
            if (target == null) {
              moreOpen = !moreOpen
            } else {
              if (swipeUnderWay()) pickedMidSwipe = true
              go(target)
            }
          },
          // A payment from the payment app that still asks what it was.
          budgetAlert = money.needsAnswer,
        )
      }
      // Done over the keyboard, for every page, form and sheet: the only key a number pad gets.
      BarSlot(KeyboardWay.stripShown(keyboardUp)) { KeyboardStrip(onDone = { focus.clearFocus() }) }
      // The home indicator's room, or the keyboard's while it's up.
      Spacer(Modifier.fillMaxWidth().windowInsetsBottomHeight(WindowInsets.safeDrawing))
    }
  }
}

/** Home, To do, Week and Budget: the pages on the bar, in its order, swiped between. */
private val TabPages = listOf(Page.Home, Page.Todo, Page.Week, Page.Budget)

/** The page shown last, to tell a move between the bar's pages (which slides) from one in from More's (which doesn't). */
private class LastPage(var page: Page)

/**
 * The bar's four pages side by side. A sideways scroll inside a page (Budget's tab chips, Week's filters) keeps to the
 * page and never turns it, and Week's own sideways swipe to the next week is the page's; [swipeable] is off while More,
 * a sheet or dialog, or the keyboard is up, or an open list or note has the screen, once any swipe under way is done.
 */
@Composable
private fun TabPager(pager: PagerState, swipeable: Boolean, content: @Composable (Page) -> Unit) {
  HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = swipeable, key = { TabPages[it].name }) { index ->
    // Only the page showing is read out; a neighbour composed ahead of a swipe stays silent.
    val shown = index == pager.currentPage
    Box(Modifier.fillMaxSize().then(if (shown) Modifier else Modifier.clearAndSetSemantics {}).nestedScroll(KeepSidewaysInPage)) { content(TabPages[index]) }
  }
}

/** Takes what's left of a sideways scroll or fling inside a page, so it never reaches the pager. */
private val KeepSidewaysInPage =
  object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = Offset(available.x, 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = Velocity(available.x, 0f)
  }

/**
 * More's sheet at the bottom of the page area, sliding up over a scrim that fades in; a tap on the scrim closes it. On
 * its way out it takes no taps, so a second one can't open another page as the lines slide by.
 */
@Composable
private fun MoreOverlay(open: Boolean, onClose: () -> Unit, sheet: @Composable () -> Unit) {
  GoesBack(enabled = open, onBack = onClose)
  Box(Modifier.fillMaxSize()) {
    AnimatedVisibility(open, Modifier.fillMaxSize().ignoringTaps(!open), enter = fadeIn(Motion.calm(Motion.MEDIUM)), exit = fadeOut(Motion.calm(Motion.MEDIUM))) {
      Box(
        Modifier.fillMaxSize()
          .background(WaypointTheme.colors.scrim)
          .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose)
          .semantics { contentDescription = "Close More" },
      )
    }
    AnimatedVisibility(
      open,
      Modifier.align(Alignment.BottomCenter).ignoringTaps(!open),
      enter = slideInVertically(Motion.calm(Motion.LONG)) { it } + fadeIn(Motion.calm(Motion.MEDIUM)),
      exit = slideOutVertically(Motion.calm(Motion.MEDIUM)) { it } + fadeOut(Motion.calm(Motion.SHORT)),
    ) {
      sheet()
    }
  }
}

/**
 * The bottom bar, folding away (and back) when an open list or note, or the keyboard, needs the room; and the
 * keyboard's Done strip, folding in over the keyboard.
 */
@Composable
private fun BarSlot(shown: Boolean, bar: @Composable () -> Unit) {
  AnimatedVisibility(
    shown,
    enter = expandVertically(Motion.calm(Motion.MEDIUM), expandFrom = Alignment.Top) + fadeIn(Motion.calm(Motion.MEDIUM)),
    exit = shrinkVertically(Motion.calm(Motion.MEDIUM), shrinkTowards = Alignment.Top) + fadeOut(Motion.calm(Motion.SHORT)),
  ) {
    bar()
  }
}

/**
 * The screen for each page. Home, To do, Week, Budget, Waiting on, Bedtime, Lists, Notes, History, Find and Settings
 * are all real ones; a page still to come would be routed to its own stand-in in pages/ComingPages.kt, so
 * bringing one over only changes its line here and sets it `live` in nav/Pages.kt.
 */
@Composable
private fun PageContent(
  page: Page,
  todo: TodoModel,
  lists: ListsModel,
  notes: NotesModel,
  waiting: WaitingModel,
  history: HistoryModel,
  find: FindModel,
  week: WeekModel,
  budget: BudgetModel,
  money: MoneyGlance,
  statementPicker: StatementPicker?,
  prefs: KeyValues,
  topBar: PageBar,
  links: HomeLinks,
  openFound: (FoundThing) -> Unit,
  openListId: Long?,
  onOpenList: (Long?) -> Unit,
  listAskedFor: String?,
  settings: SettingsDeps,
  openPage: (Page) -> Unit,
  bedtime: BedtimeModel?,
  onBedtime: () -> Unit,
  corrections: SeriesCorrections?,
  commitments: ((LocalDate) -> Flow<Commitments>)?,
  findFrom: Page,
  spots: SpotModel?,
  sessions: SessionModel?,
  suggestion: SuggestionModel?,
) {
  // What was saved shows on the bar of the page the form was opened from.
  val saveSpot: (((String) -> Unit) -> (() -> Unit)?) = { say -> spots?.let { model -> { model.open(say) } } }
  when (page) {
    Page.Home ->
      HomeScreen(
        todo,
        lists,
        notes,
        topBar,
        links,
        tonight = bedtime?.let { model -> { TonightSection(model, onBedtime, saveSpot(model::say)) } },
        money = money,
        waiting = waiting,
        commitments = commitments,
        session = sessions?.let { model -> { SessionCard(model) } },
      )
    Page.Todo -> TodoScreen(todo, topBar, waiting, onSaveSpot = saveSpot { todo.say(it) }, onFilter = week::pickFilter, sessions = sessions, suggestion = suggestion)
    Page.Week -> WeekScreen(week, todo, prefs, topBar, onOpenTodo = links.toDo, corrections = corrections)
    Page.Budget -> BudgetScreen(budget, topBar, statementPicker)
    Page.WaitingOn -> WaitingOnScreen(waiting, todo, topBar)
    Page.Bedtime -> if (bedtime != null) BedtimeScreen(bedtime, topBar, saveSpot(bedtime::say)) else BedtimePage(topBar)
    Page.Lists -> ListsScreen(lists, topBar, openId = openListId, onOpen = onOpenList, openFirst = listAskedFor)
    Page.Notes -> NotesScreen(notes, topBar, spots = spots?.let { it::observeRows })
    Page.History -> HistoryScreen(history, topBar)
    Page.Find -> FindScreen(find, topBar, openFound, todo = todo, backTo = findFrom.label, onBack = { openPage(findFrom) })
    Page.Settings -> SettingsScreen(settings, topBar, openPage)
  }
}
