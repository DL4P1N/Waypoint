package io.github.dl4p1n.waypoint.week

import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.calendar.CommitmentSource
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.endsAt
import io.github.dl4p1n.waypoint.data.itemKind
import kotlin.math.ceil
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

/*
 * The Android app's core/week/WeekLayout.kt, ported to kotlinx-datetime for both phones. Typed items come as
 * ItemEntity rows, calendar events as the shared StoredOccurrence.
 */

/** The PC's WeekBlockKind with Class made general: anything from the regular schedule, or a calendar class. */
enum class WeekBlockKind {
  Regular,
  Work,
  Event,

  /** A reminder, exam or timed deadline: a moment rather than a stretch, so it never takes up free time. */
  Marker,
}

/**
 * Something at a time on one day. [end] is null for a marker; one at or before [start] runs past midnight, so the
 * day shows it to its end. [item] is a typed item and [occurrence] a calendar event, for the row menu; a regular
 * entry has neither. [type] is the calendar or schedule type, for the color.
 */
data class WeekEntry(
  val date: LocalDate,
  val start: LocalTime,
  val end: LocalTime?,
  val title: String,
  val kind: WeekBlockKind,
  val type: EventType? = null,
  val item: ItemEntity? = null,
  val occurrence: StoredOccurrence? = null,
  val detail: String? = null,
  /** The regular schedule entry's id, for a block from the regular schedule. */
  val entryId: Long? = null,
) {
  val isBusy: Boolean get() = kind != WeekBlockKind.Marker
  val done: Boolean get() = item?.done == true || occurrence?.done == true
}

/** Something dated with no place in the grid, for the day's top strip. */
data class StripEntry(
  val date: LocalDate,
  val title: String,
  val time: LocalTime? = null,
  val item: ItemEntity? = null,
  val occurrence: StoredOccurrence? = null,
  val type: EventType? = null,
) {
  val done: Boolean get() = item?.done == true || occurrence?.done == true
}

/**
 * An entry with its place in the day: minutes from midnight, and its column out of [columns] side by side. Blocks that
 * overlap, directly or through others, share a [cluster] number.
 */
data class PlacedBlock(val entry: WeekEntry, val from: Int, val to: Int, val column: Int, val columns: Int, val cluster: Int = 0)

/** Entries that didn't fit beside the others, shown as one "+N" chip at [from] that opens a list of them. */
data class MoreChip(val date: LocalDate, val from: Int, val entries: List<WeekEntry>, val cluster: Int = 0) {
  val label: String get() = "+${entries.size}"
}

/** A day's blocks as they fit a column of a given width: the ones drawn, and the chips for the rest. */
data class FittedDay(val blocks: List<PlacedBlock>, val more: List<MoreChip>)

/**
 * Where a "+N" chip sits so it never covers a block's edge. When the [anchor] (the right-most block at the chip's time)
 * is tall enough the chip sits [below]: at the bottom-right inside the anchor, which keeps a strip for it, so no block
 * gives up width. Otherwise it takes a slot at the right of its day, and the [trimmed] blocks there stop short of it.
 */
data class ChipPlacement(val chip: MoreChip, val anchor: PlacedBlock?, val below: Boolean, val trimmed: List<PlacedBlock>)

/** Time with nothing on it, in minutes from midnight. */
data class FreeGap(val date: LocalDate, val from: Int, val to: Int) {
  val minutes: Int get() = to - from
}

data class WeekDay(val date: LocalDate, val blocks: List<PlacedBlock>, val strip: List<StripEntry>, val free: List<FreeGap>)

/** Sunday to Saturday, with the hours worth showing. [lastHour] is exclusive: 22 ends the grid at 10 PM. */
data class WeekPlan(val start: LocalDate, val days: List<WeekDay>, val firstHour: Int, val lastHour: Int)

/** The PC's WeekOptions: free time only inside 8 AM to 10 PM and at least 30 minutes; a marker lays out as 30 minutes. */
data class WeekOptions(
  val firstHour: Int = 8,
  val lastHour: Int = 22,
  val freeStart: Int = 8 * 60,
  val freeEnd: Int = 22 * 60,
  val shortestFree: Int = 30,
  val markerMinutes: Int = 30,
)

/**
 * The Week page's math, ported from the PC's WeekLayout.cs: which day an entry is on, how overlapping ones share the
 * width, and where the free time is. Plain Kotlin, with the clock passed in. Dates and times are written in US
 * English, as the Android app's java.time formats write them.
 */
object WeekLayout {
  private const val END_OF_DAY = 24 * 60
  private const val DEFAULT_EVENT_MINUTES = 60
  private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

  const val PREVIOUS = "Previous week"
  const val THIS_WEEK = "This week"
  const val NEXT = "Next week"

  /** The Sunday a week starts on. */
  fun startOf(date: LocalDate): LocalDate = date.minus(date.dayOfWeek.isoDayNumber % 7, DateTimeUnit.DAY)

  private fun shortDay(date: LocalDate) = "${months[date.month.number - 1]} ${date.day}"

  /** "Nov 1 to 7", "Nov 29 to Dec 5", or "Dec 28 to Jan 3, 2027". */
  fun label(start: LocalDate): String {
    val last = start.plus(6, DateTimeUnit.DAY)
    val end = if (last.month == start.month) last.day.toString() else shortDay(last)
    val year = if (last.year == start.year) "" else ", ${last.year}"
    return "${shortDay(start)} to $end$year"
  }

  /** "Sun 7". */
  fun dayHeader(date: LocalDate): String = "${date.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }.take(3)} ${date.day}"

  /** "8 AM", or "9:30 AM" off the hour. */
  fun clock(time: LocalTime): String {
    val hour = if (time.hour % 12 == 0) 12 else time.hour % 12
    val minutes = if (time.minute == 0) "" else ":" + time.minute.toString().padStart(2, '0')
    return "$hour$minutes ${if (time.hour < 12) "AM" else "PM"}"
  }

  /** "1h 30m", "45m", "2h". */
  fun length(minutes: Int): String {
    val hours = minutes / 60
    val rest = minutes % 60
    return if (hours == 0) "${rest}m" else if (rest == 0) "${hours}h" else "${hours}h ${rest}m"
  }

  /** "Free 1h 30m, 2 PM to 3:30 PM". */
  fun freeDescription(gap: FreeGap): String = "Free ${length(gap.minutes)}, ${clock(minuteTime(gap.from))} to ${clock(minuteTime(gap.to))}"

  /** The time [minutes] after midnight; the end of the day is midnight. */
  fun minuteTime(minutes: Int): LocalTime = if (minutes >= END_OF_DAY) LocalTime(0, 0) else LocalTime(minutes / 60, minutes % 60)

  /** The time of day [minutes] later, going round past midnight as java.time's plusMinutes does. */
  private fun LocalTime.later(minutes: Int): LocalTime = LocalTime.fromSecondOfDay(((toSecondOfDay() + minutes * 60) % 86_400 + 86_400) % 86_400)

  /**
   * Commitments of the week as blocks: regular entries and calendar classes in the regular color, shifts in the work
   * color, appointments as events, and an exam as a block when it has an end, else a marker. A calendar event that
   * stands in for a regular entry is drawn as the calendar's own block, as on the PC: in its own type, and by
   * [calendarEntries] when it's a plain event.
   */
  fun commitmentEntries(commitments: List<Commitment>, zone: TimeZone, occurrences: Map<Long, StoredOccurrence>): List<WeekEntry> =
    commitments.mapNotNull { c ->
      if (c.source == CommitmentSource.Typed) return@mapNotNull null
      val start = c.start.toLocalDateTime(zone)
      val end = c.end.toLocalDateTime(zone)
      val occurrence = if (c.source == CommitmentSource.Calendar) occurrences[c.ref.removePrefix(StoredOccurrence.REF_PREFIX).toLongOrNull()] else null
      if (occurrence != null && occurrence.type !in Commitment.calendarTypes) return@mapNotNull null
      val type = if (c.entryId != null && occurrence != null) occurrence.type else c.type
      val timed = c.end > c.start
      val kind =
        when (type) {
          EventType.Shift -> WeekBlockKind.Work
          EventType.Class -> WeekBlockKind.Regular
          EventType.Exam -> if (timed) WeekBlockKind.Event else WeekBlockKind.Marker
          else -> if (c.source == CommitmentSource.Regular) WeekBlockKind.Regular else WeekBlockKind.Event
        }
      val endTime = if (kind == WeekBlockKind.Marker) null else end.time
      val title = if (c.type == EventType.Shift && c.source == CommitmentSource.Regular && c.title.isBlank()) "Work" else c.title
      val entryId = if (c.source == CommitmentSource.Regular) c.ref.toLongOrNull() else null
      WeekEntry(start.date, start.time, endTime, title, kind, type, occurrence = occurrence, detail = c.place?.takeIf { it.isNotBlank() }, entryId = entryId)
    }

  /**
   * Calendar events that aren't commitments: a timed deadline is a marker at its time, a timed event a block (an
   * hour long when it has no length). All-day ones go in the strip, on every day they cover. One with no length that
   * stands in for a regular entry ends when [standInEnds] says, by occurrence id: it's as long as the entry.
   */
  fun calendarEntries(occurrences: List<StoredOccurrence>, zone: TimeZone, standInEnds: Map<Long, Instant> = emptyMap()): Pair<List<WeekEntry>, List<StripEntry>> {
    val blocks = mutableListOf<WeekEntry>()
    val strip = mutableListOf<StripEntry>()
    for (o in occurrences) {
      val startAt = o.start
      if (o.allDay || startAt == null) {
        o.days().forEach { strip += StripEntry(it, o.title, null, occurrence = o, type = o.type) }
        continue
      }
      if (o.type in Commitment.calendarTypes) continue
      val start = startAt.toLocalDateTime(zone)
      when (o.type) {
        EventType.Deadline -> blocks += WeekEntry(start.date, start.time, null, o.title, WeekBlockKind.Marker, o.type, occurrence = o)
        else -> {
          val endAt = o.end?.takeIf { it > startAt } ?: standInEnds[o.id] ?: startAt
          val until = (if (endAt > startAt) endAt else startAt + DEFAULT_EVENT_MINUTES.minutes).toLocalDateTime(zone)
          val endTime = if (until.date == start.date) until.time else LocalTime(0, 0)
          blocks += WeekEntry(start.date, start.time, endTime, o.title, WeekBlockKind.Event, o.type, occurrence = o, detail = o.location)
        }
      }
    }
    return blocks to strip
  }

  /**
   * A typed item with a day and a time becomes a block or a marker, as on the PC: reminders and exams are markers,
   * events get a block an hour long unless they have an end. Anything else gives null and belongs in the strip.
   */
  fun itemEntry(item: ItemEntity): WeekEntry? {
    val date = item.dueOn ?: return null
    val start = item.dueAt ?: return null
    return when (item.itemKind) {
      ItemKind.Reminder, ItemKind.Exam -> WeekEntry(date, start, null, item.title, WeekBlockKind.Marker, item = item)
      ItemKind.Event -> WeekEntry(date, start, item.endsAt ?: start.later(DEFAULT_EVENT_MINUTES), item.title, WeekBlockKind.Event, item = item)
      else -> null
    }
  }

  /** A dated item for the top strip, or null when it goes in the grid or has no date. */
  fun itemStrip(item: ItemEntity): StripEntry? {
    val date = item.dueOn ?: return null
    if (itemEntry(item) != null) return null
    return StripEntry(date, item.title, item.dueAt, item = item)
  }

  /**
   * Lays out one day's entries. Entries that overlap, directly or through a chain of others, form a cluster and share
   * its width: each takes the leftmost column that's free when it starts.
   */
  fun place(entries: List<WeekEntry>, markerMinutes: Int): List<PlacedBlock> {
    val spans =
      entries.map { it to span(it, markerMinutes) }.sortedWith(compareBy<Pair<WeekEntry, Pair<Int, Int>>> { it.second.first }.thenByDescending { it.second.second }.thenBy { it.first.title })
    val placed = mutableListOf<PlacedBlock>()
    val cluster = mutableListOf<PlacedBlock>()
    val columnEnds = mutableListOf<Int>()
    var clusterEnd = Int.MIN_VALUE
    var clusters = 0
    fun flush() {
      cluster.mapTo(placed) { it.copy(columns = columnEnds.size, cluster = clusters) }
      if (cluster.isNotEmpty()) clusters++
      cluster.clear()
      columnEnds.clear()
    }
    for ((entry, range) in spans) {
      val (from, to) = range
      if (cluster.isNotEmpty() && from >= clusterEnd) flush()
      var column = columnEnds.indexOfFirst { it <= from }
      if (column < 0) {
        column = columnEnds.size
        columnEnds += to
      } else columnEnds[column] = to
      cluster += PlacedBlock(entry, from, to, column, 0)
      clusterEnd = if (cluster.size == 1 || to > clusterEnd) to else clusterEnd
    }
    flush()
    return placed
  }

  /**
   * Fits a day's blocks to at most [maxColumns] side by side, so each stays wide enough to read on a phone. In a
   * cluster that needs more, the first [maxColumns] columns are drawn and the rest go in one "+N" chip at the earliest
   * of them, soonest first.
   */
  fun fit(date: LocalDate, blocks: List<PlacedBlock>, maxColumns: Int): FittedDay {
    val most = maxOf(1, maxColumns)
    val shown = mutableListOf<PlacedBlock>()
    val more = mutableListOf<MoreChip>()
    for ((_, group) in blocks.groupBy { it.cluster }) {
      if (group.first().columns <= most) {
        shown += group
        continue
      }
      val (kept, hidden) = group.partition { it.column < most }
      kept.mapTo(shown) { it.copy(columns = most) }
      val sorted = hidden.sortedWith(compareBy<PlacedBlock> { it.from }.thenBy { it.entry.title })
      more += MoreChip(date, sorted.first().from, sorted.map { it.entry }, group.first().cluster)
    }
    return FittedDay(shown, more)
  }

  /**
   * Decides where [chip] sits among the [shown] blocks. [roomMinutes] is how tall the anchor must be to hold the chip
   * in a strip along its bottom; [slotMinutes] is how much of the day's right edge a chip in the slot takes.
   */
  fun placeChip(chip: MoreChip, shown: List<PlacedBlock>, roomMinutes: Int, slotMinutes: Int): ChipPlacement {
    val edge = shown.filter { it.cluster == chip.cluster && it.column == it.columns - 1 }
    val anchor = edge.firstOrNull { it.from <= chip.from && chip.from < it.to } ?: edge.minWithOrNull(compareBy<PlacedBlock> { it.from }.thenBy { it.entry.title })
    if (anchor != null && anchor.to - anchor.from >= roomMinutes) return ChipPlacement(chip, anchor, true, emptyList())
    val trimmed = edge.filter { it.from < chip.from + slotMinutes && it.to > chip.from }
    return ChipPlacement(chip, anchor, false, trimmed)
  }

  /**
   * Breaks [text] into at most [maxLines] lines, only ever at spaces. [fits] says whether a string fits the width on
   * one line. A word that doesn't fit stays whole on its own line (to be ellipsized); the last line holds whatever is
   * left, also to be ellipsized if it doesn't fit.
   */
  fun wrapAtSpaces(text: String, maxLines: Int, fits: (String) -> Boolean): List<String> {
    val words = text.split(' ', '\n', '\t').filter { it.isNotEmpty() }
    if (words.isEmpty() || maxLines < 1) return emptyList()
    val lines = mutableListOf<String>()
    var i = 0
    while (i < words.size && lines.size < maxLines) {
      if (lines.size == maxLines - 1) {
        lines += words.drop(i).joinToString(" ")
        break
      }
      var line = words[i++]
      while (i < words.size && fits("$line ${words[i]}")) line += " ${words[i++]}"
      lines += line
    }
    return lines
  }

  /** What a "+N" chip says to a screen reader:"2 more at 2:15 PM: Call the office, Lab report". */
  fun moreDescription(chip: MoreChip): String =
    "${chip.entries.size} more at ${clock(LocalTime(chip.from / 60 % 24, chip.from % 60))}: ${chip.entries.joinToString(", ") { it.title }}"

  /**
   * Where a free gap's label goes, in minutes from midnight: the earliest time in [gap] with [labelMinutes] clear of every
   * [drawn] block (from, to) after it, still inside the gap. A marker takes no free time, so it can sit inside a gap, and
   * the label moves below it rather than being written over it. Null when no spot is long enough, so the gap shows only
   * its shade. The PC's WeekLayout.FreeLabelAt.
   */
  fun freeLabelAt(gap: FreeGap, drawn: List<Pair<Int, Int>>, labelMinutes: Int): Int? {
    var at = gap.from
    for ((from, to) in drawn.filter { it.second > gap.from && it.first < gap.to }.sortedBy { it.first }) {
      if (from >= at + labelMinutes) break
      if (to > at) at = to
    }
    return if (at + labelMinutes <= gap.to) at else null
  }

  /** The gaps between busy stretches inside the window, leaving out any shorter than [minimum]. */
  fun freeGaps(date: LocalDate, busy: List<Pair<Int, Int>>, windowStart: Int, windowEnd: Int, minimum: Int): List<FreeGap> {
    val gaps = mutableListOf<FreeGap>()
    fun add(from: Int, to: Int) {
      if (to > from && to - from >= minimum) gaps += FreeGap(date, from, to)
    }
    var cursor = windowStart
    for ((from, to) in busy.filter { it.second > windowStart && it.first < windowEnd }.sortedBy { it.first }) {
      if (from > cursor) add(cursor, from)
      if (to > cursor) cursor = to
    }
    add(cursor, windowEnd)
    return gaps
  }

  /**
   * Builds the week. [shown] is what the filter lets through. Free time comes from [busy], which holds everything with
   * a time whether shown or not. Past days get no free time, and today's starts from now, rounded up to 15 minutes.
   */
  fun build(start: LocalDate, shown: List<WeekEntry>, strip: List<StripEntry>, busy: List<WeekEntry>, now: LocalDateTime, options: WeekOptions = WeekOptions()): WeekPlan {
    val busyList = busy.filter { it.isBusy }
    val today = now.date
    val days =
      (0 until 7).map { offset ->
        val date = start.plus(offset, DateTimeUnit.DAY)
        val blocks = place(shown.filter { it.date == date }, options.markerMinutes)
        val dayStrip = strip.filter { it.date == date }.sortedWith(compareBy<StripEntry> { it.time == null }.thenBy { it.time }.thenBy { it.title })
        var windowStart = options.freeStart
        if (date == today) {
          val minutes = now.hour * 60 + now.minute + (if (now.second > 0 || now.nanosecond > 0) 1 else 0)
          val rounded = (ceil(minutes / 15.0) * 15).toInt()
          if (rounded > windowStart) windowStart = rounded
        }
        val free =
          if (date < today) emptyList()
          else freeGaps(date, busyList.filter { it.date == date }.map { span(it, options.markerMinutes) }, windowStart, options.freeEnd, options.shortestFree)
        WeekDay(date, blocks, dayStrip, free)
      }
    val spans = days.flatMap { it.blocks }
    val first = if (spans.isEmpty()) options.firstHour else minOf(options.firstHour, spans.minOf { it.from / 60 })
    val last = if (spans.isEmpty()) options.lastHour else maxOf(options.lastHour, spans.maxOf { ceil(it.to / 60.0).toInt() })
    return WeekPlan(start, days, first, minOf(last, 24))
  }

  private fun span(entry: WeekEntry, markerMinutes: Int): Pair<Int, Int> {
    val from = entry.start.hour * 60 + entry.start.minute
    val end = entry.end
    val to =
      when {
        end == null -> from + markerMinutes
        end > entry.start -> end.hour * 60 + end.minute
        else -> END_OF_DAY
      }
    return from to minOf(to, END_OF_DAY)
  }
}
