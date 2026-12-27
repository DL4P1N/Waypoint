package io.github.dl4p1n.waypoint.ui.week

import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.CalmChange
import io.github.dl4p1n.waypoint.ui.common.PageSwap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import io.github.dl4p1n.waypoint.Edit
import io.github.dl4p1n.waypoint.Route
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemMark
import io.github.dl4p1n.waypoint.core.ItemMarks
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.week.FreeGap
import io.github.dl4p1n.waypoint.week.ChipPlacement
import io.github.dl4p1n.waypoint.week.MoreChip
import io.github.dl4p1n.waypoint.week.PlacedBlock
import io.github.dl4p1n.waypoint.week.StripEntry
import io.github.dl4p1n.waypoint.week.WeekBlockKind
import io.github.dl4p1n.waypoint.week.WeekLayout
import io.github.dl4p1n.waypoint.week.WeekSources
import io.github.dl4p1n.waypoint.week.WeekView
import io.github.dl4p1n.waypoint.week.TapArea
import io.github.dl4p1n.waypoint.week.WeekTouch
import io.github.dl4p1n.waypoint.data.FilterRepository
import io.github.dl4p1n.waypoint.data.TodoRepository
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.LocalAppNav
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.PageScaffold
import io.github.dl4p1n.waypoint.ui.common.UndoBar
import io.github.dl4p1n.waypoint.ui.common.WaypointMenu
import io.github.dl4p1n.waypoint.ui.common.WaypointMenuItem
import io.github.dl4p1n.waypoint.ui.settings.ScheduleEntryKey
import io.github.dl4p1n.waypoint.ui.theme.WaypointColors
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.ui.session.Sessions
import io.github.dl4p1n.waypoint.ui.todo.Choice
import io.github.dl4p1n.waypoint.ui.todo.ItemMenu
import io.github.dl4p1n.waypoint.ui.todo.MenuLine
import io.github.dl4p1n.waypoint.ui.todo.RemindBeforeLines
import io.github.dl4p1n.waypoint.ui.todo.TodoTags
import io.github.dl4p1n.waypoint.ui.todo.WhatIsThisLines
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.ui.todo.TodoViewModel
import io.github.dl4p1n.waypoint.ui.todo.ShowsMessagesFromElsewhere
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import io.github.dl4p1n.waypoint.data.toItem
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.serialization.Serializable

object WeekTags {
  const val LABEL = "week-label"
  const val PREVIOUS = "week-previous"
  const val THIS_WEEK = "week-this"
  const val NEXT = "week-next"
  const val GRID = "week-grid"
  const val UNDATED = "week-undated"

  fun day(date: LocalDate) = "week-day-$date"

  fun day(date: kotlinx.datetime.LocalDate) = "week-day-$date"

  /** A filter's choice: "week-filter-all", or "week-filter-" and its id. */
  fun filter(filter: TodoFilter?) = "week-filter-${filter?.id ?: "all"}"

  fun block(title: String) = "week-block-$title"

  /** Where a block is drawn, inside its touch area, which can be taller. */
  fun drawn(title: String) = "week-drawn-$title"

  fun strip(title: String) = "week-strip-$title"

  fun free(date: LocalDate) = "week-free-$date"

  fun free(date: kotlinx.datetime.LocalDate) = "week-free-$date"

  /** A day's "+N" chip for blocks that didn't fit side by side. */
  fun more(date: LocalDate) = "week-more-$date"

  fun more(date: kotlinx.datetime.LocalDate) = "week-more-$date"

  /** One of the entries in a "+N" chip's list. */
  fun moreEntry(title: String) = "week-more-entry-$title"
}

private val HOUR_HEIGHT = 48.dp
private val TIME_COLUMN = 40.dp

// A free label's line of small text with its padding, 16dp, as time in the grid, rounded up.
private const val FREE_LABEL_MINUTES = 20

/** The narrowest a block gets beside another: narrower and its title can't be read, so the rest go in a "+N" chip. */
private val MIN_BLOCK_WIDTH = 48.dp
private val CHIP_WIDTH = 22.dp
private val CHIP_HEIGHT = 18.dp

/** A block this tall holds the "+N" chip in a strip along its bottom; shorter ones give up a slot at the right instead. */
private val CHIP_ROOM = 44.dp

/** What a block's menu can do. The page wires these to To do's own row menu, calendar done marks and the schedule form. */
class WeekActions(
  val itemMenu: @Composable (Item, @Composable (open: () -> Unit) -> Unit) -> Unit = { _, trigger -> trigger {} },
  val setDone: (StoredOccurrence, Boolean) -> Unit = { _, _ -> },
  /** What is this?: the occurrence's whole series is a type from now on, or hidden (null). */
  val correct: (StoredOccurrence, EventType?) -> Unit = { _, _ -> },
  /** Remind me before for the occurrence's whole series (null: No reminder). */
  val remindBefore: (StoredOccurrence, Int?) -> Unit = { _, _ -> },
  /** The series' own Remind me before, so No reminder shows only when there is one. */
  val seriesRemindBefore: suspend (StoredOccurrence) -> Int? = { null },
  val editEntry: (Long) -> Unit = {},
  val showUndated: () -> Unit = {},
)

/** The Week page, wired to the app's data, To do's row menu and Settings' schedule form. [found] is a day Find anywhere opened it on. */
@Composable
fun WeekScreen(found: LocalDate? = null) {
  val context = LocalContext.current
  val app = WaypointApp.of(context)
  val nav = LocalAppNav.current
  val week =
    viewModel {
      WeekViewModel(
        app.repository.observeList(),
        app.schedule,
        now = { app.repository.now() },
        filters = FilterRepository(app.database, TodoRepository.systemNow).observe(),
        prefs = app.settings,
      )
    }
  val todo =
    viewModel {
      TodoViewModel(
        app.repository,
        app.settings,
        app.messages,
        filterStore = FilterRepository(app.database, TodoRepository.systemNow),
        lists = app.lists,
        calendar = app.calendarHooks(),
        budget = app.budget,
      )
    }
  val view by week.state.collectAsStateWithLifecycle()
  val todoState by todo.state.collectAsStateWithLifecycle()
  val paused by remember { app.sessions.observePausedItem() }.collectAsStateWithLifecycle(null)
  ShowsMessagesFromElsewhere(todo)
  LaunchedEffect(Unit) { app.schedule.refresh() }
  LaunchedEffect(found) { found?.let(week::weekOf) }
  WeekContent(
    view = view,
    now = app.repository.now(),
    bar = todoState.bar?.text,
    barUndo = todoState.bar?.undo != null,
    barAlso = todoState.bar?.also?.label,
    onAlso = { todoState.bar?.let(todo::runAlso) },
    onCloseBar = todo::closeBar,
    onUndo = { todoState.bar?.let(todo::undo) },
    onPrevious = week::previous,
    onThisWeek = week::thisWeek,
    onNext = week::next,
    onPickFilter = week::pickFilter,
    actions =
      WeekActions(
        itemMenu = { item, trigger ->
          ItemMenu(item, todo, onEdit = { nav?.open(Edit(it.id)) }, onStart = { it, tiny -> Sessions.start(context, it.id, tiny) }, paused = item.id == paused, trigger = trigger)
        },
        setDone = week::setDone,
        correct = { occurrence, type -> todo.correct(occurrence.id, type) },
        remindBefore = { occurrence, minutes -> todo.remindBefore(occurrence.id, minutes) },
        seriesRemindBefore = { occurrence -> todo.seriesRemindBefore(occurrence.id) },
        editEntry = { nav?.open(ScheduleEntryKey(it)) },
        showUndated = { nav?.goTo(Route.Todo) },
      ),
  )
}

/** The page itself, for tests: the week's buttons and label, the day strips, and the grid of hours. */
@Composable
fun WeekContent(
  view: WeekView?,
  now: LocalDateTime,
  bar: String? = null,
  barUndo: Boolean = true,
  barAlso: String? = null,
  onAlso: () -> Unit = {},
  onCloseBar: () -> Unit = {},
  onUndo: () -> Unit = {},
  onPrevious: () -> Unit = {},
  onThisWeek: () -> Unit = {},
  onNext: () -> Unit = {},
  onPickFilter: (TodoFilter?) -> Unit = {},
  actions: WeekActions = WeekActions(),
) {
  PageScaffold(title = "Week") { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      AppearWith(bar) { UndoBar(message = it, action = if (barUndo) "Undo" else null, onAction = onUndo, onClose = onCloseBar, second = barAlso, onSecond = onAlso) }
      Row(Modifier.fillMaxWidth().padding(start = PageMargins.Start - 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        LinkButton(WeekLayout.PREVIOUS, onPrevious, Modifier.testTag(WeekTags.PREVIOUS))
        LinkButton(WeekLayout.THIS_WEEK, onThisWeek, Modifier.testTag(WeekTags.THIS_WEEK), enabled = view?.isThisWeek == false)
        LinkButton(WeekLayout.NEXT, onNext, Modifier.testTag(WeekTags.NEXT))
      }
      if (view == null) return@Column
      CalmChange(view.label) { label ->
        Text(
          label,
          style = MaterialTheme.typography.titleMedium,
          color = WaypointTheme.colors.text,
          modifier = Modifier.padding(start = PageMargins.Start, bottom = 6.dp).semantics { heading() }.testTag(WeekTags.LABEL),
        )
      }
      FilterRow(view, onPickFilter)
      AppearWith(view.undated.takeIf { it > 0 }) { undated ->
        LinkButton(WeekSources.undatedLine(undated), actions.showUndated, Modifier.padding(start = PageMargins.Start - 12.dp).testTag(WeekTags.UNDATED))
      }
      val today = now.toLocalDate()
      // Another week slides in from the side it's on, fading up; the same week with another filter just redraws.
      PageSwap(
        view,
        Modifier.fillMaxSize(),
        direction = { from, to -> to.plan.start.compareTo(from.plan.start).coerceIn(-1, 1) },
        key = { it.plan.start },
      ) { shown ->
        Column(Modifier.fillMaxSize()) {
          DayHeaders(shown, today)
          Strips(shown, today, actions)
          HorizontalDivider(color = WaypointTheme.colors.rule)
          Grid(shown, now, actions)
        }
      }
    }
  }
}

/**
 * To do's filters across the top: All, each calendar with its course groups one step in, Personal and the user's own.
 * A calendar shows its events, a group its events, and Personal typed items, the regular schedule and work shifts.
 */
@Composable
private fun FilterRow(view: WeekView, onPick: (TodoFilter?) -> Unit) {
  if (view.filters.size <= 1) return
  Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = PageMargins.Start - 3.dp, end = PageMargins.End, bottom = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Choice(TodoFilters.ALL, picked = view.filter == null, onClick = { onPick(null) }, modifier = Modifier.testTag(WeekTags.filter(null)))
    view.filters.forEach { filter ->
      Choice(filter.name, picked = filter.id == view.filter?.id, onClick = { onPick(filter) }, nested = filter.nested, modifier = Modifier.testTag(WeekTags.filter(filter)))
    }
  }
}

@Composable
private fun DayHeaders(view: WeekView, today: LocalDate) {
  val colors = WaypointTheme.colors
  Row(Modifier.fillMaxWidth().padding(end = 4.dp)) {
    Spacer(Modifier.width(TIME_COLUMN))
    view.plan.days.forEach { day ->
      val isToday = day.date == today.toKotlinLocalDate()
      Text(
        WeekLayout.dayHeader(day.date),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
        color = if (isToday) colors.accent else colors.secondaryText,
        // Two at a big text size, so the date is never cut off.
        maxLines = 2,
        modifier = Modifier.weight(1f).padding(horizontal = 2.dp, vertical = 4.dp).testTag(WeekTags.day(day.date)),
      )
    }
  }
}

/** Dated items with no place in the grid, on top of their day. */
@Composable
private fun Strips(view: WeekView, today: LocalDate, actions: WeekActions) {
  if (view.plan.days.all { it.strip.isEmpty() }) return
  Row(Modifier.fillMaxWidth().padding(end = 4.dp, bottom = 4.dp)) {
    Spacer(Modifier.width(TIME_COLUMN))
    view.plan.days.forEach { day ->
      Column(Modifier.weight(1f).padding(horizontal = 1.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        day.strip.forEach { entry -> StripCard(entry, today, actions) }
      }
    }
  }
}

@Composable
private fun StripCard(entry: StripEntry, today: LocalDate, actions: WeekActions) {
  val colors = WaypointTheme.colors
  val mark = markOf(entry.item?.toItem(), entry.occurrence, entry.type, today, colors)
  WithMenu(entry.item?.toItem(), entry.occurrence, null, actions) { open ->
    Row(
      Modifier.fillMaxWidth()
        .heightIn(min = 48.dp)
        .border(1.dp, colors.rule)
        .clickable(role = Role.Button, onClick = open)
        .semantics(mergeDescendants = true) { contentDescription = WeekSources.describe(entry) }
        .testTag(WeekTags.strip(entry.title))
    ) {
      Box(Modifier.width(3.dp).heightIn(min = 48.dp).background(mark))
      Column(Modifier.padding(horizontal = 3.dp, vertical = 2.dp)) {
        Text(
          entry.title,
          style = small(),
          color = if (entry.done) colors.finished else colors.text,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
          textDecoration = if (entry.done) TextDecoration.LineThrough else null,
        )
        entry.time?.let { Text(WeekLayout.clock(it), style = small(), color = colors.secondaryText, maxLines = 1) }
      }
    }
  }
}

@Composable
private fun Grid(view: WeekView, now: LocalDateTime, actions: WeekActions) {
  val colors = WaypointTheme.colors
  val plan = view.plan
  val hours = plan.lastHour - plan.firstHour
  val today = now.toLocalDate()
  val scroll = rememberScrollState()
  val density = LocalDensity.current
  LaunchedEffect(plan.start) {
    // The current week opens an hour before now; others at the first hour.
    val hour = if (view.isThisWeek) maxOf(plan.firstHour, now.hour - 1) else plan.firstHour
    scroll.scrollTo(with(density) { (HOUR_HEIGHT * (hour - plan.firstHour)).roundToPx() })
  }
  Row(Modifier.fillMaxSize().verticalScroll(scroll).padding(end = 4.dp).testTag(WeekTags.GRID)) {
    Column(Modifier.width(TIME_COLUMN)) {
      for (hour in plan.firstHour until plan.lastHour) {
        Text(WeekLayout.clock(kotlinx.datetime.LocalTime(hour % 24, 0)), style = small(), color = colors.secondaryText, maxLines = 2, modifier = Modifier.height(HOUR_HEIGHT).padding(start = 4.dp))
      }
    }
    plan.days.forEach { day ->
      BoxWithConstraints(Modifier.weight(1f).height(HOUR_HEIGHT * hours)) {
        val width = maxWidth
        for (hour in 0 until hours) Box(Modifier.offset(y = HOUR_HEIGHT * hour).fillMaxWidth().height(1.dp).background(colors.rule))
        // A free label goes below a mark that sits just inside its gap, and is left out where no spot has room.
        val drawn = day.blocks.map { it.from to it.to }
        day.free.forEach { gap -> Free(gap, plan.firstHour, width, WeekLayout.freeLabelAt(gap, drawn, FREE_LABEL_MINUTES)) }
        val fitted = WeekLayout.fit(day.date, day.blocks, maxColumns = (width / MIN_BLOCK_WIDTH).toInt().coerceIn(1, 3))
        // A "+N" chip sits in a strip at the bottom of the block it belongs to, or in a slot at the right of a short one,
        // so it never covers a block's edge and a block keeps its full width wherever it can.
        val roomMinutes = (CHIP_ROOM / HOUR_HEIGHT * 60).toInt()
        val slotMinutes = (CHIP_HEIGHT / HOUR_HEIGHT * 60).toInt() + 1
        val chips = fitted.more.map { WeekLayout.placeChip(it, fitted.blocks, roomMinutes, slotMinutes) }
        // Each block and chip takes taps over at least 48dp, past its drawn edges, without changing how it's drawn.
        val taps = WeekTouch.day(fitted.blocks, chips, plan.firstHour, hours, HOUR_HEIGHT.value, width.value, CHIP_WIDTH.value, CHIP_HEIGHT.value)
        fitted.blocks.forEachIndexed { index, block ->
          val reserve = if (chips.any { it.below && it.anchor == block }) CHIP_HEIGHT else 0.dp
          val trim = if (chips.any { block in it.trimmed }) CHIP_WIDTH else 0.dp
          Block(block, taps.blocks[index], plan.firstHour, width, today, actions, trimRight = trim, reserveBottom = reserve)
        }
        chips.forEachIndexed { index, placement -> More(placement, taps.chips[index], plan.firstHour, width, actions) }
        if (day.date == today.toKotlinLocalDate()) {
          val minutes = now.hour * 60 + now.minute - plan.firstHour * 60
          if (minutes in 0..hours * 60) Box(Modifier.offset(y = HOUR_HEIGHT * (minutes / 60f)).fillMaxWidth().height(2.dp).background(colors.accent))
        }
      }
    }
  }
}

/** Free time, lightly shaded, with its length at [labelAt] when the gap has room for it clear of the blocks. */
@Composable
private fun Free(gap: FreeGap, firstHour: Int, width: Dp, labelAt: Int?) {
  val colors = WaypointTheme.colors
  val top = HOUR_HEIGHT * ((gap.from - firstHour * 60) / 60f)
  val height = HOUR_HEIGHT * (gap.minutes / 60f)
  Box(
    Modifier.offset(y = top)
      .padding(1.dp)
      .width(width - 2.dp)
      .height(height - 2.dp)
      .clip(RoundedCornerShape(4.dp))
      .background(colors.text.copy(alpha = 0.06f))
      .semantics { contentDescription = WeekLayout.freeDescription(gap) }
      .testTag(WeekTags.free(gap.date))
  ) {
    if (labelAt != null) {
      Text(WeekLayout.length(gap.minutes), style = small(), color = colors.secondaryText, maxLines = 1, modifier = Modifier.offset(y = HOUR_HEIGHT * ((labelAt - gap.from) / 60f)).padding(2.dp))
    }
  }
}

@Composable
private fun Block(block: PlacedBlock, touch: TapArea, firstHour: Int, width: Dp, today: LocalDate, actions: WeekActions, trimRight: Dp = 0.dp, reserveBottom: Dp = 0.dp) {
  val colors = WaypointTheme.colors
  val entry = block.entry
  val top = HOUR_HEIGHT * ((block.from - firstHour * 60) / 60f)
  val height = HOUR_HEIGHT * ((block.to - block.from) / 60f)
  val columnWidth = width / block.columns
  val done = entry.done
  val mark =
    when {
      done -> colors.finished
      entry.kind == WeekBlockKind.Regular -> colors.accent
      entry.kind == WeekBlockKind.Work -> colors.secondaryText
      else -> markOf(entry.item?.toItem(), entry.occurrence, entry.type, today, colors)
    }
  val textColor = if (done) colors.finished else colors.text
  val strike = if (done) TextDecoration.LineThrough else null
  // The block takes taps over its touch area, at least 48dp tall where there's room, but is drawn at its real time and
  // length, and only the drawn part lights up when pressed.
  val press = remember { MutableInteractionSource() }
  Box(Modifier.offset(x = columnWidth * block.column, y = touch.top.dp).width(columnWidth - trimRight).height(touch.height.dp)) {
    WithMenu(entry.item?.toItem(), entry.occurrence, entry.entryId, actions) { open ->
      Box(
        Modifier.fillMaxSize()
          .clickable(interactionSource = press, indication = null, role = Role.Button, onClick = open)
          .semantics(mergeDescendants = true) { contentDescription = WeekSources.describe(entry) }
          .testTag(WeekTags.block(entry.title))
      ) {
        val drawn = Modifier.offset(y = top - touch.top.dp).fillMaxWidth().height(height).indication(press, LocalIndication.current).testTag(WeekTags.drawn(entry.title))
        if (entry.kind == WeekBlockKind.Marker) {
          Column(drawn) {
            Box(Modifier.fillMaxWidth().height(2.dp).background(mark))
            Text("${WeekLayout.clock(entry.start)} ${entry.title}", style = small(), color = textColor, maxLines = 1, overflow = TextOverflow.Ellipsis, textDecoration = strike)
          }
        } else {
          Row(drawn.padding(0.5.dp).background(colors.surfaceHover)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(mark))
            Column(Modifier.padding(start = 2.dp, end = 2.dp, top = 1.dp, bottom = maxOf(1.dp, reserveBottom))) {
              val room = height - reserveBottom
              BlockTitle(entry.title, small().copy(fontWeight = FontWeight.SemiBold), textColor, done, if (room >= 40.dp) 3 else 1)
              if (room >= 28.dp && columnWidth - trimRight >= 44.dp) {
                val detail = listOfNotNull(WeekLayout.clock(entry.start), entry.detail).joinToString("  ·  ")
                Text(detail, style = small(), color = colors.secondaryText, maxLines = 2, overflow = TextOverflow.Ellipsis)
              }
            }
          }
        }
      }
    }
  }
}

/** A block's title, wrapped only at spaces: a word too wide for the block stays whole on its line, ellipsized. */
@Composable
private fun BlockTitle(text: String, style: TextStyle, color: Color, strike: Boolean, maxLines: Int) {
  BoxWithConstraints {
    val measurer = rememberTextMeasurer()
    val available = constraints.maxWidth
    // Wrapping needs room: if the first word or three letters don't fit, keep one ellipsized line.
    val roomy = measurer.measure("MMM", style, softWrap = false, maxLines = 1).size.width <= available &&
      measurer.measure(text.trim().substringBefore(' '), style, softWrap = false, maxLines = 1).size.width <= available
    val limit = if (roomy) maxLines else 1
    val lines = remember(text, limit, available, style) {
      WeekLayout.wrapAtSpaces(text, limit) { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width <= available }
    }
    Column {
      lines.forEach { Text(it, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false, textDecoration = if (strike) TextDecoration.LineThrough else null) }
    }
  }
}

/**
 * A "+N" chip at the right edge, for blocks that didn't fit beside the others. It opens a list of them, soonest first,
 * and each opens its own menu, as its block would.
 */
@Composable
private fun More(placement: ChipPlacement, touch: TapArea, firstHour: Int, width: Dp, actions: WeekActions) {
  val chip = placement.chip
  val colors = WaypointTheme.colors
  var open by remember { mutableStateOf(false) }
  val below = placement.anchor?.takeIf { placement.below }
  val top = if (below != null) HOUR_HEIGHT * ((below.to - firstHour * 60) / 60f) - CHIP_HEIGHT - 1.dp else HOUR_HEIGHT * ((chip.from - firstHour * 60) / 60f)
  val left = width - CHIP_WIDTH - (if (below != null) 1.dp else 0.dp)
  val shape = RoundedCornerShape(8.dp)
  val press = remember { MutableInteractionSource() }
  // The chip takes taps over its touch area, at least 48dp each way where there's room; only the chip lights up.
  Box(Modifier.offset(x = touch.left.dp, y = touch.top.dp)) {
    Box(
      Modifier.requiredSize(touch.width.dp, touch.height.dp)
        .clickable(interactionSource = press, indication = null, role = Role.Button) { open = true }
        .semantics(mergeDescendants = true) { contentDescription = WeekLayout.moreDescription(chip) }
        .testTag(WeekTags.more(chip.date))
    ) {
      Box(
        Modifier.offset(x = left - touch.left.dp, y = top - touch.top.dp)
          .width(CHIP_WIDTH)
          .clip(shape)
          .background(colors.background)
          .border(1.dp, colors.secondaryText, shape)
          .indication(press, LocalIndication.current),
        contentAlignment = Alignment.Center,
      ) {
        Text(chip.label, style = small(), fontWeight = FontWeight.SemiBold, color = colors.text, maxLines = 1, modifier = Modifier.padding(vertical = 2.dp))
      }
    }
    WaypointMenu(expanded = open, onDismissRequest = { open = false }) {
      chip.entries.forEach { entry ->
        WithMenu(entry.item?.toItem(), entry.occurrence, entry.entryId, actions) { openEntry ->
          val time = listOfNotNull(WeekLayout.clock(entry.start), entry.end?.let(WeekLayout::clock)).joinToString(" to ")
          Column(
            Modifier.widthIn(min = 200.dp)
              .clickable(role = Role.Button, onClick = openEntry)
              .semantics(mergeDescendants = true) { contentDescription = WeekSources.describe(entry) }
              .testTag(WeekTags.moreEntry(entry.title))
              .padding(horizontal = 16.dp, vertical = 10.dp)
          ) {
            Text(entry.title, style = MaterialTheme.typography.bodyMedium, color = if (entry.done) colors.finished else colors.text)
            Text(listOfNotNull(time, entry.detail).joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = colors.secondaryText)
          }
        }
      }
    }
  }
}

/**
 * Opens the right menu from a block or strip card: To do's own row menu for a typed item, a calendar event's menu
 * (Mark done or Reopen, but not for a class or shift, and What is this?), and Edit for a regular schedule entry.
 */
@Composable
private fun WithMenu(item: Item?, occurrence: StoredOccurrence?, entryId: Long?, actions: WeekActions, content: @Composable (open: () -> Unit) -> Unit) {
  when {
    item != null -> actions.itemMenu(item, content)
    occurrence != null -> CalendarMenu(occurrence, actions, content)
    entryId != null -> SmallMenu("Edit", { actions.editEntry(entryId) }, content)
    else -> content {}
  }
}

@Composable
private fun CalendarMenu(occurrence: StoredOccurrence, actions: WeekActions, content: @Composable (open: () -> Unit) -> Unit) {
  var open by remember { mutableStateOf(false) }
  var types by remember { mutableStateOf(false) }
  var remind by remember { mutableStateOf(false) }
  val close = {
    open = false
    types = false
    remind = false
  }
  val current by produceState<Int?>(null, remind) { value = if (remind) actions.seriesRemindBefore(occurrence) else null }
  Box {
    content { open = true }
    WaypointMenu(expanded = open, onDismissRequest = close) {
      if (types) {
        WhatIsThisLines { type ->
          close()
          actions.correct(occurrence, type)
        }
        return@WaypointMenu
      }
      if (remind) {
        RemindBeforeLines(current) { minutes ->
          close()
          actions.remindBefore(occurrence, minutes)
        }
        return@WaypointMenu
      }
      if (occurrence.type != EventType.Class && occurrence.type != EventType.Shift) {
        WaypointMenuItem(if (occurrence.done) "Reopen" else "Mark done", onClick = {
          close()
          actions.setDone(occurrence, !occurrence.done)
        })
      }
      MenuLine(CalendarCorrections.WHAT_IS_THIS, submenu = true, modifier = Modifier.testTag(TodoTags.WHAT_IS_THIS)) { types = true }
      MenuLine(CalendarCorrections.REMIND_BEFORE, submenu = true, modifier = Modifier.testTag(TodoTags.REMIND_BEFORE)) { remind = true }
    }
  }
}

@Composable
private fun SmallMenu(label: String, onPick: () -> Unit, content: @Composable (open: () -> Unit) -> Unit) {
  var open by remember { mutableStateOf(false) }
  Box {
    content { open = true }
    WaypointMenu(expanded = open, onDismissRequest = { open = false }) {
      WaypointMenuItem(label, onClick = {
        open = false
        onPick()
      })
    }
  }
}

/**
 * A block or card's bar, as To do marks a row: red for due today or past its date, white for an exam in the next 3
 * days, and the quiet grey for the rest (classes keep the accent, work shifts the secondary grey), as on the PC.
 */
private fun markOf(item: Item?, occurrence: StoredOccurrence?, type: EventType?, today: LocalDate, colors: WaypointColors): Color {
  if (item != null) {
    if (item.done) return colors.finished
    val mark = ItemMarks.of(item, today)
    return when {
      !ItemMarks.standsOut(mark) -> colors.quiet
      mark == ItemMark.Soon -> colors.soon
      else -> colors.urgent
    }
  }
  if (occurrence?.done == true) return colors.finished
  val date = occurrence?.date?.toJavaLocalDate()
  return when (type) {
    EventType.Exam -> if (date != null && !date.isBefore(today) && ChronoUnit.DAYS.between(today, date) <= 3) colors.soon else colors.quiet
    EventType.Deadline -> if (date == today) colors.urgent else colors.quiet
    EventType.Class -> colors.accent
    EventType.Shift -> colors.secondaryText
    else -> colors.quiet
  }
}

@Composable private fun small(): TextStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp)

/**
 * Screens that open over the Week page, such as a form. Register each with entry<YourKey> { ... } here, with its
 * key in this package, and open it with LocalAppNav.current?.open(YourKey(...)).
 */
fun EntryProviderScope<NavKey>.weekEntries() {
  entry<WeekFound> { key -> WeekScreen(found = runCatching { LocalDate.parse(key.day) }.getOrNull()) }
}

/** A calendar event Find anywhere opened: Week on the week of its [day], written 2026-12-09. */
@Serializable data class WeekFound(val day: String) : NavKey
