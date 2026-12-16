package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import kotlinx.datetime.toKotlinLocalDate
import kotlin.time.toKotlinInstant
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Corrections' words and meaning (plan 3.4, the shared contract), the same as the PC's. Made-up titles. */
class CalendarCorrectionsTest {
  private val guesser = SharedFiles.guesser
  private val stem = { title: String -> guesser.titleStem(title) }
  private val confidence = SharedFiles.rules.userRules

  private fun row(uid: String, title: String, type: EventType = EventType.Event, source: TypeSource = TypeSource.Guess, confidence: Int = 40, hidden: Boolean = false) =
    OccurrenceTyping(uid, title, type, type, confidence, source, hidden)

  @Test
  fun the_words_are_the_contracts() {
    assertEquals(listOf("Class", "Exam", "Deadline", "Work shift", "Appointment", "Event"), CalendarCorrections.TYPES.map(CalendarCorrections::name))
    assertEquals("Every 'Quiz 1' is an exam now.", CalendarCorrections.typed("Quiz 1", EventType.Exam))
    assertEquals("Every 'Front desk' is a work shift now.", CalendarCorrections.typed("Front desk", EventType.Shift))
    assertEquals("Hid every 'Trash pickup'.", CalendarCorrections.hid("Trash pickup"))
    assertEquals("Also for 2 like it", CalendarCorrections.alsoFor(2))
    assertEquals("1 more like it is a class now.", CalendarCorrections.moreTyped(1, EventType.Class))
    assertEquals("3 more like it are appointments now.", CalendarCorrections.moreTyped(3, EventType.Appointment))
    assertEquals("Hid 2 more like it.", CalendarCorrections.moreHid(2))
    assertEquals("Lab report and the calendar event show on their own now.", CalendarCorrections.notTheSame("Lab report"))
    assertEquals("Trash pickup shows again.", CalendarCorrections.showsAgain("Trash pickup"))
    assertEquals("Saved. Family uses these straight away.", CalendarCorrections.saved("Family"))
    assertEquals("Check these · 3", CalendarCorrections.checkTitle(3))
    assertEquals("Volunteer shift · Family · maybe Work shift", CalendarCorrections.checkLine("Volunteer shift", "Family", EventType.Shift))
  }

  @Test
  fun minutes_to_get_there_are_0_to_240_and_blank_is_0() {
    assertEquals(0, CalendarCorrections.travel(" "))
    assertEquals(15, CalendarCorrections.travel("15"))
    assertEquals(240, CalendarCorrections.travel("240"))
    assertNull(CalendarCorrections.travel("241"))
    assertNull(CalendarCorrections.travel("-1"))
    assertNull(CalendarCorrections.travel("ten"))
  }

  @Test
  fun a_series_rule_types_its_series_and_a_title_rule_the_rest_with_the_same_stem() {
    val rows = listOf(row("q1", "Quiz 1"), row("q2", "Quiz 2"), row("lab", "Lab"))
    val rules = listOf(TypeRule(TypeRuleScope.Series, "q1", EventType.Exam), TypeRule(TypeRuleScope.Title, "quiz #", EventType.Deadline))
    val typed = CalendarCorrections.apply(rows, rules, stem, confidence)
    assertEquals(EventType.Exam to TypeSource.User, typed[0].type to typed[0].source)
    assertEquals(confidence.series, typed[0].confidence)
    assertEquals(EventType.Deadline to TypeSource.Title, typed[1].type to typed[1].source)
    assertEquals(confidence.title, typed[1].confidence)
    assertEquals(rows[2], typed[2])
  }

  @Test
  fun hidden_rules_hide_by_series_or_title_and_a_rule_gone_shows_it_again() {
    val rows = listOf(row("t1", "Trash pickup"), row("t2", "Trash pickup"), row("x", "Dinner", hidden = true))
    val hidden = CalendarCorrections.apply(rows, listOf(TypeRule(TypeRuleScope.Series, "t1", null, hidden = true)), stem, confidence)
    assertEquals(listOf(true, false, false), hidden.map { it.hidden })
    val byTitle = CalendarCorrections.apply(rows, listOf(TypeRule(TypeRuleScope.Title, "trash pickup", null, hidden = true)), stem, confidence)
    assertEquals(listOf(true, true, false), byTitle.map { it.hidden })
    // A rule that only hides leaves the type alone.
    assertEquals(rows.map { it.type to it.source }, byTitle.map { it.type to it.source })
  }

  @Test
  fun like_it_counts_other_series_with_the_same_stem() {
    val rows = listOf(row("q1", "Quiz 1 [CHEM 110]"), row("q1", "Quiz 1 [CHEM 110]"), row("q2", "Quiz 2"), row("q3", "quiz  12"), row("lab", "Lab"))
    assertEquals(2, CalendarCorrections.likeIt(rows, "q1", stem))
    assertEquals(0, CalendarCorrections.likeIt(rows, "lab", stem))
    assertEquals(0, CalendarCorrections.likeIt(rows, "missing", stem))
  }

  @Test
  fun check_these_lists_unsure_guesses_from_today_on_once_per_series() {
    val today = LocalDate.of(2026, 12, 10)
    fun unsure(uid: String, date: LocalDate, confidence: Int = 30, source: TypeSource = TypeSource.Guess, hidden: Boolean = false, calendar: Long = 1) =
      UnsureRow(calendar, "Family", uid, "Title $uid", date.toKotlinLocalDate(), EventType.Shift, confidence, source, hidden)
    val rows =
      listOf(
        unsure("a", today),
        unsure("a", today.plusDays(7)),
        unsure("a", today, calendar = 2),
        unsure("old", today.minusDays(1)),
        unsure("sure", today, confidence = 60),
        unsure("user", today, source = TypeSource.User),
        unsure("hidden", today, hidden = true),
      )
    val listed = CalendarCorrections.unsure(rows, today.toKotlinLocalDate(), SharedFiles.rules.threshold)
    assertEquals(listOf(1L to "a", 2L to "a"), listed.map { it.calendarId to it.eventUid })
    assertEquals("Title a · Family · maybe Work shift", listed[0].line)
  }

  @Test
  fun typing_hides_occurrences_a_hidden_rule_matches() {
    val zone = ZoneId.of("America/Chicago")
    fun occurrence(uid: String, title: String) =
      CalendarOccurrence(uid, "", title, null, title, false, Instant.parse("2026-12-11T15:00:00Z").toKotlinInstant(), Instant.parse("2026-12-11T16:00:00Z").toKotlinInstant(), LocalDate.of(2026, 12, 11).toKotlinLocalDate(), null, null, null, false, null)
    val read = listOf(occurrence("t1", "Trash pickup"), occurrence("t2", "Trash Pickup"), occurrence("d", "Dentist"))
    val calendar = GuessCalendar("Family")
    val series = CalendarTyping.type(read, calendar, zone, guesser, listOf(TypeRule(TypeRuleScope.Series, "t1", null, hidden = true)))
    assertEquals(listOf(true, false, false), series.map { it.hidden })
    val title = CalendarTyping.type(read, calendar, zone, guesser, listOf(TypeRule(TypeRuleScope.Title, "trash pickup", EventType.Event, hidden = true)))
    assertEquals(listOf(true, true, false), title.map { it.hidden })
    assertTrue(title.take(2).all { it.source == TypeSource.Title })
    assertFalse(CalendarTyping.type(read, calendar, zone, guesser).any { it.hidden })
  }

  @Test
  fun a_hidden_series_or_one_shown_as_a_typed_item_is_not_a_row_or_a_commitment() {
    val today = LocalDate.of(2026, 12, 10)
    val zone = ZoneId.of("America/Chicago")
    val base =
      StoredOccurrence(
        id = 5, calendarId = 1, eventUid = "u5", occurrence = "", title = "Dentist", group = null, allDay = false,
        start = kotlin.time.Instant.parse("2026-12-10T20:00:00Z"), end = kotlin.time.Instant.parse("2026-12-10T21:00:00Z"), date = today.toKotlinLocalDate(), endDate = null,
        location = null, repeats = false, type = EventType.Appointment,
      )
    val info = CalendarInfo(1, "c1", "Family", "example.com", travelMinutes = 15, leaveAlerts = true)
    assertEquals(1, CalendarTodo.rows(listOf(base), today, zone).size)
    assertEquals(0, CalendarTodo.rows(listOf(base.copy(hidden = true)), today, zone).size)
    assertEquals(0, CalendarTodo.rows(listOf(base.copy(matchedItemId = 3)), today, zone).size)
    assertTrue(base.toCommitment(info)!!.leaveAlerts)
    assertNull(base.copy(hidden = true).toCommitment(info))
  }
}
