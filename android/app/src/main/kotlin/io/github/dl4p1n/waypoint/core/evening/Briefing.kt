package io.github.dl4p1n.waypoint.core.evening

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemGroups
import io.github.dl4p1n.waypoint.core.ItemKind
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A class on today's schedule, for the briefing's Class line. */
data class BriefingClass(val title: String, val start: LocalTime)

/**
 * The morning briefing and the Sunday summary, worked out on the phone from what's on it, as the PC's Briefing. The
 * phone has no budget yet, so there's no safe to spend line.
 */
object Briefing {
  /** The notification titles, as the PC's: "Today" in the morning, "Your week" on Sunday. */
  const val MORNING_TITLE = "Today"
  const val WEEK_TITLE = "Your week"
  const val NOTHING_TODAY = "Nothing on the schedule today."
  const val NOTHING_THIS_WEEK = "Nothing due in the week ahead."

  private const val MAX_LISTED = 3
  private const val GET_AHEAD_DAYS = 3
  private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
  private val shortDay = DateTimeFormatter.ofPattern("EEE", Locale.US)
  private val longDay = DateTimeFormatter.ofPattern("EEEE", Locale.US)

  /** The morning briefing. [items] are the open items; [classes] today's classes. */
  fun build(now: LocalDateTime, items: List<Item>, classes: List<BriefingClass>): String {
    val today = now.toLocalDate()
    val lines =
      listOf(
        line("Class", classes.sortedBy { it.start }.map { "${it.title} at ${clock.format(it.start)}" }),
        line("Scheduled today", scheduled(items, today)),
        line("Due today", titles(items, today)),
        line("Scheduled tomorrow", scheduled(items, today.plusDays(1))),
        line("Due tomorrow", titles(items, today.plusDays(1))),
      )
    val text = lines.filterNotNull().joinToString("\n")
    return text.ifEmpty { NOTHING_TODAY }
  }

  /** The week ahead: exams, how much is due, the busiest day, and one thing to start early. */
  fun buildWeek(now: LocalDateTime, items: List<Item>): String {
    val today = now.toLocalDate()
    val first = if (today.dayOfWeek == DayOfWeek.SUNDAY) today.plusDays(1) else today
    val last = first.plusDays(6)
    val due =
      items.filter { it.parentItemId == null && it.dueDate != null && !it.dueDate.isBefore(first) && !it.dueDate.isAfter(last) }
        .filter { it.kind == ItemKind.Exam || it.kind == ItemKind.Deadline }
    if (due.isEmpty()) return NOTHING_THIS_WEEK

    val exams = due.filter { it.kind == ItemKind.Exam }.map { "${it.title} (${shortDay.format(it.dueDate)})" }
    val deadlines = due.count { it.kind == ItemKind.Deadline }
    val busiest = due.groupBy { it.dueDate!! }.entries.sortedWith(compareByDescending<Map.Entry<LocalDate, List<Item>>> { it.value.size }.thenBy { it.key }).first()
    val ahead =
      due.filter { ChronoUnit.DAYS.between(today, it.dueDate) >= GET_AHEAD_DAYS }
        .sortedWith(compareBy<Item> { it.kind != ItemKind.Exam }.thenBy { it.dueDate })
        .firstOrNull()

    return listOfNotNull(
        line("Exams", exams),
        if (deadlines > 0) "Deadlines: $deadlines" else null,
        if (busiest.value.size > 1) "Busiest day: ${longDay.format(busiest.key)} (${busiest.value.size} due)" else null,
        ahead?.let { "Get ahead on: ${it.title}" },
      )
      .joinToString("\n")
  }

  private fun titles(items: List<Item>, day: LocalDate): List<String> =
    items.filter { it.parentItemId == null && it.dueDate == day && !ItemGroups.isScheduled(it) }.map { it.title }

  private fun scheduled(items: List<Item>, day: LocalDate): List<String> =
    items.filter { it.parentItemId == null && it.dueDate == day && ItemGroups.isScheduled(it) }
      .sortedWith(compareBy(nullsLast()) { it.dueTime })
      .map { item -> item.dueTime?.let { "${item.title} at ${clock.format(it)}" } ?: item.title }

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
  val BRIEFING_TIME: LocalTime = LocalTime.of(7, 30)
  val BRIEFING_CUTOFF: LocalTime = LocalTime.of(14, 0)
  val WEEK_TIME: LocalTime = LocalTime.of(18, 0)
  val WEEK_CUTOFF: LocalTime = LocalTime.NOON

  /** Whether today's briefing is due: in its hours, not quiet, and not sent today. */
  fun briefingDue(now: LocalDateTime, lastSent: LocalDate?, quiet: Boolean): Boolean {
    val time = now.toLocalTime()
    return !quiet && !time.isBefore(BRIEFING_TIME) && time.isBefore(BRIEFING_CUTOFF) && lastSent != now.toLocalDate()
  }

  /** The Sunday a summary is for: today on Sunday, yesterday on Monday. */
  fun weekOf(date: LocalDate): LocalDate = if (date.dayOfWeek == DayOfWeek.MONDAY) date.minusDays(1) else date

  fun weekDue(now: LocalDateTime, lastWeek: LocalDate?, quiet: Boolean): Boolean {
    val day = now.toLocalDate()
    val time = now.toLocalTime()
    val inHours = (day.dayOfWeek == DayOfWeek.SUNDAY && !time.isBefore(WEEK_TIME)) || (day.dayOfWeek == DayOfWeek.MONDAY && time.isBefore(WEEK_CUTOFF))
    return !quiet && inHours && lastWeek != weekOf(day)
  }

  /** When the briefing is next due, strictly after [now], for the alarm. */
  fun nextBriefing(now: LocalDateTime, lastSent: LocalDate?): LocalDateTime {
    val today = now.toLocalDate()
    val todayAt = today.atTime(BRIEFING_TIME)
    return if (now.isBefore(todayAt) && lastSent != today) todayAt else today.plusDays(1).atTime(BRIEFING_TIME)
  }

  /** When the Sunday summary is next due, strictly after [now], for the alarm. */
  fun nextWeek(now: LocalDateTime): LocalDateTime {
    var day = now.toLocalDate()
    while (true) {
      val at = day.atTime(WEEK_TIME)
      if (day.dayOfWeek == DayOfWeek.SUNDAY && at.isAfter(now)) return at
      day = day.plusDays(1)
    }
  }
}
