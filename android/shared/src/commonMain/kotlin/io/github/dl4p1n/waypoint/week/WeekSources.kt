package io.github.dl4p1n.waypoint.week

import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.StandInRow
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.filters.FilterSource
import io.github.dl4p1n.waypoint.filters.TodoFilter
import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus

/**
 * One week ready to draw, with what the page says around it, and To do's filters to pick from: [filter] is the one
 * picked, or null for All.
 */
data class WeekView(
  val plan: WeekPlan,
  val label: String,
  val isThisWeek: Boolean,
  val undated: Int,
  val filters: List<TodoFilter> = emptyList(),
  val filter: TodoFilter? = null,
) {
  /** "1 item with no date is in the list.", or null when there are none. */
  val undatedLine: String? get() = if (undated > 0) WeekSources.undatedLine(undated) else null
}

/**
 * Gathers the Week page's entries, as the PC's TodayView.ShowWeek: the regular schedule and calendar commitments,
 * calendar deadlines and events, and To do's dated items. Items that are done still show, crossed out; deleted and
 * canceled ones don't. Steps sit under their item, so only top-level items count. The Android app's
 * core/week/WeekSources.kt, ported.
 */
object WeekSources {
  fun build(
    start: LocalDate,
    items: List<ItemEntity>,
    commitments: Commitments,
    occurrences: List<StoredOccurrence>,
    now: LocalDateTime,
    zone: TimeZone,
    options: WeekOptions = WeekOptions(),
    filter: TodoFilter? = null,
    filters: List<TodoFilter> = emptyList(),
  ): WeekView {
    val days = (0 until 7).map { start.plus(it, DateTimeUnit.DAY) }
    val last = days.last()
    fun inWeek(date: LocalDate?) = date != null && date >= start && date <= last

    // A hidden series isn't shown, and an event the user also typed in shows as the typed item (plan 2.5).
    val shownOccurrences = occurrences.filter { !it.hidden && !it.shownAsItem }
    val byId = occurrences.associateBy { it.id }
    val onDays = days.flatMap { commitments.on(it, withDone = true) }
    val commitmentEntries = WeekLayout.commitmentEntries(onDays, zone, byId).filter { it.occurrence?.let { o -> o.hidden || o.shownAsItem } != true }
    // A plain event that stands in for a regular entry is drawn here, as long as the entry when it has no end of its own.
    val standInEnds = onDays.mapNotNull { c -> c.entryId?.let { c.ref.removePrefix(StoredOccurrence.REF_PREFIX).toLongOrNull()?.let { id -> id to c.end } } }.toMap()
    val (calendarBlocks, calendarStrip) = WeekLayout.calendarEntries(shownOccurrences, zone, standInEnds)
    val tops = items.filter { it.parentItemId == null && !it.canceled && it.itemKind != ItemKind.Shopping }
    val itemEntries = tops.mapNotNull { WeekLayout.itemEntry(it) }
    val itemStrip = tops.mapNotNull { WeekLayout.itemStrip(it) }

    // A calendar filter shows that calendar's events and its groups', a group its events, and Personal typed items,
    // the regular schedule and work shifts (plan 2.4). A typed item that stands in for an event is under that event's
    // calendar and group. A regular entry also shows under its own course, and so does the calendar event that stands
    // in for it that day, which is under Personal too: the class is there once on every day it meets. Free time still
    // counts everything.
    val entryNames = commitments.entries.associate { it.id to it.name }
    val standsFor = onDays.mapNotNull { c -> c.entryId?.let { id -> c.ref.removePrefix(StoredOccurrence.REF_PREFIX).toLongOrNull()?.let { ref -> entryNames[id]?.let { name -> ref to name } } } }.toMap()
    fun entryName(e: WeekEntry) = e.occurrence?.let { standsFor[it.id] } ?: e.entryId?.let { entryNames[it.toString()] }
    val calendarOrder = TodoFilters.ordered(filters).filter { it.source == FilterSource.Calendar }.withIndex().associate { it.value.calendarId to it.index }
    val standIns =
      TodoFilters.standIns(occurrences.mapNotNull { o -> o.matchedItemId?.let { StandInRow(it, o.calendarId, o.group, calendarOrder[o.calendarId] ?: Int.MAX_VALUE) } })
    fun passes(e: WeekEntry) =
      TodoFilters.showsOnWeek(
        filter,
        filters,
        e.item,
        e.occurrence?.calendarId,
        e.occurrence?.group,
        regular = e.occurrence == null && e.item == null,
        shift = e.type == EventType.Shift,
        standIns = standIns,
        entryName = if (e.item == null) entryName(e) else null,
      )
    fun passes(e: StripEntry) = TodoFilters.showsOnWeek(filter, filters, e.item, e.occurrence?.calendarId, e.occurrence?.group, shift = e.type == EventType.Shift, standIns = standIns)
    val all = (commitmentEntries + calendarBlocks + itemEntries).filter { inWeek(it.date) }
    val shown = all.filter { passes(it) }
    val strip = (calendarStrip + itemStrip).filter { inWeek(it.date) && passes(it) }
    val undated = tops.count { it.dueDate == null && !it.done }
    return WeekView(
      // A calendar event the user checked off is drawn, crossed out, but its time is free again, as on the PC.
      plan = WeekLayout.build(start, shown, strip, all.filter { it.occurrence?.done != true }, now, options),
      label = WeekLayout.label(start),
      isThisWeek = WeekLayout.startOf(now.date) == start,
      undated = undated,
      filters = filters,
      filter = filter,
    )
  }

  /** "1 item with no date is in the list." or "4 items with no date are in the list." */
  fun undatedLine(count: Int): String = if (count == 1) "1 item with no date is in the list." else "$count items with no date are in the list."

  /** What a type is called on a block's second line. */
  fun typeName(type: EventType?): String? =
    when (type) {
      null -> null
      EventType.Shift -> "Work shift"
      else -> type.name
    }

  /**
   * A block's words for a screen reader and a long press, as the PC's tooltip: the title, then its type, time and
   * place. A marker shows only its start.
   */
  fun describe(entry: WeekEntry): String {
    val end = entry.end
    val time = if (end == null) WeekLayout.clock(entry.start) else "${WeekLayout.clock(entry.start)} to ${WeekLayout.clock(end)}"
    val kind = entry.item?.itemKind?.takeIf { it != ItemKind.Task && it != ItemKind.Deadline }?.name ?: typeName(entry.type)
    val parts = listOfNotNull(kind, time, entry.detail?.takeIf { it.isNotBlank() }, if (entry.done) "Done" else null)
    return "${entry.title}, ${parts.joinToString(", ")}"
  }

  fun describe(entry: StripEntry): String =
    listOfNotNull(entry.title, typeName(entry.type), entry.time?.let(TodoWords::time), if (entry.done) "Done" else null).joinToString(", ")
}
