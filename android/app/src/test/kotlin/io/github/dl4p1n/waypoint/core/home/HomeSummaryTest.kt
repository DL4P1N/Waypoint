package io.github.dl4p1n.waypoint.core.home

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.ListEntry
import io.github.dl4p1n.waypoint.core.ListOverview
import io.github.dl4p1n.waypoint.core.Lists
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.evening.BedtimePlan
import io.github.dl4p1n.waypoint.evening.MorningCommitment
import io.github.dl4p1n.waypoint.evening.WorkShift
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class HomeSummaryTest {
  private val today = LocalDate.of(2026, 12, 15)
  private val now = today.atTime(13, 40)

  private fun item(id: Long, title: String, date: LocalDate?, time: LocalTime? = null, kind: ItemKind = ItemKind.Task, done: Boolean = false) =
    Item(id, kind, title, date, time, done = done)

  private val lab = item(1, "Made-up lab report", today, LocalTime.of(23, 59), ItemKind.Deadline)
  private val group = item(2, "Made-up study group", today, LocalTime.of(14, 30), ItemKind.Event)
  private val midterm = item(3, "Made-up midterm", today.plusDays(2), LocalTime.of(10, 0), ItemKind.Exam)
  private val library = item(4, "Return made-up books", today.minusDays(1))
  private val later = item(5, "Made-up trip", today.plusDays(20))

  @Test
  fun the_greeting_follows_the_time_of_day() {
    assertEquals("Good morning", HomeSummary.greeting(LocalTime.of(4, 0)))
    assertEquals("Good evening", HomeSummary.greeting(LocalTime.of(3, 59)))
    assertEquals("Good morning", HomeSummary.greeting(LocalTime.of(11, 59)))
    assertEquals("Good afternoon", HomeSummary.greeting(LocalTime.of(12, 0)))
    assertEquals("Good afternoon", HomeSummary.greeting(LocalTime.of(16, 59)))
    assertEquals("Good evening", HomeSummary.greeting(LocalTime.of(17, 0)))
    assertEquals("Good evening", HomeSummary.greeting(LocalTime.of(1, 30)))
  }

  @Test
  fun left_today_and_overdue_count_open_top_level_rows_only() {
    val step = item(6, "A made-up step", today).copy(parentItemId = 1)
    val done = item(7, "Done already", today, done = true)
    val milk = item(8, "Made-up milk", today, kind = ItemKind.Shopping)
    val items = listOf(lab, group, midterm, library, step, done, milk)
    assertEquals(2, HomeSummary.leftToday(items, today))
    assertEquals(1, HomeSummary.overdue(items, today))
  }

  @Test
  fun the_sub_line_says_only_what_is_there() {
    assertEquals("2 left today", HomeSummary.subLine(2, 0, 0))
    assertEquals("2 left today  ·  1 payment to sort out", HomeSummary.subLine(2, 0, 1))
    assertEquals("Nothing left today  ·  1 overdue  ·  3 payments to sort out", HomeSummary.subLine(0, 1, 3))
  }

  @Test
  fun up_next_is_overdue_then_today_then_the_week_at_most_three() {
    val picked = HomeSummary.upNext(listOf(later, midterm, lab, group, library), today)
    assertEquals(listOf(library, group, lab), picked)
    assertEquals(listOf(library, group, lab, midterm), HomeSummary.upNext(listOf(later, midterm, lab, group, library), today, limit = 5))
  }

  @Test
  fun up_next_leaves_out_waits_that_are_not_due_back() {
    val waiting = Waiting(1, lab.title, "Made-up advisor", null, now.minusDays(2).toKotlinLocalDateTime(), today.plusDays(3).toKotlinLocalDate())
    assertEquals(listOf(group), HomeSummary.upNext(listOf(lab, group), today, mapOf(1L to waiting)))
    val due = waiting.copy(followUpOn = today.toKotlinLocalDate())
    assertEquals(listOf(group, lab), HomeSummary.upNext(listOf(lab, group), today, mapOf(1L to due)))
  }

  @Test
  fun a_rows_end_is_its_time_today_or_its_day() {
    assertEquals("2:30 PM", HomeSummary.rowWhen(group, today))
    assertEquals("Today", HomeSummary.rowWhen(item(9, "Untimed", today), today))
    assertEquals("Thu", HomeSummary.rowWhen(midterm, today))
    assertEquals("Mon", HomeSummary.rowWhen(library, today))
    assertEquals("Jan 4", HomeSummary.rowWhen(later, today))
  }

  @Test
  fun the_detail_names_the_kind_and_when_it_ends() {
    assertEquals("Deadline", HomeSummary.rowDetail(lab))
    assertEquals("Event  ·  until 4:00 PM", HomeSummary.rowDetail(group.copy(endTime = LocalTime.of(16, 0))))
    assertEquals("", HomeSummary.rowDetail(library))
  }

  @Test
  fun next_timed_is_the_first_thing_today_still_to_come() {
    assertEquals(group, HomeSummary.nextTimed(listOf(lab, group, midterm), now))
    assertEquals(lab, HomeSummary.nextTimed(listOf(lab, group), today.atTime(15, 0)))
    assertNull(HomeSummary.nextTimed(listOf(midterm), now))
  }

  @Test
  fun next_is_whichever_is_sooner_the_commitment_or_the_timed_thing() {
    val timed = HomeSummary.nextTimed(listOf(lab, group, midterm), now)!!
    val timedAt = timed.dueDate!!.atTime(timed.dueTime!!)
    assertTrue(HomeSummary.commitmentIsSooner(timedAt.minusMinutes(30), timed))
    assertFalse(HomeSummary.commitmentIsSooner(timedAt.plusMinutes(30), timed))
    assertFalse(HomeSummary.commitmentIsSooner(today.plusDays(1).atTime(9, 0), timed))
    assertTrue(HomeSummary.commitmentIsSooner(timedAt, timed))
    assertTrue(HomeSummary.commitmentIsSooner(today.plusDays(1).atTime(9, 0), null))
    assertFalse(HomeSummary.commitmentIsSooner(null, timed))
  }

  @Test
  fun payments_say_how_many_and_who_sent_the_first() {
    assertEquals("1 payment to sort out", HomeSummary.paymentsLine(1))
    assertEquals("2 payments to sort out", HomeSummary.paymentsLine(2))
    assertEquals("$25.00 from Made-up Jordan", HomeSummary.paymentsDetail(listOf(PaymentToSort(2500, "Made-up Jordan"))))
    assertEquals("$25.00 from Made-up Jordan and 1 more", HomeSummary.paymentsDetail(listOf(PaymentToSort(2500, "Made-up Jordan"), PaymentToSort(900, "Made-up Sam"))))
    assertNull(HomeSummary.paymentsDetail(emptyList()))
  }

  @Test
  fun tonight_names_what_the_morning_is_for() {
    // The plan is the shared code's, in kotlinx-datetime.
    val day = today.toKotlinLocalDate()
    val bed = kotlinx.datetime.LocalDateTime(day, kotlinx.datetime.LocalTime(23, 30))
    val morning = kotlinx.datetime.LocalDate(2026, 12, 16)
    val classPlan = BedtimePlan(bed, kotlinx.datetime.LocalDateTime(morning, kotlinx.datetime.LocalTime(7, 30)), MorningCommitment(kotlinx.datetime.LocalDateTime(morning, kotlinx.datetime.LocalTime(9, 0)), "Made-up CS 101", 20), morning = morning)
    assertEquals("bedtime  ·  Made-up CS 101 at 9:00 AM", HomeSummary.bedtimeLabel(classPlan))
    val shiftPlan = classPlan.copy(first = null, shift = WorkShift(morning, kotlinx.datetime.LocalTime(7, 0), kotlinx.datetime.LocalTime(15, 0)))
    assertEquals("bedtime  ·  work at 7:00 AM", HomeSummary.bedtimeLabel(shiftPlan))
    assertEquals("11:30 PM", HomeSummary.bedtimeEnd(NightAhead(classPlan, today.atTime(22, 0))))
    val free = classPlan.copy(first = null)
    assertNull(HomeSummary.bedtimeEnd(NightAhead(free, null)))
    assertEquals("11:30" to "PM", HomeSummary.figureTime(LocalTime.of(23, 30)))
  }

  @Test
  fun shopping_shows_the_first_few_open_things() {
    fun entry(id: Long, text: String, done: Boolean = false) = ListEntry(id, Lists.SHOPPING, text, done)
    val list = ListOverview(Lists.SHOPPING, listOf(entry(1, "Oat milk"), entry(2, "Bananas"), entry(3, "Coffee filters"), entry(4, "Rice", done = true)))
    assertEquals("Oat milk, Bananas, Coffee filters", HomeSummary.shoppingLine(list))
    assertEquals("Oat milk, Bananas, and 1 more", HomeSummary.shoppingLine(list, shown = 2))
    assertNull(HomeSummary.shoppingLine(ListOverview(Lists.SHOPPING, listOf(entry(4, "Rice", done = true)))))
    assertEquals("3 left", HomeSummary.listsLeft(listOf(list)))
    assertNull(HomeSummary.listsLeft(emptyList()))
  }

  @Test
  fun the_wait_shown_is_the_one_due_back_first() {
    val soon = Waiting(1, "Made-up advisor reply", "Made-up advisor", null, now.minusDays(4).toKotlinLocalDateTime(), today.plusDays(1).toKotlinLocalDate())
    val later = Waiting(2, "Made-up landlord", "Made-up landlord", null, now.minusDays(1).toKotlinLocalDateTime(), today.plusDays(5).toKotlinLocalDate())
    assertEquals(soon, HomeSummary.firstWait(listOf(later, soon)))
    assertEquals("4 days", HomeSummary.waitedFor(soon, today))
    assertEquals("1 day", HomeSummary.waitedFor(later, today))
    assertEquals("Today", HomeSummary.waitedFor(later.copy(since = now.toKotlinLocalDateTime()), today))
  }
}
