package io.github.dl4p1n.waypoint.ui.home

import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.calmItem
import io.github.dl4p1n.waypoint.ui.common.settleIn
import io.github.dl4p1n.waypoint.ui.common.rememberArrivals
import io.github.dl4p1n.waypoint.ui.common.Arrivals
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.dl4p1n.waypoint.Route
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemGroups
import io.github.dl4p1n.waypoint.core.ItemMark
import io.github.dl4p1n.waypoint.core.ItemMarks
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.core.TodoPageWords
import io.github.dl4p1n.waypoint.ui.setup.HomeNotices
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.budget.BudgetText
import io.github.dl4p1n.waypoint.core.home.HomeSummary
import io.github.dl4p1n.waypoint.core.notes.NoteListing
import io.github.dl4p1n.waypoint.ui.common.AppNav
import io.github.dl4p1n.waypoint.ui.common.DoneBox
import io.github.dl4p1n.waypoint.ui.common.Figure
import io.github.dl4p1n.waypoint.ui.common.Figures
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.Motion
import io.github.dl4p1n.waypoint.ui.common.PageHeader
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.common.RowBar
import io.github.dl4p1n.waypoint.ui.common.RowWords
import io.github.dl4p1n.waypoint.ui.common.TopBarRow
import io.github.dl4p1n.waypoint.ui.common.UndoBar
import io.github.dl4p1n.waypoint.ui.common.focusRing
import io.github.dl4p1n.waypoint.ui.common.panelRow
import io.github.dl4p1n.waypoint.ui.evening.TonightCard
import io.github.dl4p1n.waypoint.ui.lists.OpenList
import io.github.dl4p1n.waypoint.ui.notes.NoteEditor
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.todo.UiMessage
import io.github.dl4p1n.waypoint.ui.todo.showWaitingOn
import io.github.dl4p1n.waypoint.ui.week.rememberNextCommitmentFigure
import java.time.LocalDateTime
import kotlinx.datetime.toJavaLocalTime
import kotlinx.datetime.toKotlinLocalDate

object HomeTags {
  const val LIST = "home-list"
  const val DATE = "home-date"
  const val SUB = "home-sub"
  const val LEFT_TODAY = "home-left-today"
  const val NEXT = "home-next"
  const val UP_NEXT_EMPTY = "home-up-next-empty"
  const val SAFE_TO_SPEND = "home-safe-to-spend"
  const val PAYMENTS = "home-payments"
  const val TONIGHT = "home-tonight"
  const val SHOPPING = "home-shopping"
  const val WAITING = "home-waiting"
  const val LATEST_NOTE = "home-latest-note"

  fun link(section: String) = "home-link-$section"

  fun row(id: Long) = "home-row-$id"

  fun box(id: Long) = "home-done-$id"
}

/** Home as the shell shows it: the start page, a glance at each part of Waypoint. */
@Composable
fun HomeScreen() {
  val app = WaypointApp.of(LocalContext.current)
  val home = viewModel { HomeViewModel(app) }
  val nav = LocalAppNav.current
  val state by home.state.collectAsStateWithLifecycle()
  val next = rememberNextCommitmentFigure(app.schedule, now = { app.repository.now() })
  HomeContent(
    state,
    nav,
    nextFigure = next?.figure,
    nextAt = next?.at,
    onFinish = home::finish,
    onUndo = home::undo,
    onCloseBar = home::closeBar,
    tonight = { TonightCard(say = { home.say(it) }) },
    notices = { HomeNotices(say = { home.say(it) }) },
  )
}

/**
 * The page itself, as in the mockup: "Home" and the date, the greeting with what's true now, the figures strip, then
 * Up next, Money, Tonight, Shopping, Waiting on and the latest note, each only when there's something to show. Every
 * heading's link and every row opens its own page. [notices] is the line saying notifications are off, over it all while
 * they are. [nav] is null in a test that shows Home on its own.
 */
@Composable
fun HomeContent(
  state: HomeUi,
  nav: AppNav?,
  nextFigure: Figure? = null,
  nextAt: LocalDateTime? = null,
  onFinish: (Item) -> Unit = {},
  onUndo: (UiMessage) -> Unit = {},
  onCloseBar: () -> Unit = {},
  tonight: @Composable () -> Unit = {},
  notices: @Composable () -> Unit = {},
) {
  val colors = WaypointTheme.colors
  Column(Modifier.fillMaxSize().statusBarsPadding()) {
    TopBarRow(
      HomeSummary.TITLE,
      end = {
        if (state.loaded) Text(TodoPageWords.topDate(state.today), style = MaterialTheme.typography.bodySmall, color = colors.secondaryText, modifier = Modifier.testTag(HomeTags.DATE))
      },
    )
    val arrivals = rememberArrivals(state.upNext.map { it.id })
    LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag(HomeTags.LIST), contentPadding = PaddingValues(bottom = 24.dp)) {
      if (!state.loaded) return@LazyColumn
      item(key = "notices") { notices() }
      item(key = "greeting") {
        Column(calmItem()) {
          PageHeader(state.greeting, sub = state.subLine, titleModifier = Modifier.testTag(PageTags.TITLE))
          Figures(figures(state, nextFigure, nextAt), Modifier.padding(top = 14.dp))
        }
      }
      upNext(state, nav, onFinish, arrivals)
      money(state, nav)
      tonight(state, nav, tonight)
      shopping(state, nav)
      waiting(state, nav)
      latestNote(state, nav)
    }
    // The bar fades and lifts in, and keeps the last message while it folds away.
    AppearWith(state.bar) { message ->
      UndoBar(message = message.text, action = if (message.undo != null) "Undo" else null, onAction = { onUndo(message) }, onClose = onCloseBar)
    }
  }
}

/**
 * Left today, what's next (the calendar's next commitment or the next timed thing today, whichever is sooner) and
 * what's left this week. A commitment figure with no [nextAt] (a test) still wins.
 */
private fun figures(state: HomeUi, next: Figure?, nextAt: LocalDateTime?): List<Figure> =
  listOfNotNull(
    Figure(state.leftToday.toString(), HomeSummary.LEFT_TODAY, tag = HomeTags.LEFT_TODAY),
    next?.takeIf { nextAt == null || HomeSummary.commitmentIsSooner(nextAt, state.nextTimed) }?.copy(tag = HomeTags.NEXT)
      ?: state.nextTimed?.let { item ->
        val (number, unit) = HomeSummary.figureTime(item.dueTime!!)
        Figure(number, "next: ${item.title}", unit = unit, tag = HomeTags.NEXT)
      },
    state.money.leftThisWeek?.let { Figure(BudgetText.money(it).substringBefore('.'), HomeSummary.LEFT_THIS_WEEK) },
  )

/** A section's heading, with its link to the full page at the end: "Up next" ... "To do ›". */
@Composable
private fun HomeHeading(modifier: Modifier, title: String, link: String?, onLink: () -> Unit) {
  val colors = WaypointTheme.colors
  Row(modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End - 8.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = colors.secondaryText, modifier = Modifier.weight(1f).padding(top = 8.dp, bottom = 8.dp))
    if (link != null) {
      Text(
        "$link ›",
        style = MaterialTheme.typography.bodySmall,
        color = colors.secondaryText,
        textDecoration = TextDecoration.Underline,
        modifier =
          Modifier.heightIn(min = 40.dp)
            .focusRing()
            .clickable(role = Role.Button, onClick = onLink)
            .padding(horizontal = 8.dp, vertical = 11.dp)
            .testTag(HomeTags.link(title)),
      )
    }
  }
}

/** Rows fade in and out and slide into place as things are done, added or moved. */
private fun Modifier.calm(scope: LazyItemScope): Modifier = this.then(with(scope) { calmItem() })

private fun LazyListScope.upNext(state: HomeUi, nav: AppNav?, onFinish: (Item) -> Unit, arrivals: Arrivals<Long>) {
  item(key = "up-next") { HomeHeading(Modifier.calm(this), HomeSummary.UP_NEXT, "To do") { nav?.goTo(Route.Todo) } }
  if (state.upNext.isEmpty()) {
    item(key = "up-next-empty") {
      Text(
        HomeSummary.NOTHING_UP_NEXT,
        style = MaterialTheme.typography.bodyMedium,
        color = WaypointTheme.colors.secondaryText,
        modifier = Modifier.calm(this).fillMaxWidth().padding(horizontal = PageMargins.Start, vertical = 8.dp).testTag(HomeTags.UP_NEXT_EMPTY),
      )
    }
    return
  }
  state.upNext.forEachIndexed { index, item ->
    item(key = "up-${item.id}") { UpNextRow(item, state, first = index == 0, Modifier.calm(this).settleIn(arrivals.isNew(item.id)), onOpen = { nav?.goTo(Route.Todo) }, onFinish = onFinish) }
  }
}

/** An Up next row, as on To do: the red or white bar when it stands out, the box, the title and detail, its time. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UpNextRow(item: Item, state: HomeUi, first: Boolean, modifier: Modifier, onOpen: () -> Unit, onFinish: (Item) -> Unit) {
  val colors = WaypointTheme.colors
  val mark = ItemMarks.of(item, state.today)
  val marked = ItemMarks.standsOut(mark)
  val bar = when {
    !marked -> null
    mark == ItemMark.Soon -> colors.soon
    else -> colors.urgent
  }
  Row(modifier.fillMaxWidth().panelRow(first).height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
    RowBar(bar, Modifier.semantics { ItemMarks.describe(mark)?.takeIf { marked }?.let { contentDescription = it } })
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    Box(
      Modifier.size(48.dp)
        .focusRing()
        .toggleable(value = item.done, interactionSource = press, indication = ripple(bounded = false, radius = 22.dp, color = colors.text), role = Role.Checkbox, onValueChange = { onFinish(item) })
        .semantics {
          contentDescription = ItemGroups.spokenName(item, state.today)
          stateDescription = if (item.done) "Done" else "Not done"
        }
        .testTag(HomeTags.box(item.id)),
      contentAlignment = Alignment.Center,
    ) {
      DoneBox(done = item.done, pressed = pressed, size = 20.dp)
    }
    Row(Modifier.weight(1f).heightIn(min = 52.dp).clickable(onClick = onOpen).padding(end = 14.dp).testTag(HomeTags.row(item.id)), verticalAlignment = Alignment.CenterVertically) {
      RowWords(item.title, detail = HomeSummary.rowDetail(item).ifEmpty { null }, end = HomeSummary.rowWhen(item, state.today), marked = marked, modifier = Modifier.padding(start = 2.dp))
    }
  }
}

/** A plain panel row that opens something: the title, its detail, and the words at its end. */
@Composable
private fun GlanceRow(
  title: String,
  first: Boolean,
  modifier: Modifier = Modifier,
  detail: String? = null,
  end: String? = null,
  chevron: Boolean = false,
  strongEnd: Boolean = false,
  onClick: () -> Unit,
) {
  Row(
    modifier.fillMaxWidth().panelRow(first).heightIn(min = 52.dp).clickable(onClick = onClick).padding(start = 14.dp, end = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (strongEnd) {
      RowWords(title, detail = detail)
      Text(end.orEmpty(), style = MaterialTheme.typography.bodyLarge, color = WaypointTheme.colors.text, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
    } else {
      RowWords(title, detail = detail, end = end, chevron = chevron)
    }
  }
}

private fun LazyListScope.money(state: HomeUi, nav: AppNav?) {
  val money = state.money
  if (money.safeToSpend == null && money.payments.isEmpty()) return
  item(key = "money") { HomeHeading(Modifier.calm(this), HomeSummary.MONEY, "Budget") { nav?.goTo(Route.Budget) } }
  money.safeToSpend?.let { cents ->
    item(key = "safe") {
      GlanceRow(
        HomeSummary.SAFE_TO_SPEND,
        first = true,
        modifier = Modifier.calm(this).testTag(HomeTags.SAFE_TO_SPEND),
        detail = money.safeReason,
        end = BudgetText.money(cents),
        strongEnd = true,
      ) {
        nav?.goTo(Route.Budget)
      }
    }
  }
  if (money.payments.isNotEmpty()) {
    item(key = "payments") {
      GlanceRow(
        HomeSummary.paymentsLine(money.payments.size),
        first = money.safeToSpend == null,
        modifier = Modifier.calm(this).testTag(HomeTags.PAYMENTS),
        detail = HomeSummary.paymentsDetail(money.payments),
        chevron = true,
      ) {
        nav?.goTo(Route.Budget)
      }
    }
  }
}

private fun LazyListScope.tonight(state: HomeUi, nav: AppNav?, card: @Composable () -> Unit) {
  val plan = state.night?.plan?.takeIf { it.isSchoolNight } ?: return
  item(key = "tonight") {
    Column(Modifier.calm(this).testTag(HomeTags.TONIGHT)) {
      HomeHeading(Modifier, HomeSummary.TONIGHT, "Bedtime") { nav?.goTo(Route.Bedtime) }
      val (bed, bedUnit) = HomeSummary.figureTime(plan.bedtime.time.toJavaLocalTime())
      Figures(
        listOfNotNull(
          Figure(bed, HomeSummary.bedtimeLabel(plan), unit = bedUnit),
          state.night?.windDownAt?.let { at ->
            val (time, unit) = HomeSummary.figureTime(at.toLocalTime())
            Figure(time, "start winding down", unit = unit)
          },
        )
      )
      // During the wind-down, tonight's checklist is here too, with Save my spot, Not now and Skip tonight.
      card()
    }
  }
}

private fun LazyListScope.shopping(state: HomeUi, nav: AppNav?) {
  val shopping = state.shopping ?: return
  val line = HomeSummary.shoppingLine(shopping) ?: return
  item(key = "shopping") { HomeHeading(Modifier.calm(this), HomeSummary.SHOPPING, "Lists") { nav?.goTo(Route.Lists) } }
  item(key = "shopping-row") {
    GlanceRow(line, first = true, modifier = Modifier.calm(this).testTag(HomeTags.SHOPPING), end = HomeSummary.leftCount(shopping.openCount), chevron = true) {
      nav?.open(OpenList(Lists.SHOPPING_ID))
    }
  }
}

private fun LazyListScope.waiting(state: HomeUi, nav: AppNav?) {
  val waiting = state.waiting ?: return
  item(key = "waiting") { HomeHeading(Modifier.calm(this), HomeSummary.WAITING_ON, "All") { nav?.showWaitingOn() } }
  item(key = "waiting-row") {
    GlanceRow(
      waiting.title,
      first = true,
      modifier = Modifier.calm(this).testTag(HomeTags.WAITING),
      detail = WaitingOn.detail(waiting),
      end = HomeSummary.waitedFor(waiting, state.today),
    ) {
      nav?.showWaitingOn()
    }
  }
}

private fun LazyListScope.latestNote(state: HomeUi, nav: AppNav?) {
  val note = state.latestNote ?: return
  item(key = "note") { HomeHeading(Modifier.calm(this), HomeSummary.LATEST_NOTE, "Notes") { nav?.goTo(Route.Notes) } }
  item(key = "note-row") {
    val date = Formats.readMoment(note.createdAt)?.toLocalDate()?.let { BudgetText.short(it.toKotlinLocalDate()) }
    GlanceRow(
      note.title.ifBlank { NoteListing.UNTITLED },
      first = true,
      modifier = Modifier.calm(this).testTag(HomeTags.LATEST_NOTE),
      detail = NoteListing.preview(note.title, note.head).ifEmpty { null },
      end = date,
      chevron = true,
    ) {
      nav?.open(NoteEditor(note.id))
    }
  }
}
