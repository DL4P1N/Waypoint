package io.github.dl4p1n.waypoint.calendar

import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.notify.LeavePhoneNotifications
import io.github.dl4p1n.waypoint.notify.NotificationSchedule
import io.github.dl4p1n.waypoint.notify.PhoneActions
import io.github.dl4p1n.waypoint.notify.PhoneKind
import io.github.dl4p1n.waypoint.notify.PhoneNotification
import io.github.dl4p1n.waypoint.notify.PhoneTimes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/**
 * Time to leave's rules, shared by Android (which checks as it wakes) and the iPhone (which sets them ahead). Made-up
 * classes. Dec 7 2026 is a Monday; Mar 14 2027 is when the clocks go forward in New York.
 */
class TimeToLeaveTest {
  private val zone = TimeZone.of("America/New_York")
  private val monday = LocalDate(2026, 12, 7)

  private val lecture =
    ScheduleEntry("1", "CS 101", EventType.Class, setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), LocalTime(9, 0), LocalTime(10, 15), place = "ABC 100", travelMinutes = 20)

  private fun commitments(vararg entries: ScheduleEntry, calendar: List<Commitment> = emptyList()) = Commitments(entries.toList(), calendar, zone, SharedFiles.rules)

  private fun at(date: LocalDate, hour: Int, minute: Int = 0) = LocalDateTime(date, LocalTime(hour, minute)).toInstant(zone)

  @Test
  fun the_heads_up_comes_15_minutes_before_leaving_then_time_to_leave() {
    val upcoming = TimeToLeave.upcoming(commitments(lecture), monday)
    assertEquals(at(monday, 8, 25), TimeToLeave.nextAt(upcoming, at(monday, 7), emptySet()))
    assertTrue(TimeToLeave.due(upcoming, at(monday, 8, 24), emptySet()).isEmpty())

    val warning = TimeToLeave.due(upcoming, at(monday, 8, 25), emptySet()).single()
    assertEquals(LeaveStage.Warning, warning.stage)
    assertEquals("CS 101 coming up", TimeToLeave.title(warning))
    assertEquals("Leave by 8:40 AM. ABC 100", TimeToLeave.text(warning, zone))

    val sent = setOf(warning.key)
    assertTrue(TimeToLeave.due(upcoming, at(monday, 8, 30), sent).isEmpty())
    val leave = TimeToLeave.due(upcoming, at(monday, 8, 40), sent).single()
    assertEquals("Time to leave", TimeToLeave.title(leave))
    assertEquals("CS 101, ABC 100", TimeToLeave.text(leave, zone))
    assertTrue(TimeToLeave.due(upcoming, at(monday, 9, 0), sent + leave.key).isEmpty())
  }

  @Test
  fun a_missed_heads_up_is_skipped_and_one_waits_while_something_is_going_on() {
    val upcoming = TimeToLeave.upcoming(commitments(lecture), monday)
    assertEquals(listOf(LeaveStage.LeaveNow), TimeToLeave.due(upcoming, at(monday, 8, 45), emptySet()).map { it.stage })
    assertTrue(TimeToLeave.due(upcoming, at(monday, 8, 30), emptySet(), busy = true).isEmpty())
    assertEquals(1, TimeToLeave.due(upcoming, at(monday, 8, 40), emptySet(), busy = true).size)
  }

  @Test
  fun no_alert_for_a_work_shift_a_commute_of_0_or_with_time_to_leave_off() {
    val shift = lecture.copy(id = "2", name = "Front desk", type = EventType.Shift, leaveAlerts = true)
    val home = lecture.copy(id = "3", name = "Study group", travelMinutes = 0)
    val off = lecture.copy(id = "4", name = "Lab", leaveAlerts = false)
    val upcoming = TimeToLeave.upcoming(commitments(shift, home, off), monday)
    assertTrue(upcoming.isNotEmpty())
    assertTrue(upcoming.none(TimeToLeave::eligible))
    assertNull(TimeToLeave.nextAt(upcoming, at(monday, 6), emptySet()))
    assertTrue(TimeToLeave.stages(upcoming).isEmpty())
    // A remote shift with minutes to get there typed in anyway still gets none.
    val remote = Commitment(at(monday, 17), at(monday, 21), "Made-up café", EventType.Shift, CommitmentSource.Typed, "shift", travelMinutes = 30, leaveAlerts = true)
    assertTrue(LeavePhoneNotifications.plan(listOf(remote), LocalDateTime(monday, LocalTime(6, 0)), zone).isEmpty())
    assertNull(TimeToLeave.leaveBy(home.let { commitments(it).on(monday).single() }, zone))
  }

  @Test
  fun the_phone_sets_both_alerts_ahead_with_lasting_ids() {
    val upcoming = TimeToLeave.ahead(commitments(lecture), monday, 3)
    val planned = LeavePhoneNotifications.plan(upcoming, LocalDateTime(monday, LocalTime(7, 0)), zone)
    assertEquals(
      listOf(
        Triple(LocalDateTime(monday, LocalTime(8, 25)), "CS 101 coming up", "Leave by 8:40 AM. ABC 100"),
        Triple(LocalDateTime(monday, LocalTime(8, 40)), "Time to leave", "CS 101, ABC 100"),
        Triple(LocalDateTime(LocalDate(2026, 12, 9), LocalTime(8, 25)), "CS 101 coming up", "Leave by 8:40 AM. ABC 100"),
        Triple(LocalDateTime(LocalDate(2026, 12, 9), LocalTime(8, 40)), "Time to leave", "CS 101, ABC 100"),
      ),
      planned.map { Triple(it.at, it.title, it.body) },
    )
    assertTrue(planned.all { it.kind == PhoneKind.Leave && it.extras[PhoneActions.PAGE] == "Week" && it.id.startsWith("leave:1@") })
    assertEquals(planned.map { it.id }, LeavePhoneNotifications.plan(upcoming, LocalDateTime(monday, LocalTime(7, 0)), zone).map { it.id })

    // Past the heads-up: only Time to leave is left for Monday. Once the class has started, nothing.
    val later = LeavePhoneNotifications.plan(upcoming, LocalDateTime(monday, LocalTime(8, 30)), zone)
    assertEquals(LocalDateTime(monday, LocalTime(8, 40)), later.first().at)
    assertEquals(3, later.size)
    assertEquals(2, LeavePhoneNotifications.plan(upcoming, LocalDateTime(monday, LocalTime(9, 5)), zone).size)

    // Busy at the heads-up's time: it's left out, Time to leave isn't.
    val busy = LeavePhoneNotifications.plan(upcoming, LocalDateTime(monday, LocalTime(7, 0)), zone, busy = { it == at(monday, 8, 25) })
    assertEquals(listOf("Time to leave", "CS 101 coming up", "Time to leave"), busy.map { it.title })
  }

  @Test
  fun leave_by_over_the_spring_gap_is_real_minutes_and_a_time_the_phone_can_fire() {
    // Clocks go from 2:00 to 3:00 on Mar 14 2027. A 3:30 AM class 45 minutes away: leave at 1:45 AM, not 2:45 (which never happens).
    val sunday = LocalDate(2027, 3, 14)
    val early = lecture.copy(days = setOf(DayOfWeek.SUNDAY), start = LocalTime(3, 30), end = LocalTime(4, 30), travelMinutes = 45)
    val planned = LeavePhoneNotifications.plan(TimeToLeave.ahead(commitments(early), sunday, 1), LocalDateTime(sunday, LocalTime(0, 0)), zone)
    assertEquals(listOf(LocalDateTime(sunday, LocalTime(1, 30)), LocalDateTime(sunday, LocalTime(1, 45))), planned.map { it.at })
    assertEquals("Leave by 1:45 AM. ABC 100", planned.first().body)
    planned.forEach { assertEquals(it.at, PhoneTimes.firesAt(it.at, zone)) }

    // One 10 minutes away leaves at 3:20 AM and hears 15 real minutes before, at 3:05: never in the hour that's skipped.
    val close = early.copy(travelMinutes = 10)
    val leave = LeavePhoneNotifications.plan(TimeToLeave.ahead(commitments(close), sunday, 1), LocalDateTime(sunday, LocalTime(0, 0)), zone)
    assertEquals(listOf(LocalDateTime(sunday, LocalTime(3, 5)), LocalDateTime(sunday, LocalTime(3, 20))), leave.map { it.at })
    leave.forEach { assertEquals(it.at, PhoneTimes.firesAt(it.at, zone)) }
  }

  @Test
  fun time_to_leave_counts_in_the_64_like_the_rest() {
    val start = LocalDateTime(monday, LocalTime(6, 0))
    fun n(id: String, minutes: Int, kind: PhoneKind) =
      PhoneNotification(id, LocalDateTime(monday, LocalTime(6 + minutes / 60, minutes % 60)), id, "", kind)
    val todo = (0 until 40).map { n("todo:$it", it * 2, PhoneKind.Todo) }
    val leave = (0 until 40).map { n("leave:$it", it * 2 + 1, PhoneKind.Leave) }
    val merged = NotificationSchedule.merge(todo, emptyList(), emptyList(), leave)
    assertEquals(NotificationSchedule.MAX_PENDING, merged.size)
    assertEquals(NotificationSchedule.MORE_ID, merged.last().id)
    // Soonest first, whichever kind: the first 63 alternate.
    assertEquals(32, merged.count { it.kind == PhoneKind.Todo })
    assertEquals(31, merged.count { it.kind == PhoneKind.Leave })
    assertTrue(merged.dropLast(1).all { it.at >= start })
  }

  @Test
  fun a_heads_up_is_cleared_once_its_time_to_leave_has_come() {
    // A calendar ref can hold '@' and '/'; the start is read from the end of the id.
    val start = at(monday, 9).toString()
    val warning = "leave:calendar:abc@example.com/2026-12-07@$start/Warning"
    val leaveNow = "leave:calendar:abc@example.com/2026-12-07@$start/LeaveNow"
    assertEquals(warning, LeavePhoneNotifications.headsUpFor(leaveNow))
    assertEquals(LeavePhoneNotifications.thread(warning), LeavePhoneNotifications.thread(leaveNow))
    val other = "leave:1@${at(monday, 14)}/Warning"
    val before = LocalDateTime(monday, LocalTime(8, 30))
    val setAt = mapOf(leaveNow to LocalDateTime(monday, LocalTime(8, 40)))

    // Before the leave time: the heads-up stays, and nothing but heads-ups is ever cleared.
    assertTrue(LeavePhoneNotifications.headsUpsToClear(listOf(warning, other, "todo:4"), setAt, before, zone).isEmpty())
    // Time to leave is in the list too.
    assertEquals(listOf(warning), LeavePhoneNotifications.headsUpsToClear(listOf(warning, leaveNow, other), emptyMap(), before, zone))
    // Time to leave went out and was swiped away: its set time has passed.
    assertEquals(listOf(warning), LeavePhoneNotifications.headsUpsToClear(listOf(warning, other), setAt, LocalDateTime(monday, LocalTime(8, 40)), zone))
    // Nothing remembered, but the class has started.
    assertEquals(listOf(warning), LeavePhoneNotifications.headsUpsToClear(listOf(warning, other), emptyMap(), LocalDateTime(monday, LocalTime(9, 0)), zone))
  }
}
