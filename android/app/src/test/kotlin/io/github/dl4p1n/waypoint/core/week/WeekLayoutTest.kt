package io.github.dl4p1n.waypoint.core.week

import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.core.calendar.Commitments
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.core.calendar.StoredOccurrence
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The PC's WeekLayoutTests, ported, plus calendar events by type. Made-up data; Dec 6 2026 is a Sunday. */
class WeekLayoutTest {
  private val zone = ZoneId.of("America/Chicago")
  private val sunday = LocalDate.of(2026, 12, 6)

  private fun entry(date: LocalDate, start: String, end: String?, title: String, kind: WeekBlockKind = WeekBlockKind.Event) =
    WeekEntry(date, LocalTime.parse(start), end?.let(LocalTime::parse), title, kind)

  @Test
  fun weeks_start_on_sunday_and_are_labeled_like_the_pc() {
    assertEquals(sunday, WeekLayout.startOf(LocalDate.of(2026, 12, 9)))
    assertEquals(sunday, WeekLayout.startOf(sunday))
    assertEquals(sunday, WeekLayout.startOf(LocalDate.of(2026, 12, 12)))
    assertEquals("Dec 6 to 12", WeekLayout.label(sunday))
    assertEquals("Nov 29 to Dec 5", WeekLayout.label(LocalDate.of(2026, 11, 29)))
    assertEquals("Dec 27 to Jan 2, 2027", WeekLayout.label(LocalDate.of(2026, 12, 27)))
    assertEquals("Sun 6", WeekLayout.dayHeader(sunday))
  }

  @Test
  fun lengths_and_clock_times_read_like_the_pc() {
    assertEquals("1h 30m", WeekLayout.length(90))
    assertEquals("45m", WeekLayout.length(45))
    assertEquals("2h", WeekLayout.length(120))
    assertEquals("8 AM", WeekLayout.clock(LocalTime.of(8, 0)))
    assertEquals("9:30 AM", WeekLayout.clock(LocalTime.of(9, 30)))
    assertEquals("Free 1h 30m, 2 PM to 3:30 PM", WeekLayout.freeDescription(FreeGap(sunday, 14 * 60, 15 * 60 + 30)))
  }

  @Test
  fun overlapping_entries_share_the_width_by_cluster() {
    val day = sunday
    val placed = WeekLayout.place(
      listOf(entry(day, "09:00", "10:00", "A"), entry(day, "09:30", "11:00", "B"), entry(day, "10:30", "11:30", "C"), entry(day, "13:00", "14:00", "D")),
      30,
    ).associateBy { it.entry.title }
    assertEquals(0, placed.getValue("A").column)
    assertEquals(1, placed.getValue("B").column)
    assertEquals(0, placed.getValue("C").column)
    assertEquals(2, placed.getValue("A").columns)
    assertEquals(2, placed.getValue("C").columns)
    assertEquals(1, placed.getValue("D").columns)
  }

  @Test
  fun a_block_past_midnight_runs_to_the_end_of_the_day_and_a_marker_takes_30_minutes() {
    val placed = WeekLayout.place(listOf(entry(sunday, "22:00", "02:00", "Late"), entry(sunday, "20:00", null, "Quiz", WeekBlockKind.Marker)), 30)
    val late = placed.first { it.entry.title == "Late" }
    assertEquals(24 * 60, late.to)
    val quiz = placed.first { it.entry.title == "Quiz" }
    assertEquals(20 * 60 + 30, quiz.to)
  }

  @Test
  fun free_time_is_between_busy_stretches_from_8_to_10_and_markers_take_none() {
    val now = LocalDateTime.of(sunday.minusDays(1), LocalTime.NOON)
    val monday = sunday.plusDays(1)
    val busy = listOf(entry(monday, "09:00", "10:00", "Class"), entry(monday, "10:10", "12:00", "Shift"), entry(monday, "15:00", null, "Reminder", WeekBlockKind.Marker))
    val plan = WeekLayout.build(sunday, busy, emptyList(), busy, now)
    val free = plan.days[1].free.map { it.from to it.to }
    // 8:00-9:00, then 10:00-10:10 is under 30 minutes, then 12:00-22:00.
    assertEquals(listOf(8 * 60 to 9 * 60, 12 * 60 to 22 * 60), free)
  }

  @Test
  fun past_days_get_no_free_time_and_today_starts_from_now_rounded_up() {
    val now = LocalDateTime.of(sunday.plusDays(2), LocalTime.of(10, 7))
    val plan = WeekLayout.build(sunday, emptyList(), emptyList(), emptyList(), now)
    assertTrue(plan.days[0].free.isEmpty())
    assertTrue(plan.days[1].free.isEmpty())
    assertEquals(10 * 60 + 15, plan.days[2].free.single().from)
    assertEquals(8 * 60, plan.days[3].free.single().from)
  }

  @Test
  fun the_hours_widen_to_fit_early_and_late_blocks() {
    val now = LocalDateTime.of(sunday, LocalTime.NOON)
    val plan = WeekLayout.build(sunday, listOf(entry(sunday, "06:30", "07:30", "Run"), entry(sunday.plusDays(1), "22:00", "23:15", "Late")), emptyList(), emptyList(), now)
    assertEquals(6, plan.firstHour)
    assertEquals(24, plan.lastHour)
    val plain = WeekLayout.build(sunday, emptyList(), emptyList(), emptyList(), now)
    assertEquals(8 to 22, plain.firstHour to plain.lastHour)
  }

  @Test
  fun typed_items_are_markers_blocks_or_in_the_strip() {
    val day = sunday.plusDays(2)
    val reminder = Item(1, ItemKind.Reminder, "Call the made-up office", dueDate = day, dueTime = LocalTime.of(15, 0))
    val event = Item(2, ItemKind.Event, "Made-up party", dueDate = day, dueTime = LocalTime.of(18, 0))
    val task = Item(3, ItemKind.Task, "Made-up chore", dueDate = day, dueTime = LocalTime.of(9, 0))
    val undated = Item(4, ItemKind.Task, "Someday")

    assertEquals(WeekBlockKind.Marker, WeekLayout.itemEntry(reminder)!!.kind)
    assertEquals(LocalTime.of(19, 0), WeekLayout.itemEntry(event)!!.end)
    assertNull(WeekLayout.itemEntry(task))
    assertEquals(LocalTime.of(9, 0), WeekLayout.itemStrip(task)!!.time)
    assertNull(WeekLayout.itemStrip(undated))
    assertNull(WeekLayout.itemStrip(reminder))
  }

  private fun stored(id: Long, title: String, type: EventType, date: LocalDate, start: String?, minutes: Long = 60, endDate: LocalDate? = null) =
    StoredOccurrence(
      id = id, calendarId = 1, eventUid = "u$id", occurrence = "", title = title, group = null, allDay = start == null,
      start = start?.let { LocalDateTime.of(date, LocalTime.parse(it)).atZone(zone).toInstant() },
      end = start?.let { LocalDateTime.of(date, LocalTime.parse(it)).plusMinutes(minutes).atZone(zone).toInstant() },
      date = date, endDate = endDate, location = null, repeats = false, type = type,
    )

  @Test
  fun a_weekly_class_a_shift_and_an_all_day_event_land_in_their_places() {
    val calendar = CalendarInfo(1, "c1", "Personal", "calendar.example.com")
    val tuesday = sunday.plusDays(2)
    val lecture = ScheduleEntry("9", "CS 101", EventType.Class, setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), LocalTime.of(9, 0), LocalTime.of(10, 15), place = "ABC 100")
    val shift = stored(10, "Opening", EventType.Shift, tuesday, "06:00", 8 * 60)
    val trip = stored(11, "Made-up trip", EventType.Event, sunday.plusDays(4), null, endDate = sunday.plusDays(7))
    val dentist = stored(12, "Dentist", EventType.Appointment, tuesday, "15:00")
    val paper = stored(13, "Paper 2", EventType.Deadline, tuesday, "23:59", 0)
    val occurrences = listOf(shift, trip, dentist, paper)

    val commitments = Commitments(listOf(lecture), occurrences.mapNotNull { it.toCommitment(zone, calendar) }, zone, SharedFiles.rules)
    val blocks = (0L until 7L).flatMap { commitments.on(sunday.plusDays(it)) }.let { WeekLayout.commitmentEntries(it, zone, occurrences.associateBy { o -> o.id }) }
    val (events, strip) = WeekLayout.calendarEntries(occurrences, zone)

    val byTitle = (blocks + events).groupBy { it.title }
    assertEquals(listOf(sunday.plusDays(1), sunday.plusDays(3)), byTitle.getValue("CS 101").map { it.date })
    assertEquals(WeekBlockKind.Regular, byTitle.getValue("CS 101").first().kind)
    assertEquals("ABC 100", byTitle.getValue("CS 101").first().detail)
    assertEquals(WeekBlockKind.Work, byTitle.getValue("Opening").single().kind)
    assertEquals(LocalTime.of(14, 0), byTitle.getValue("Opening").single().end)
    assertEquals(WeekBlockKind.Event, byTitle.getValue("Dentist").single().kind)
    assertEquals(WeekBlockKind.Marker, byTitle.getValue("Paper 2").single().kind)
    // The trip is all-day Thursday to Saturday: one strip entry a day.
    assertEquals(listOf(sunday.plusDays(4), sunday.plusDays(5), sunday.plusDays(6)), strip.map { it.date })
  }

  @Test
  fun on_a_phone_one_block_shows_and_the_rest_wait_in_a_more_chip() {
    val day = LocalDate.of(2026, 12, 9)
    val placed = WeekLayout.place(
      listOf(
        entry(day, "14:00", "15:00", "Dentist"),
        entry(day, "14:15", null, "Call the office", WeekBlockKind.Marker),
        entry(day, "14:30", "15:30", "Study group"),
        entry(day, "17:00", "18:00", "Soccer"),
      ),
      30,
    )
    assertEquals(2, placed.map { it.cluster }.distinct().size)

    val phone = WeekLayout.fit(day, placed, maxColumns = 1)
    assertEquals(listOf("Dentist", "Soccer"), phone.blocks.map { it.entry.title })
    assertTrue(phone.blocks.all { it.columns == 1 && it.column == 0 })
    val chip = phone.more.single()
    assertEquals(14 * 60 + 15, chip.from)
    assertEquals(listOf("Call the office", "Study group"), chip.entries.map { it.title })
    assertEquals("+2", chip.label)
    assertEquals("2 more at 2:15 PM: Call the office, Study group", WeekLayout.moreDescription(chip))

    // Wider, two fit side by side and only the third waits.
    val tablet = WeekLayout.fit(day, placed, maxColumns = 2)
    assertEquals(listOf("Dentist", "Call the office", "Soccer"), tablet.blocks.map { it.entry.title })
    assertEquals(listOf("Study group"), tablet.more.single().entries.map { it.title })

    // With room for all, nothing changes.
    assertEquals(placed, WeekLayout.fit(day, placed, maxColumns = 3).blocks)
    assertTrue(WeekLayout.fit(day, placed, maxColumns = 3).more.isEmpty())
  }

  @Test
  fun a_more_chip_sits_below_a_tall_block_and_in_a_right_slot_beside_a_short_one() {
    val day = LocalDate.of(2026, 12, 9)
    fun fitted(vararg entries: WeekEntry) = WeekLayout.fit(day, WeekLayout.place(entries.toList(), 30), maxColumns = 1)

    // A tall block keeps its whole width: the chip goes in a strip inside its bottom right.
    val tall = fitted(entry(day, "09:00", "10:00", "CS 101"), entry(day, "09:00", "10:00", "Made-up lab"))
    val below = WeekLayout.placeChip(tall.more.single(), tall.blocks, roomMinutes = 55, slotMinutes = 23)
    assertTrue(below.below)
    assertEquals("CS 101", below.anchor?.entry?.title)
    assertTrue(below.trimmed.isEmpty())

    // A short block is too small for a strip, so it, and only it, stops short of the chip's slot.
    val short = fitted(entry(day, "09:00", "09:30", "Standup"), entry(day, "09:00", "09:30", "Made-up call"), entry(day, "13:00", "15:00", "Lab"))
    val slot = WeekLayout.placeChip(short.more.single(), short.blocks, roomMinutes = 55, slotMinutes = 23)
    assertFalse(slot.below)
    assertEquals(listOf("Made-up call"), slot.trimmed.map { it.entry.title })
    assertTrue(slot.trimmed.none { it.entry.title == "Lab" })
  }
}
