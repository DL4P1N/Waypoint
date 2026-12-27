package io.github.dl4p1n.waypoint.composeapp.week

import io.github.dl4p1n.waypoint.composeapp.ui.calmSize
import io.github.dl4p1n.waypoint.composeapp.ui.Loaded
import io.github.dl4p1n.waypoint.composeapp.ui.calmColor
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.calendar.AlsoLikeIt
import io.github.dl4p1n.waypoint.calendar.CorrectionReply
import io.github.dl4p1n.waypoint.calendar.SeriesCorrections
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.composeapp.localNow
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointColors
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.todo.markColor
import io.github.dl4p1n.waypoint.composeapp.ui.ActionMenu
import io.github.dl4p1n.waypoint.composeapp.ui.BottomSheet
import io.github.dl4p1n.waypoint.composeapp.ui.ChoiceChip
import io.github.dl4p1n.waypoint.composeapp.ui.MenuOption
import io.github.dl4p1n.waypoint.composeapp.ui.Motion
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBarHost
import io.github.dl4p1n.waypoint.composeapp.ui.UndoMessage
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.focusOutline
import io.github.dl4p1n.waypoint.composeapp.ui.swap
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.prefs.KeyValues
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.doses.Doses
import io.github.dl4p1n.waypoint.todo.EditWords
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoWords
import io.github.dl4p1n.waypoint.week.FreeGap
import io.github.dl4p1n.waypoint.week.MoreChip
import io.github.dl4p1n.waypoint.week.ChipPlacement
import io.github.dl4p1n.waypoint.week.PlacedBlock
import io.github.dl4p1n.waypoint.week.StripEntry
import io.github.dl4p1n.waypoint.week.WeekBlockKind
import io.github.dl4p1n.waypoint.week.WeekEntry
import io.github.dl4p1n.waypoint.week.WeekLayout
import io.github.dl4p1n.waypoint.week.WeekModel
import io.github.dl4p1n.waypoint.week.WeekSources
import io.github.dl4p1n.waypoint.week.WeekView
import io.github.dl4p1n.waypoint.week.TapArea
import io.github.dl4p1n.waypoint.week.WeekTouch
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.daysUntil

/** The filter Week shows, remembered between launches under the Android app's key, so To do can share it later. */
object WeekPicks {
  const val FILTER = "todo_filter"

  /** The filter picked last, or null for All. */
  fun filterId(prefs: KeyValues): Long? = prefs.getLong(FILTER)?.takeIf { it != 0L }

  fun save(prefs: KeyValues, id: Long?) = prefs.putLong(FILTER, id ?: 0L)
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

/** How far a sideways swipe goes before it turns the week. */
private val SWIPE = 72.dp

/** What a tap on a block or strip card is about: its words for the menu's heading, and what Done works on. */
private data class Pick(val words: String, val item: ItemEntity?, val occurrence: StoredOccurrence?, val sub: Sub = Sub.None)

/** Which list a calendar event's menu shows: its own lines, What is this?'s types, or Remind me before's choices. */
private sealed interface Sub {
  data object None : Sub

  data object Types : Sub

  /** [current] is the series' own Remind me before, so No reminder shows only when there is one. */
  data class Remind(val current: Int?) : Sub
}

private fun WeekEntry.pick() = Pick(WeekSources.describe(this), item, occurrence)

private fun StripEntry.pick() = Pick(WeekSources.describe(this), item, occurrence)

/**
 * The bar after Done on a calendar event, or a correction; Done on a typed item uses To do's own bar, as on Android.
 * [also] is a correction's "Also for N like it", the bar's second action.
 */
private data class OwnBar(val text: String, val undo: (() -> Unit)?, val id: Long, val also: AlsoLikeIt? = null)

/**
 * Week on the iPhone, laid out as the Android app's Week: the top bar, the week's dates as the Light title, Previous
 * week, This week and Next week, To do's filters (remembered in [prefs]), the line about items with no date, then the
 * days' headers, the all-day strip and the grid of hours with blocks, markers, free time and the line for now. A tap on
 * a block opens its menu at the bottom: Mark done or Reopen for a typed item or a calendar deadline, exam, appointment
 * or event, and Open To do for a typed item. With [corrections], a calendar event's menu also has Android's What is
 * this? (its whole series is a type from now on, or hidden) and Remind me before (one reminder before every
 * occurrence of the series), each with Undo, and What is this? with Also for N like it when other series share its
 * title. Done says so in the Undo bar. A new week, or a new filter, slides or
 * fades in calmly, and a sideways swipe on the days turns the week. The logic is the shared WeekModel; typed items are
 * ticked through [todo], so Undo and repeats work as on To do.
 */
@Composable
fun WeekScreen(model: WeekModel, todo: TodoModel, prefs: KeyValues, topBar: PageBar, onOpenTodo: () -> Unit, corrections: SeriesCorrections? = null) {
  val state by model.state.collectAsState()
  val todoState by todo.state.collectAsState()
  val colors = WaypointTheme.colors
  val now by produceState(localNow()) {
    while (true) {
      delay(30_000)
      value = localNow()
    }
  }
  var menuFor by remember { mutableStateOf<Pick?>(null) }
  var moreFor by remember { mutableStateOf<MoreChip?>(null) }
  var ownBar by remember { mutableStateOf<OwnBar?>(null) }
  var bars by remember { mutableStateOf(0L) }
  val scope = rememberCoroutineScope()
  // To do's bar as Week opened is about something done on To do, not here, so only a newer one shows.
  val todoBarAtOpen = remember { todoState.bar }
  val todoBar = todoState.bar?.takeIf { it !== todoBarAtOpen }

  fun toggleItem(item: ItemEntity) {
    ownBar = null
    todo.toggleDone(item)
  }

  fun toggleOccurrence(o: StoredOccurrence) {
    todo.closeBar()
    model.toggleDone(StripEntry(o.date, o.title, occurrence = o))
    bars++
    ownBar =
      if (o.done) OwnBar(TodoWords.reopened(o.title), null, bars)
      else OwnBar(TodoWords.markedDone(o.title), { model.toggleDone(StripEntry(o.date, o.title, occurrence = o.copy(done = true))) }, bars)
  }

  fun show(reply: CorrectionReply) {
    todo.closeBar()
    bars++
    ownBar = OwnBar(reply.text, reply.undo?.let { undo -> { scope.launch { undo() } } }, bars, reply.also)
  }

  // What is this? and Remind me before say what they did in Week's own bar, with Undo, and What is this? with Also for
  // N like it when other series share the title, as on Android. That says what it did in a bar of its own.
  fun correction(change: suspend SeriesCorrections.() -> CorrectionReply?) {
    val fixes = corrections ?: return
    scope.launch { fixes.change()?.let(::show) }
  }

  fun runAlso(also: AlsoLikeIt) {
    ownBar = null
    scope.launch { show(also.run()) }
  }

  fun options(pick: Pick): List<MenuOption> = buildList {
    val item = pick.item
    val occurrence = pick.occurrence
    if (occurrence != null && corrections != null) {
      when (val sub = pick.sub) {
        Sub.Types -> {
          CalendarCorrections.TYPES.forEach { type -> add(MenuOption(CalendarCorrections.name(type), { correction { correct(occurrence.id, type) } })) }
          add(MenuOption(CalendarCorrections.HIDE_SERIES, { correction { correct(occurrence.id, null) } }, startsGroup = true))
          return@buildList
        }
        is Sub.Remind -> {
          CalendarCorrections.REMIND_CHOICES.forEach { minutes ->
            add(MenuOption(CalendarCorrections.remindChoice(minutes), { correction { remindBefore(occurrence.id, minutes) } }))
          }
          if (sub.current != null) add(MenuOption(CalendarCorrections.NO_REMINDER, { correction { remindBefore(occurrence.id, null) } }, startsGroup = true))
          return@buildList
        }
        Sub.None -> Unit
      }
    }
    if (item != null) {
      add(MenuOption(if (item.done) "Reopen" else if (Doses.isDose(item)) Doses.TOOK_IT else "Mark done", { toggleItem(item) }))
      if (!item.done) add(MenuOption(EditWords.EDIT_TITLE, { todo.openEdit(item.id) }))
      add(MenuOption("Open To do", onOpenTodo, startsGroup = isNotEmpty()))
    } else if (occurrence != null && occurrence.type != EventType.Class && occurrence.type != EventType.Shift) {
      add(MenuOption(if (occurrence.done) "Reopen" else "Mark done", { toggleOccurrence(occurrence) }))
    }
    if (occurrence != null && corrections != null) {
      add(MenuOption("${CalendarCorrections.WHAT_IS_THIS} ›", { menuFor = pick.copy(sub = Sub.Types) }, startsGroup = isNotEmpty()))
      add(
        MenuOption("${CalendarCorrections.REMIND_BEFORE} ›", {
          scope.launch { menuFor = pick.copy(sub = Sub.Remind(corrections.seriesRemindBefore(occurrence.id))) }
        })
      )
    }
  }

  Box(Modifier.fillMaxSize().background(colors.background)) {
    Column(Modifier.fillMaxSize()) {
      topBar("Week") {}
      AnimatedContent(state.start, transitionSpec = { turn(initialState, targetState) }, label = "week-label") { start ->
        PageTitle(WeekLayout.label(start))
      }
      WeekButtons(
        isThisWeek = state.view?.isThisWeek ?: true,
        onPrevious = model::previous,
        onThisWeek = model::thisWeek,
        onNext = model::next,
      )
      // The week fades in once it's read.
      Loaded(state.view != null, Modifier.fillMaxWidth().weight(1f)) {
        val view = state.view ?: return@Loaded
        Column(Modifier.fillMaxSize()) {
          FilterRow(view) { filter ->
            WeekPicks.save(prefs, filter?.id)
            // To do shows the same filter.
            todo.pickFilter(filter)
            model.pickFilter(filter)
          }
          Appearing(view.undatedLine) { line -> UndatedLine(line, onOpenTodo) }
          AnimatedContent(
            view,
            Modifier.fillMaxWidth().weight(1f),
            contentKey = { it.plan.start to it.filter?.id },
            transitionSpec = { turn(initialState.plan.start, targetState.plan.start) },
            label = "week",
          ) { shown ->
            Days(shown, now, onPick = { menuFor = it }, onMore = { moreFor = it }, onNext = model::next, onPrevious = model::previous)
          }
        }
      }
      val message =
        ownBar?.let { UndoMessage(it.text, if (it.undo != null) "Undo" else null, second = it.also?.label, id = it.id) }
          ?: todoBar?.let { UndoMessage(it.text, if (it.undo != null) "Undo" else null, id = -it.hashCode().toLong()) }
      UndoBarHost(
        message,
        onAction = {
          val own = ownBar
          if (own != null) {
            ownBar = null
            own.undo?.invoke()
          } else {
            todo.undo()
          }
        },
        onClose = { if (ownBar != null) ownBar = null else todo.closeBar() },
        onSecond = { ownBar?.also?.let(::runAlso) },
      )
    }

    BottomSheet(moreFor, onClose = { moreFor = null }, heading = { WeekLayout.moreDescription(it).substringBefore(':') }) { chip ->
      chip.entries.forEach { entry ->
        MoreLine(entry) {
          moreFor = null
          menuFor = entry.pick()
        }
      }
      Spacer(Modifier.height(4.dp))
    }
    ActionMenu(menuFor, onClose = { menuFor = null }, heading = { it.words }, options = ::options, cancel = "Close")
  }
}

/** A later week slides in from the right, an earlier one from the left; the same week under a new filter crossfades. */
private fun <S> AnimatedContentTransitionScope<S>.turn(from: LocalDate, to: LocalDate): ContentTransform {
  if (from == to) return swap()
  val forward = to > from
  val slide = Motion.calm<androidx.compose.ui.unit.IntOffset>(Motion.LONG)
  return (slideInHorizontally(slide) { if (forward) it / 4 else -it / 4 } + fadeIn(Motion.calm(Motion.MEDIUM))) togetherWith
    (slideOutHorizontally(slide) { if (forward) -it / 4 else it / 4 } + fadeOut(Motion.calm(Motion.SHORT))) using calmSize()
}

/** Previous week, This week (only when another week shows) and Next week, as Android's link buttons. */
@Composable
private fun WeekButtons(isThisWeek: Boolean, onPrevious: () -> Unit, onThisWeek: () -> Unit, onNext: () -> Unit) {
  Row(Modifier.fillMaxWidth().padding(start = PageMargins.Start - 12.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    WeekLink(WeekLayout.PREVIOUS, onPrevious)
    WeekLink(WeekLayout.THIS_WEEK, onThisWeek, enabled = !isThisWeek)
    WeekLink(WeekLayout.NEXT, onNext)
  }
}

@Composable
private fun WeekLink(text: String, onClick: () -> Unit, enabled: Boolean = true) {
  Box(
    Modifier.heightIn(min = 44.dp).focusOutline().clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
    contentAlignment = Alignment.Center,
  ) {
    Words(text, WaypointTheme.type.labelLarge, color = calmColor(if (enabled) WaypointTheme.colors.text else WaypointTheme.colors.quiet), maxLines = 1)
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
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(start = PageMargins.Start, end = PageMargins.End, top = 4.dp, bottom = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    ChoiceChip(TodoFilters.ALL, view.filter == null, { onPick(null) })
    view.filters.forEach { filter ->
      if (filter.nested) {
        // A course group sits one step in, tied to its calendar by a short rule.
        Row(verticalAlignment = Alignment.CenterVertically) {
          Box(Modifier.width(8.dp).height(1.dp).background(WaypointTheme.colors.rule))
          ChoiceChip(filter.name, filter.id == view.filter?.id, { onPick(filter) })
        }
      } else {
        ChoiceChip(filter.name, filter.id == view.filter?.id, { onPick(filter) })
      }
    }
  }
}

/** "2 items with no date are in the list.", which opens To do. */
@Composable
private fun UndatedLine(text: String, onOpen: () -> Unit) {
  Box(
    Modifier.fillMaxWidth().heightIn(min = WeekTouch.MIN.dp).focusOutline().clickable(role = Role.Button, onClick = onOpen).padding(horizontal = PageMargins.Start),
    contentAlignment = Alignment.CenterStart,
  ) {
    Words(text, WaypointTheme.type.bodyMedium, color = WaypointTheme.colors.secondaryText)
  }
}

/** One week: the day headers, the all-day strip, a rule, and the grid, which a sideways swipe turns to the next week. */
@Composable
private fun Days(view: WeekView, now: LocalDateTime, onPick: (Pick) -> Unit, onMore: (MoreChip) -> Unit, onNext: () -> Unit, onPrevious: () -> Unit) {
  val swipe = with(LocalDensity.current) { SWIPE.toPx() }
  Column(
    Modifier.fillMaxSize().pointerInput(view.plan.start) {
      var dragged = 0f
      detectHorizontalDragGestures(
        onDragStart = { dragged = 0f },
        onDragEnd = {
          if (dragged <= -swipe) onNext() else if (dragged >= swipe) onPrevious()
        },
      ) { _, amount -> dragged += amount }
    }
  ) {
    DayHeaders(view, now.date)
    Strips(view, now.date, onPick)
    Rule()
    Grid(view, now, onPick, onMore)
  }
}

@Composable
private fun DayHeaders(view: WeekView, today: LocalDate) {
  val colors = WaypointTheme.colors
  Row(Modifier.fillMaxWidth().padding(end = 4.dp, top = 6.dp)) {
    Spacer(Modifier.width(TIME_COLUMN))
    view.plan.days.forEach { day ->
      val isToday = day.date == today
      Words(
        WeekLayout.dayHeader(day.date),
        WaypointTheme.type.labelMedium.copy(fontSize = 12.sp, fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal),
        Modifier.weight(1f).padding(horizontal = 2.dp, vertical = 4.dp).semantics { heading() },
        color = if (isToday) colors.text else colors.secondaryText,
        // Two at a big text size, so the date is never cut off.
        maxLines = 2,
      )
    }
  }
}

/** Dated items with no place in the grid, on top of their day. */
@Composable
private fun Strips(view: WeekView, today: LocalDate, onPick: (Pick) -> Unit) {
  if (view.plan.days.all { it.strip.isEmpty() }) return
  Row(Modifier.fillMaxWidth().padding(end = 4.dp, bottom = 4.dp)) {
    Spacer(Modifier.width(TIME_COLUMN))
    view.plan.days.forEach { day ->
      Column(Modifier.weight(1f).padding(horizontal = 1.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        day.strip.forEach { entry -> StripCard(entry, today, onPick) }
      }
    }
  }
}

@Composable
private fun StripCard(entry: StripEntry, today: LocalDate, onPick: (Pick) -> Unit) {
  val colors = WaypointTheme.colors
  val mark by animateColorAsState(markFor(entry.item, entry.occurrence, entry.type, null, today, colors), Motion.calm(Motion.SHORT), label = "strip-mark")
  Row(
    Modifier.fillMaxWidth()
      .height(IntrinsicSize.Min)
      .heightIn(min = 48.dp)
      .border(1.dp, colors.rule)
      .clickable(role = Role.Button) { onPick(entry.pick()) }
      .semantics(mergeDescendants = true) { contentDescription = WeekSources.describe(entry) }
  ) {
    Box(Modifier.width(3.dp).fillMaxHeight().background(mark))
    Column(Modifier.padding(horizontal = 3.dp, vertical = 2.dp)) {
      Words(entry.title, small(), color = if (entry.done) colors.finished else colors.text, strike = entry.done, maxLines = 2)
      entry.time?.let { Words(WeekLayout.clock(it), small(), color = colors.secondaryText, maxLines = 1) }
    }
  }
}

@Composable
private fun Grid(view: WeekView, now: LocalDateTime, onPick: (Pick) -> Unit, onMore: (MoreChip) -> Unit) {
  val colors = WaypointTheme.colors
  val plan = view.plan
  val hours = plan.lastHour - plan.firstHour
  val today = now.date
  val scroll = rememberScrollState()
  val density = LocalDensity.current
  LaunchedEffect(Unit) {
    // The current week opens an hour before now; others at the first hour. Wait for the grid's height first.
    val hour = if (view.isThisWeek) maxOf(plan.firstHour, now.hour - 1) else plan.firstHour
    snapshotFlow { scroll.maxValue }.first { it > 0 }
    scroll.scrollTo(with(density) { (HOUR_HEIGHT * (hour - plan.firstHour)).roundToPx() })
  }
  Row(Modifier.fillMaxSize().verticalScroll(scroll).padding(end = 4.dp, bottom = 8.dp)) {
    Column(Modifier.width(TIME_COLUMN)) {
      for (hour in plan.firstHour until plan.lastHour) {
        Words(WeekLayout.clock(LocalTime(hour % 24, 0)), small(), Modifier.height(HOUR_HEIGHT).padding(start = 4.dp), color = colors.secondaryText, maxLines = 2)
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
          Block(block, taps.blocks[index], plan.firstHour, width, today, onPick, trimRight = trim, reserveBottom = reserve)
        }
        chips.forEachIndexed { index, placement -> More(placement, taps.chips[index], plan.firstHour, width, onMore) }
        if (day.date == today) {
          val minutes = now.hour * 60 + now.minute - plan.firstHour * 60
          if (minutes in 0..hours * 60) Box(Modifier.offset(y = HOUR_HEIGHT * (minutes / 60f)).fillMaxWidth().height(2.dp).background(colors.text))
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
      .background(colors.text.copy(alpha = 0.06f))
      .semantics { contentDescription = WeekLayout.freeDescription(gap) }
  ) {
    if (labelAt != null) {
      Words(WeekLayout.length(gap.minutes), small(), Modifier.offset(y = HOUR_HEIGHT * ((labelAt - gap.from) / 60f)).padding(2.dp), color = colors.secondaryText, maxLines = 1)
    }
  }
}

@Composable
private fun Block(block: PlacedBlock, touch: TapArea, firstHour: Int, width: Dp, today: LocalDate, onPick: (Pick) -> Unit, trimRight: Dp = 0.dp, reserveBottom: Dp = 0.dp) {
  val colors = WaypointTheme.colors
  val entry = block.entry
  val top = HOUR_HEIGHT * ((block.from - firstHour * 60) / 60f)
  val height = HOUR_HEIGHT * ((block.to - block.from) / 60f)
  val columnWidth = width / block.columns
  val done = entry.done
  val mark by animateColorAsState(markFor(entry.item, entry.occurrence, entry.type, entry.kind, today, colors), Motion.calm(Motion.SHORT), label = "block-mark")
  val textColor by animateColorAsState(if (done) colors.finished else colors.text, Motion.calm(Motion.SHORT), label = "block-text")
  // The block takes taps over its touch area, at least 48dp tall where there's room, but is drawn at its real time and
  // length, and only the drawn part lights up when pressed.
  val press = remember { MutableInteractionSource() }
  Box(
    Modifier.offset(x = columnWidth * block.column, y = touch.top.dp)
      .width(columnWidth - trimRight)
      .height(touch.height.dp)
      .clickable(interactionSource = press, indication = null, role = Role.Button) { onPick(entry.pick()) }
      .semantics(mergeDescendants = true) { contentDescription = WeekSources.describe(entry) }
  ) {
    val drawn = Modifier.offset(y = top - touch.top.dp).fillMaxWidth().height(height).indication(press, LocalIndication.current)
    if (entry.kind == WeekBlockKind.Marker) {
      Column(drawn) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(mark))
        Words("${WeekLayout.clock(entry.start)} ${entry.title}", small(), color = textColor, strike = done, maxLines = 1)
      }
    } else {
      Row(drawn.padding(0.5.dp).background(colors.surfaceHover)) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(mark))
        Column(Modifier.padding(start = 2.dp, end = 2.dp, top = 1.dp, bottom = maxOf(1.dp, reserveBottom))) {
          val room = height - reserveBottom
          BlockTitle(entry.title, small().copy(fontWeight = FontWeight.SemiBold), textColor, done, if (room >= 40.dp) 3 else 1)
          if (room >= 28.dp && columnWidth - trimRight >= 44.dp) {
            val detail = listOfNotNull(WeekLayout.clock(entry.start), entry.detail).joinToString("  ·  ")
            Words(detail, small(), color = colors.secondaryText, maxLines = 2)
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
      lines.forEach { Words(it, style, color = color, strike = strike, maxLines = 1) }
    }
  }
}

/**
 * A "+N" chip at the right edge, for blocks that didn't fit beside the others. It opens a list of them, soonest first.
 * It takes taps over its touch area, at least 48dp each way where there's room; only the chip lights up.
 */
@Composable
private fun More(placement: ChipPlacement, touch: TapArea, firstHour: Int, width: Dp, onMore: (MoreChip) -> Unit) {
  val chip = placement.chip
  val colors = WaypointTheme.colors
  val below = placement.anchor?.takeIf { placement.below }
  val top = if (below != null) HOUR_HEIGHT * ((below.to - firstHour * 60) / 60f) - CHIP_HEIGHT - 1.dp else HOUR_HEIGHT * ((chip.from - firstHour * 60) / 60f)
  val left = width - CHIP_WIDTH - (if (below != null) 1.dp else 0.dp)
  val press = remember { MutableInteractionSource() }
  Box(
    Modifier.offset(x = touch.left.dp, y = touch.top.dp)
      .requiredSize(touch.width.dp, touch.height.dp)
      .clickable(interactionSource = press, indication = null, role = Role.Button) { onMore(chip) }
      .semantics(mergeDescendants = true) { contentDescription = WeekLayout.moreDescription(chip) }
  ) {
    Box(
      Modifier.offset(x = left - touch.left.dp, y = top - touch.top.dp)
        .width(CHIP_WIDTH)
        .background(colors.background)
        .border(1.dp, colors.secondaryText)
        .indication(press, LocalIndication.current),
      contentAlignment = Alignment.Center,
    ) {
      Words(chip.label, small().copy(fontWeight = FontWeight.SemiBold), Modifier.padding(vertical = 2.dp), maxLines = 1)
    }
  }
}

/** One of a "+N" chip's blocks in its sheet: the title, and when and where under it. A tap opens its own menu. */
@Composable
private fun MoreLine(entry: WeekEntry, onClick: () -> Unit) {
  val colors = WaypointTheme.colors
  val time = listOfNotNull(WeekLayout.clock(entry.start), entry.end?.let(WeekLayout::clock)).joinToString(" to ")
  Column(
    Modifier.fillMaxWidth()
      .heightIn(min = 52.dp)
      .focusOutline()
      .clickable(role = Role.Button, onClick = onClick)
      .semantics(mergeDescendants = true) { contentDescription = WeekSources.describe(entry) }
      .padding(horizontal = PageMargins.Start, vertical = 8.dp),
    verticalArrangement = Arrangement.Center,
  ) {
    Words(entry.title, WaypointTheme.type.bodyLarge, color = if (entry.done) colors.finished else colors.text, strike = entry.done)
    Words(listOfNotNull(time, entry.detail).joinToString("  ·  "), WaypointTheme.type.bodyMedium, color = colors.secondaryText)
  }
}

/**
 * A block's or card's bar, as To do marks a row: red for due today or past its date, white for an exam in the next 3
 * days, and quiet grey for the rest; the regular schedule and classes keep the accent, work shifts the secondary grey.
 */
private fun markFor(item: ItemEntity?, occurrence: StoredOccurrence?, type: EventType?, kind: WeekBlockKind?, today: LocalDate, colors: WaypointColors): Color {
  if (item?.done == true || occurrence?.done == true) return colors.finished
  if (kind == WeekBlockKind.Regular) return colors.accent
  if (kind == WeekBlockKind.Work) return colors.secondaryText
  if (item != null) return markColor(item, today, colors) ?: colors.quiet
  val date = occurrence?.date
  return when (type) {
    EventType.Exam -> if (date != null && date >= today && today.daysUntil(date) <= 3) colors.soon else colors.quiet
    EventType.Deadline -> if (date == today) colors.urgent else colors.quiet
    EventType.Class -> colors.accent
    EventType.Shift -> colors.secondaryText
    else -> colors.quiet
  }
}

@Composable private fun small(): TextStyle = WaypointTheme.type.labelMedium.copy(fontSize = 10.sp, lineHeight = 12.sp)
