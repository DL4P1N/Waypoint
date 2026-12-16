package io.github.dl4p1n.waypoint.composeapp

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.Composable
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
import io.github.dl4p1n.waypoint.composeapp.todo.TodoScreen
import io.github.dl4p1n.waypoint.composeapp.week.WeekScreen
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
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
import io.github.dl4p1n.waypoint.week.WeekModel

/**
 * The iPhone app, in the approved B layout: the page showing, the bottom bar (Home, To do, Week, Budget, More) under
 * it, and More's sheet over the page, above the bar. Pages crossfade; the bar's lit button rises with its line
 * under it; the sheet slides up over a fading scrim. An open list or note fills the screen with its own ← and the
 * bar steps aside for it, and for the keyboard. The home indicator's room stays under the bar (or under the page when
 * the bar is away), and the keyboard's room under whatever is at the bottom.
 *
 * [startPage] picks the page, [startWithMore] opens More's sheet, and [openList] opens that list on Lists (a test
 * launch's screenshots; see Launch.kt). [waiting], [history] and [find] are the Waiting on, History and Find pages'
 * models; a thing Find found opens on its own page (To do, the list, the note, or History searched for it). [week] is
 * Week's model and [prefs] where small choices are kept (Week's filter). [bedtime] is the Bedtime page's model, which
 * also feeds Home's Tonight and More's Bedtime line; [permission] puts the notifications question at the top of To
 * do; [pageRequests] opens a page from outside, such as a tapped notification. [settings] is what
 * the Settings page reads and changes: sync, work hours and the summaries. [budget] is Budget's model:
 * the bar's Budget button gets its red dot while a payment app payment needs an answer, Home glances at it, and a
 * purchase Find found opens on Budget's Purchases. [statementPicker] is the phone's file picker for Budget's bank file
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
    val bedtimeState by (bedtime?.state ?: remember { MutableStateFlow(BedtimeUi()) }).collectAsState()

    val keyboardUp = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val detailOpen = (page == Page.Lists && openListId != null) || (page == Page.Notes && editor != null)
    val barShown = !detailOpen && !keyboardUp

    val go: (Page) -> Unit = {
      moreOpen = false
      page = it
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
        is FoundTarget.TodoItem -> go(Page.Todo)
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
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
      Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
        Crossfade(targetState = page, modifier = Modifier.fillMaxSize(), animationSpec = Motion.calm(Motion.MEDIUM), label = "page") { shown ->
          // To do has the notifications question under its top bar until it's answered, as on Android.
          val topBar: PageBar = { title, trailing ->
            PageTopBar(title, trailing)
            if (shown == Page.Todo && permission != null) NotificationsAsk(permission)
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
          )
        }

        MoreOverlay(moreOpen, onClose = { moreOpen = false }) { MoreSheet(current = page, counts = counts, onPick = go) }
      }

      BarSlot(barShown) {
        BottomBar(
          active = if (moreOpen) Tab.More else page.tab,
          onPick = { tab ->
            val target = tab.page
            if (target == null) moreOpen = !moreOpen else go(target)
          },
          // A payment from the payment app that still asks what it was.
          budgetAlert = money.needsAnswer,
        )
      }
      // The home indicator's room, or the keyboard's while it's up.
      Spacer(Modifier.fillMaxWidth().windowInsetsBottomHeight(WindowInsets.safeDrawing))
    }
  }
}

/** More's sheet at the bottom of the page area, sliding up over a scrim that fades in; a tap on the scrim closes it. */
@Composable
private fun MoreOverlay(open: Boolean, onClose: () -> Unit, sheet: @Composable () -> Unit) {
  Box(Modifier.fillMaxSize()) {
    AnimatedVisibility(open, Modifier.fillMaxSize(), enter = fadeIn(Motion.calm(Motion.MEDIUM)), exit = fadeOut(Motion.calm(Motion.MEDIUM))) {
      Box(
        Modifier.fillMaxSize()
          .background(WaypointTheme.colors.scrim)
          .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose)
          .semantics { contentDescription = "Close More" },
      )
    }
    AnimatedVisibility(
      open,
      Modifier.align(Alignment.BottomCenter),
      enter = slideInVertically(Motion.calm(Motion.LONG)) { it } + fadeIn(Motion.calm(Motion.MEDIUM)),
      exit = slideOutVertically(Motion.calm(Motion.MEDIUM)) { it } + fadeOut(Motion.calm(Motion.SHORT)),
    ) {
      sheet()
    }
  }
}

/** The bottom bar, folding away (and back) when an open list or note, or the keyboard, needs the room. */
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
) {
  when (page) {
    Page.Home ->
      HomeScreen(
        todo,
        lists,
        notes,
        topBar,
        links,
        tonight = bedtime?.let { model -> { TonightSection(model, onBedtime) } },
        money = money,
        waiting = waiting,
        commitments = commitments,
      )
    Page.Todo -> TodoScreen(todo, topBar, waiting)
    Page.Week -> WeekScreen(week, todo, prefs, topBar, onOpenTodo = links.toDo, corrections = corrections)
    Page.Budget -> BudgetScreen(budget, topBar, statementPicker)
    Page.WaitingOn -> WaitingOnScreen(waiting, todo, topBar)
    Page.Bedtime -> if (bedtime != null) BedtimeScreen(bedtime, topBar) else BedtimePage(topBar)
    Page.Lists -> ListsScreen(lists, topBar, openId = openListId, onOpen = onOpenList, openFirst = listAskedFor)
    Page.Notes -> NotesScreen(notes, topBar)
    Page.History -> HistoryScreen(history, topBar)
    Page.Find -> FindScreen(find, topBar, openFound)
    Page.Settings -> SettingsScreen(settings, topBar, openPage)
  }
}
