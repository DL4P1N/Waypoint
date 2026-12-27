package io.github.dl4p1n.waypoint.composeapp.home

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyListScope
import io.github.dl4p1n.waypoint.budget.BudgetText
import io.github.dl4p1n.waypoint.composeapp.budget.MoneyGlance
import io.github.dl4p1n.waypoint.composeapp.localNow
import io.github.dl4p1n.waypoint.composeapp.ui.Figure
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.todo.TodoUndoBar
import io.github.dl4p1n.waypoint.composeapp.waiting.WaitingModel
import io.github.dl4p1n.waypoint.composeapp.todo.markColor
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.BarNote
import io.github.dl4p1n.waypoint.composeapp.ui.DoneBox
import io.github.dl4p1n.waypoint.composeapp.ui.EmptyLine
import io.github.dl4p1n.waypoint.composeapp.ui.Figures
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.PanelRow
import io.github.dl4p1n.waypoint.composeapp.ui.RowEnd
import io.github.dl4p1n.waypoint.composeapp.ui.SubLine
import io.github.dl4p1n.waypoint.composeapp.ui.TitleAndDetail
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.calmItem
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.home.HomeGlance
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.lists.ListsModel
import io.github.dl4p1n.waypoint.notes.NoteRows
import io.github.dl4p1n.waypoint.notes.NotesModel
import io.github.dl4p1n.waypoint.notes.Place
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoRows
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toInstant

/** Where Home's headings and rows go. The app's shell switches page (and opens the list or note) for each. */
class HomeLinks(
  val toDo: () -> Unit,
  val lists: () -> Unit,
  val openList: (Long) -> Unit,
  val notes: () -> Unit,
  val openNote: (Long) -> Unit,
  val budget: () -> Unit = {},
)

/** How many lists Home shows when Shopping has nothing on it. */
private const val LIST_ROWS = 3

/**
 * Home, the page the app opens on: everything at a glance, from what the iPhone really has. The top bar ("Home" and
 * today's date), a greeting for the time of day, what's left today and what's overdue, the figures strip (left
 * today, the next thing: the calendar's next commitment or the next timed item today, whichever is sooner, and what's
 * left this week when a category is weekly), Up next (overdue, today and the next 7 days, at most 3, leaving out waits
 * not due back yet, as on Android's Home; marked as on To do, with their done box), Money ([money]: safe to spend today and the payments to sort out,
 * each opening Budget), Tonight ([tonight]: bedtime on a night before a morning class or shift), then Shopping (or the
 * lists with something left) and the latest
 * note, each only when there's something to show. Every heading's link and every row opens its page. Checking an
 * item off here puts up To do's Undo bar at the bottom.
 *
 * The day is the phone clock's, read each half minute, so Up next and the counts move on at midnight on their own.
 * [waiting] gives the waits Up next leaves out, and [commitments] the calendar and regular schedule from a day on.
 */
@Composable
fun HomeScreen(
  todo: TodoModel,
  lists: ListsModel,
  notes: NotesModel,
  topBar: PageBar,
  links: HomeLinks,
  tonight: (@Composable () -> Unit)? = null,
  money: MoneyGlance = MoneyGlance(),
  waiting: WaitingModel? = null,
  commitments: ((LocalDate) -> Flow<Commitments>)? = null,
  session: (@Composable () -> Unit)? = null,
) {
  val state by todo.state.collectAsState()
  val listsState by lists.state.collectAsState()
  val notesState by notes.state.collectAsState()
  val colors = WaypointTheme.colors
  val now by produceState(localNow()) {
    while (true) {
      delay(30_000)
      value = localNow()
    }
  }
  val waits = waiting?.state?.collectAsState()?.value?.byItem.orEmpty()
  val today = now.date
  val zone = remember { TimeZone.currentSystemDefault() }
  val calendarFlow = remember(commitments, today) { commitments?.invoke(today) ?: flowOf(null) }
  val calendar by calendarFlow.collectAsState(null)
  val items = remember(state) { state.groups.flatMap { it.rows } }
  val upNext = remember(items, today, waits) { HomeGlance.upNext(items, today, waits) }
  val latest = remember(notesState) { NoteRows.rows(notesState, Place.All, null).firstOrNull() }
  val latestData = remember(notesState, latest) { latest?.let { row -> notesState.rows.firstOrNull { it.id == row.id } } }

  Column(Modifier.fillMaxSize().background(colors.background)) {
    topBar("Home") { if (state.topDate.isNotEmpty()) BarNote(state.topDate) }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
      item(key = "greeting") { PageTitle(greeting(now.hour)) }
      if (state.loaded) {
        item(key = "sub") { SubLine(HomeGlance.subLine(HomeGlance.leftToday(items, today), HomeGlance.overdue(items, today), money.payments.size), calmItem()) }
        val cells = figures(items, now, calendar, zone) + listOfNotNull(money.leftThisWeek?.let { Figure(MoneyGlance.dollars(it), MoneyGlance.LEFT_THIS_WEEK) })
        item(key = "figures") { Figures(cells, calmItem().padding(top = 14.dp)) }
      }

      // The Start session going or paused, before everything else to do.
      if (session != null) item(key = "session") { session() }

      item(key = "up-next") { Box(calmItem()) { GroupHeading("Up next") { HeadingLink("To do", links.toDo) } } }
      if (state.loaded && upNext.isEmpty()) {
        item(key = "up-next-empty") { EmptyLine("Nothing coming up. Add something on To do.", calmItem()) }
      }
      itemsIndexed(upNext, key = { _, item -> "item-${item.id}" }) { at, item ->
        UpNextRow(item, state.events[item.id], today, last = at == upNext.lastIndex, onToggle = { todo.toggleDone(item) }, onOpen = links.toDo, modifier = calmItem())
      }

      moneyRows(money, links.budget)
      // Tonight, as Android's Home has it after Up next and Money: shown only on a night with a morning to get up for.
      if (tonight != null) item(key = "tonight") { Box(calmItem()) { tonight() } }

      val shopping = listsState.shopping?.takeIf { it.openCount > 0 }
      val ownLeft = listsState.own.filter { it.openCount > 0 }.take(LIST_ROWS)
      if (shopping != null) {
        item(key = "shopping") { Box(calmItem()) { GroupHeading("Shopping") { HeadingLink("Lists", links.lists) } } }
        item(key = "list-${shopping.id}") { ListLine(shopping, last = true, onOpen = { links.openList(shopping.id) }, modifier = calmItem()) }
      } else if (ownLeft.isNotEmpty()) {
        item(key = "lists") { Box(calmItem()) { GroupHeading("Lists") { HeadingLink("All", links.lists) } } }
        itemsIndexed(ownLeft, key = { _, list -> "list-${list.id}" }) { at, list ->
          ListLine(list, last = at == ownLeft.lastIndex, onOpen = { links.openList(list.id) }, modifier = calmItem())
        }
      }

      if (latest != null) {
        val date = latestData?.let { data -> runCatching { StoredForms.readMoment(data.createdAt) }.getOrNull() }?.let(NoteRows::day).orEmpty()
        val detail = if (date.isEmpty()) latest.line else latest.line.removePrefix(date).removePrefix("  ·  ")
        item(key = "note") { Box(calmItem()) { GroupHeading("Latest note") { HeadingLink("Notes", links.notes) } } }
        item(key = "note-row") {
          PanelRow(last = true, modifier = calmItem(), onClick = { links.openNote(latest.id) }, onClickLabel = "Open") {
            TitleAndDetail(latest.title, detail, maxLines = 1)
            RowEnd(date, opens = true)
          }
        }
      }
    }
    Appearing(state.bar) { bar -> TodoUndoBar(bar, todo) }
  }
}

/** "Good morning" from 4 AM until noon, "Good afternoon" until 5, then "Good evening"; small hours count as evening. */
private fun greeting(hour: Int): String =
  when (hour) {
    in 4..11 -> "Good morning"
    in 12..16 -> "Good afternoon"
    else -> "Good evening"
  }

/**
 * The figures strip: how many open items are due today, and what's next (the calendar's next commitment or the next
 * timed item today, whichever is sooner; a dash when there's neither).
 */
private fun figures(items: List<ItemEntity>, now: LocalDateTime, calendar: Commitments?, zone: TimeZone): List<Figure> {
  val left = Figure(HomeGlance.leftToday(items, now.date).toString(), HomeGlance.LEFT_TODAY)
  val next = HomeGlance.next(calendar?.next(now.toInstant(zone)), items, now, zone) ?: return listOf(left, Figure("–", "nothing else at a time today"))
  val (clock, half) = next.time.split(' ').let { it[0] to it.getOrNull(1) }
  return listOf(left, Figure(clock, next.label, unit = half))
}

/**
 * Money, as the Android app's Home has it: safe to spend today while there's some, and the payments to sort out, each
 * opening Budget. Nothing when there's neither.
 */
private fun LazyListScope.moneyRows(money: MoneyGlance, onOpen: () -> Unit) {
  if (money.safeToSpend == null && money.payments.isEmpty()) return
  item(key = "money") { Box(calmItem()) { GroupHeading(MoneyGlance.MONEY) { HeadingLink("Budget", onOpen) } } }
  money.safeToSpend?.let { cents ->
    item(key = "safe") {
      PanelRow(last = money.payments.isEmpty(), modifier = calmItem(), onClick = onOpen, onClickLabel = "Open Budget") {
        TitleAndDetail(MoneyGlance.SAFE_TO_SPEND, money.safeReason)
        RowEnd(BudgetText.money(cents), color = WaypointTheme.colors.text)
      }
    }
  }
  if (money.payments.isNotEmpty()) {
    item(key = "payments") {
      PanelRow(last = true, modifier = calmItem(), mark = WaypointTheme.colors.urgent, onClick = onOpen, onClickLabel = "Open Budget") {
        TitleAndDetail(MoneyGlance.paymentsLine(money.payments.size), MoneyGlance.paymentsDetail(money.payments))
        RowEnd(null, opens = true)
      }
    }
  }
}

/** When, on an Up next row: an overdue row's day, today's time, "Tomorrow", a weekday this week, or the date. */
private fun whenText(item: ItemEntity, today: LocalDate?): String? {
  val due = item.dueOn ?: return null
  if (today == null) return null
  val days = today.daysUntil(due)
  return when {
    days < 0 -> TodoWords.day(due)
    days == 0 -> item.dueAt?.let(TodoWords::time)
    days == 1 -> "Tomorrow"
    days < 7 -> TodoWords.weekday(due).take(3)
    else -> TodoWords.day(due)
  }
}

/** A heading's link to its page ("To do ›"), quiet and underlined, a full 44 dp target. */
@Composable
private fun RowScope.HeadingLink(page: String, onClick: () -> Unit) {
  Box(
    Modifier.heightIn(min = 44.dp).focusOutline().clickable(onClickLabel = "Open $page", role = Role.Button, onClick = onClick).padding(start = 12.dp),
    contentAlignment = Alignment.CenterEnd,
  ) {
    Words("$page ›", WaypointTheme.type.labelMedium.copy(textDecoration = TextDecoration.Underline), color = WaypointTheme.colors.secondaryText, maxLines = 1)
  }
}

/** An Up next row, as To do draws it: the mark, the done box (a dose's is its Took it), the title and detail line, and when. A tap opens To do. */
@Composable
private fun UpNextRow(item: ItemEntity, event: CalendarTodoRow?, today: LocalDate?, last: Boolean, onToggle: () -> Unit, onOpen: () -> Unit, modifier: Modifier = Modifier) {
  val colors = WaypointTheme.colors
  val mark = markColor(item, today, colors)
  val detail = TodoRows.underTitle(item, event, withCourse = true)
  PanelRow(last = last, modifier = modifier.animateContentSize(Motion.calm(Motion.MEDIUM)), mark = mark, onClick = onOpen, onClickLabel = "Open To do", padding = PaddingValues(start = 4.dp, end = 14.dp)) {
    Box(
      Modifier.size(44.dp)
        .focusOutline()
        .toggleable(value = item.done, role = Role.Checkbox, onValueChange = { onToggle() })
        .semantics {
          // The whole row, and what its bar means ("Overdue", "Due today"), since the bar is only seen.
          contentDescription = TodoRows.spokenName(item.title, detail, whenText(item, today), today?.let { TodoRows.mark(item, it) })
          stateDescription = if (item.done) "Done" else "Not done"
        },
      contentAlignment = Alignment.Center,
    ) {
      DoneBox(done = item.done)
    }
    TitleAndDetail(
      item.title,
      detail,
      Modifier.padding(start = 8.dp, top = 10.dp, bottom = 10.dp),
      titleStyle = WaypointTheme.type.bodyLarge.copy(fontWeight = if (mark != null) FontWeight.SemiBold else FontWeight.Normal),
    )
    RowEnd(whenText(item, today))
  }
}

/** A list on Home: its name over the first few things left on it, how many are left, and ›. */
@Composable
private fun ListLine(list: ListOverview, last: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
  val preview = list.entries.filter { !it.done }.take(3).joinToString(", ") { it.text }
  PanelRow(last = last, modifier = modifier, onClick = onOpen, onClickLabel = "Open") {
    TitleAndDetail(list.name, preview, maxLines = 1)
    RowEnd("${list.openCount} left", opens = true)
  }
}
