package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.budget.SummaryMoney
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.time.daysTo
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.todo.TodoRows
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime

/**
 * Something on today's schedule, for the briefing: a class for its Class line, the regular schedule's or one only a
 * calendar has, and anything else the regular schedule has (a shift, a weekly appointment) for Also on your schedule,
 * as the PC's. [occurrenceId] is the calendar event that
 * stands in for it today, when one does: that event isn't named again with the items.
 */
data class BriefingClass(val title: String, val start: LocalTime, val type: EventType = EventType.Class, val occurrenceId: Long? = null)

/**
 * The morning briefing and the Sunday summary, worked out on the phone from what's on it, as the PC's Briefing, with
 * the budget's lines when it has them ([SummaryMoney]). Items are the database's To do rows, as the shared stores read
 * them.
 */
object Briefing {
  /** The notification titles, as the PC's: "Today" in the morning, "Your week" on Sunday. */
  const val MORNING_TITLE = "Today"
  const val WEEK_TITLE = "Your week"
  const val NOTHING_TODAY = "Nothing on the schedule today."
  const val NOTHING_THIS_WEEK = "Nothing due in the week ahead."

  private const val MAX_LISTED = 3
  private const val GET_AHEAD_DAYS = 3

  /** The whole morning notification, as the PC's CheckBriefing puts it together: the briefing, the [study] window, then what the budget needs attention for. */
  fun morning(now: LocalDateTime, items: List<ItemEntity>, classes: List<BriefingClass>, money: SummaryMoney?, study: String?): String =
    (listOfNotNull(build(now, items, classes, money), study) + money?.lines.orEmpty()).joinToString("\n")

  /** The whole Sunday notification, as the PC's CheckWeeklyReset: the week, what the budget needs attention for, then the spending review. */
  fun week(now: LocalDateTime, items: List<ItemEntity>, money: SummaryMoney?): String = (listOf(buildWeek(now, items)) + money?.lines.orEmpty()).joinToString("\n")

  /**
   * The morning briefing. [items] are the open items; [classes] today's classes and what else the regular schedule
   * has; [money] the budget's, for its safe to spend line. Each thing is named once: a calendar event that stands in
   * for a regular entry today is on the schedule's lines only (its item's id is the occurrence's made negative, as
   * [BriefingItems] makes it).
   */
  fun build(now: LocalDateTime, items: List<ItemEntity>, classes: List<BriefingClass>, money: SummaryMoney? = null): String {
    val today = now.date
    val standIns = classes.mapNotNull { it.occurrenceId }.map { -it }.toSet()
    val listed = if (standIns.isEmpty()) items else items.filter { it.id !in standIns }
    val (lessons, others) = classes.sortedBy { it.start }.partition { it.type == EventType.Class }
    fun at(entry: BriefingClass) = "${entry.title} at ${EveningClock.clock(entry.start)}"
    val lines =
      listOf(
        // The same class in two calendars is said once.
        line("Class", lessons.map(::at).distinct()),
        line("Also on your schedule", others.map(::at)),
        line("Scheduled today", scheduled(listed, today)),
        line("Due today", titles(listed, today)),
        line("Scheduled tomorrow", scheduled(listed, today.plusDays(1))),
        line("Due tomorrow", titles(listed, today.plusDays(1))),
        money?.safeToSpendLine,
      )
    val text = lines.filterNotNull().joinToString("\n")
    return text.ifEmpty { NOTHING_TODAY }
  }

  /** The week ahead: exams, how much is due, the busiest day, and one thing to start early. */
  fun buildWeek(now: LocalDateTime, items: List<ItemEntity>): String {
    val today = now.date
    val first = if (today.dayOfWeek == DayOfWeek.SUNDAY) today.plusDays(1) else today
    val last = first.plusDays(6)
    val due =
      items.filter { it.parentItemId == null && it.dueOn.let { d -> d != null && !d.isBefore(first) && !d.isAfter(last) } }
        .filter { it.itemKind == ItemKind.Exam || it.itemKind == ItemKind.Deadline }
    if (due.isEmpty()) return NOTHING_THIS_WEEK

    val exams = due.filter { it.itemKind == ItemKind.Exam }.map { "${it.title} (${EveningClock.shortDayName(it.dueOn!!.dayOfWeek)})" }
    val deadlines = due.count { it.itemKind == ItemKind.Deadline }
    val busiest =
      due.groupBy { it.dueOn!! }.entries.sortedWith(compareByDescending<Map.Entry<LocalDate, List<ItemEntity>>> { it.value.size }.thenBy { it.key }).first()
    val ahead =
      due.filter { today.daysTo(it.dueOn!!) >= GET_AHEAD_DAYS }
        .sortedWith(compareBy<ItemEntity> { it.itemKind != ItemKind.Exam }.thenBy { it.dueOn })
        .firstOrNull()

    return listOfNotNull(
        line("Exams", exams),
        if (deadlines > 0) "Deadlines: $deadlines" else null,
        if (busiest.value.size > 1) "Busiest day: ${EveningClock.dayName(busiest.key.dayOfWeek)} (${busiest.value.size} due)" else null,
        ahead?.let { "Get ahead on: ${it.title}" },
      )
      .joinToString("\n")
  }

  private fun titles(items: List<ItemEntity>, day: LocalDate): List<String> =
    items.filter { it.parentItemId == null && it.dueOn == day && !TodoRows.isScheduled(it) }.map { it.title }

  private fun scheduled(items: List<ItemEntity>, day: LocalDate): List<String> =
    items.filter { it.parentItemId == null && it.dueOn == day && TodoRows.isScheduled(it) }
      .sortedWith(compareBy(nullsLast()) { it.dueAt })
      .map { item -> item.dueAt?.let { "${item.title} at ${EveningClock.clock(it)}" } ?: item.title }

  private fun line(label: String, entries: List<String>): String? {
    if (entries.isEmpty()) return null
    val listed = entries.take(MAX_LISTED).joinToString(", ")
    return if (entries.size > MAX_LISTED) "$label: $listed, and ${entries.size - MAX_LISTED} more" else "$label: $listed"
  }
}

/**
 * When the morning briefing and the Sunday summary go out, as the PC's CheckBriefing and CheckWeeklyReset: the
 * briefing once a day from 7:30 AM until 2 PM, and the summary on Sunday from 6 PM, or Monday before noon if it was
 * missed. Both wait out a quiet evening. The clock is passed in.
 */
object Summaries {
  val BRIEFING_TIME: LocalTime = LocalTime(7, 30)
  val BRIEFING_CUTOFF: LocalTime = LocalTime(14, 0)
  val WEEK_TIME: LocalTime = LocalTime(18, 0)
  val WEEK_CUTOFF: LocalTime = NOON

  /** Whether today's briefing is due: in its hours, not quiet, and not sent today. */
  fun briefingDue(now: LocalDateTime, lastSent: LocalDate?, quiet: Boolean): Boolean {
    val time = now.time
    return !quiet && time >= BRIEFING_TIME && time < BRIEFING_CUTOFF && lastSent != now.date
  }

  /** The Sunday a summary is for: today on Sunday, yesterday on Monday. */
  fun weekOf(date: LocalDate): LocalDate = if (date.dayOfWeek == DayOfWeek.MONDAY) date.minusDays(1) else date

  fun weekDue(now: LocalDateTime, lastWeek: LocalDate?, quiet: Boolean): Boolean {
    val day = now.date
    val time = now.time
    val inHours = (day.dayOfWeek == DayOfWeek.SUNDAY && time >= WEEK_TIME) || (day.dayOfWeek == DayOfWeek.MONDAY && time < WEEK_CUTOFF)
    return !quiet && inHours && lastWeek != weekOf(day)
  }

  /** When the briefing is next due, strictly after [now], for the alarm. */
  fun nextBriefing(now: LocalDateTime, lastSent: LocalDate?): LocalDateTime {
    val today = now.date
    val todayAt = today.atTime(BRIEFING_TIME)
    return if (now < todayAt && lastSent != today) todayAt else today.plusDays(1).atTime(BRIEFING_TIME)
  }

  /** When the Sunday summary is next due, strictly after [now], for the alarm. */
  fun nextWeek(now: LocalDateTime): LocalDateTime {
    var day = now.date
    while (true) {
      val at = day.atTime(WEEK_TIME)
      if (day.dayOfWeek == DayOfWeek.SUNDAY && at > now) return at
      day = day.plusDays(1)
    }
  }
}
