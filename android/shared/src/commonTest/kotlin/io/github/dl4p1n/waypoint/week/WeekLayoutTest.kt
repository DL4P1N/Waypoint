package io.github.dl4p1n.waypoint.week

import io.github.dl4p1n.waypoint.calendar.CalendarInfo
import io.github.dl4p1n.waypoint.calendar.Commitments
import io.github.dl4p1n.waypoint.calendar.ScheduleEntry
import io.github.dl4p1n.waypoint.calendar.StoredOccurrence
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.SharedFiles
import io.github.dl4p1n.waypoint.data.ItemEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant

/** The Android app's WeekLayoutTest (the PC's WeekLayoutTests, ported), on both phones. Made-up data; Dec 6 2026 is a Sunday. */
class WeekLayoutTest {
  private val zone = TimeZone.of("America/Chicago")
  private val sunday = LocalDate(2026, 12, 6)

  private fun LocalDate.days(n: Int) = plus(n, DateTimeUnit.DAY)

  private fun entry(date: LocalDate, start: String, end: String?, title: String, kind: WeekBlockKind = WeekBlockKind.Event) =
    WeekEntry(date, LocalTime.parse(start), end?.let(LocalTime::parse), title, kind)

  @Test
  fun weeksStartOnSundayAndAreLabeledLikeThePc() {
    assertEquals(sunday, WeekLayout.startOf(LocalDate(2026, 12, 9)))
    assertEquals(sunday, WeekLayout.startOf(sunday))
    assertEquals(sunday, WeekLayout.startOf(LocalDate(2026, 12, 12)))
    assertEquals("Dec 6 to 12", WeekLayout.label(sunday))
    assertEquals("Nov 29 to Dec 5", WeekLayout.label(LocalDate(2026, 11, 29)))
    assertEquals("Dec 27 to Jan 2, 2027", WeekLayout.label(LocalDate(2026, 12, 27)))
    assertEquals("Sun 6", WeekLayout.dayHeader(sunday))
    assertEquals("Wed 9", WeekLayout.dayHeader(LocalDate(2026, 12, 9)))
  }

  @Test
  fun lengthsAndClockTimesReadLikeThePc() {
    assertEquals("1h 30m", WeekLayout.length(90))
    assertEquals("45m", WeekLayout.length(45))
    assertEquals("2h", WeekLayout.length(120))
    assertEquals("8 AM", WeekLayout.clock(LocalTime(8, 0)))
    assertEquals("9:30 AM", WeekLayout.clock(LocalTime(9, 30)))
    assertEquals("12 PM", WeekLayout.clock(LocalTime(12, 0)))
    assertEquals("12:05 AM", WeekLayout.clock(LocalTime(0, 5)))
    assertEquals("Free 1h 30m, 2 PM to 3:30 PM", WeekLayout.freeDescription(FreeGap(sunday, 14 * 60, 15 * 60 + 30)))
    assertEquals("Free 2h, 10 PM to 12 AM", WeekLayout.freeDescription(FreeGap(sunday, 22 * 60, 24 * 60)))
  }

  @Test
  fun overlappingEntriesShareTheWidthByCluster() {
    val day = sunday
    val placed =
      WeekLayout.place(listOf(entry(day, "09:00", "10:00", "A"), entry(day, "09:30", "11:00", "B"), entry(day, "10:30", "11:30", "C"), entry(day, "13:00", "14:00", "D")), 30)
        .associateBy { it.entry.title }
    assertEquals(0, placed.getValue("A").column)
    assertEquals(1, placed.getValue("B").column)
    assertEquals(0, placed.getValue("C").column)
    assertEquals(2, placed.getValue("A").columns)
    assertEquals(2, placed.getValue("C").columns)
    assertEquals(1, placed.getValue("D").columns)
  }

  @Test
  fun aBlockPastMidnightRunsToTheEndOfTheDayAndAMarkerTakes30Minutes() {
    val placed = WeekLayout.place(listOf(entry(sunday, "22:00", "02:00", "Late"), entry(sunday, "20:00", null, "Quiz", WeekBlockKind.Marker)), 30)
    assertEquals(24 * 60, placed.first { it.entry.title == "Late" }.to)
    assertEquals(20 * 60 + 30, placed.first { it.entry.title == "Quiz" }.to)
  }

  @Test
  fun freeTimeIsBetweenBusyStretchesFrom8To10AndMarkersTakeNone() {
    val now = LocalDateTime(sunday.minus(1, DateTimeUnit.DAY), LocalTime(12, 0))
    val monday = sunday.days(1)
    val busy = listOf(entry(monday, "09:00", "10:00", "Class"), entry(monday, "10:10", "12:00", "Shift"), entry(monday, "15:00", null, "Reminder", WeekBlockKind.Marker))
    val plan = WeekLayout.build(sunday, busy, emptyList(), busy, now)
    // 8:00-9:00, then 10:00-10:10 is under 30 minutes, then 12:00-22:00.
    assertEquals(listOf(8 * 60 to 9 * 60, 12 * 60 to 22 * 60), plan.days[1].free.map { it.from to it.to })
  }

  @Test
  fun aFreeLabelMovesBelowAMarkerJustInsideItsGapAndIsLeftOutWithNoRoom() {
    // The class ends at 9:50 and the exam mark is at 10. The exam takes no free time, so the gap runs on from 9:50, and a
    // label at the top of the gap would be written over the exam ten minutes down.
    val now = LocalDateTime(sunday, LocalTime(0, 0))
    val friday = sunday.days(5)
    val entries = listOf(entry(friday, "09:00", "09:50", "CHEM 110", WeekBlockKind.Regular), entry(friday, "10:00", null, "Calculus midterm", WeekBlockKind.Marker))
    val day = WeekLayout.build(sunday, entries, emptyList(), entries, now).days[5]
    val gap = day.free.single { it.from == 9 * 60 + 50 }
    val drawn = day.blocks.map { it.from to it.to }
    val at = checkNotNull(WeekLayout.freeLabelAt(gap, drawn, 20))
    assertEquals(10 * 60 + 30, at)
    assertTrue(drawn.none { (from, to) -> from < at + 20 && at < to })

    // No room clear of the mark, or a gap too short for the label: no label.
    assertNull(WeekLayout.freeLabelAt(FreeGap(friday, 9 * 60 + 50, 10 * 60 + 40), listOf(10 * 60 to 10 * 60 + 30), 20))
    assertNull(WeekLayout.freeLabelAt(FreeGap(friday, 9 * 60, 9 * 60 + 15), emptyList(), 20))
    // A mark far enough down leaves the label at the top.
    assertEquals(9 * 60 + 50, WeekLayout.freeLabelAt(FreeGap(friday, 9 * 60 + 50, 12 * 60), listOf(10 * 60 + 10 to 10 * 60 + 40), 20))
  }

  @Test
  fun pastDaysGetNoFreeTimeAndTodayStartsFromNowRoundedUp() {
    val now = LocalDateTime(sunday.days(2), LocalTime(10, 7))
    val plan = WeekLayout.build(sunday, emptyList(), emptyList(), emptyList(), now)
    assertTrue(plan.days[0].free.isEmpty())
    assertTrue(plan.days[1].free.isEmpty())
    assertEquals(10 * 60 + 15, plan.days[2].free.single().from)
    assertEquals(8 * 60, plan.days[3].free.single().from)
    // A second past the quarter hour rounds up to the next one.
    val late = WeekLayout.build(sunday, emptyList(), emptyList(), emptyList(), LocalDateTime(sunday.days(2), LocalTime(10, 15, 1)))
    assertEquals(10 * 60 + 30, late.days[2].free.single().from)
  }

  @Test
  fun aHalfHourStartFloorsToItsHourAndAHalfHourEndCeils() {
    val now = LocalDateTime(sunday, LocalTime(12, 0))
    val plan = WeekLayout.build(sunday, listOf(entry(sunday, "07:30", "08:30", "Early"), entry(sunday.days(1), "21:30", "22:30", "Late")), emptyList(), emptyList(), now)
    assertEquals(7 to 23, plan.firstHour to plan.lastHour)
  }

  @Test
  fun theHoursWidenToFitEarlyAndLateBlocks() {
    val now = LocalDateTime(sunday, LocalTime(12, 0))
    val plan = WeekLayout.build(sunday, listOf(entry(sunday, "06:30", "07:30", "Run"), entry(sunday.days(1), "22:00", "23:15", "Late")), emptyList(), emptyList(), now)
    assertEquals(6, plan.firstHour)
    assertEquals(24, plan.lastHour)
    val plain = WeekLayout.build(sunday, emptyList(), emptyList(), emptyList(), now)
    assertEquals(8 to 22, plain.firstHour to plain.lastHour)
  }

  @Test
  fun typedItemsAreMarkersBlocksOrInTheStrip() {
    val day = sunday.days(2).toString()
    val reminder = ItemEntity(1, "Reminder", "Call the made-up office", dueDate = day, dueTime = "15:00")
    val event = ItemEntity(2, "Event", "Made-up party", dueDate = day, dueTime = "18:00")
    val lateEvent = ItemEntity(5, "Event", "Made-up late show", dueDate = day, dueTime = "23:30")
    val task = ItemEntity(3, "Task", "Made-up chore", dueDate = day, dueTime = "09:00")
    val undated = ItemEntity(4, "Task", "Someday")

    assertEquals(WeekBlockKind.Marker, WeekLayout.itemEntry(reminder)!!.kind)
    assertEquals(LocalTime(19, 0), WeekLayout.itemEntry(event)!!.end)
    // An hour from 11:30 PM goes round past midnight, so the day shows it to its end.
    assertEquals(LocalTime(0, 30), WeekLayout.itemEntry(lateEvent)!!.end)
    assertNull(WeekLayout.itemEntry(task))
    assertEquals(LocalTime(9, 0), WeekLayout.itemStrip(task)!!.time)
    assertNull(WeekLayout.itemStrip(undated))
    assertNull(WeekLayout.itemStrip(reminder))
  }

  private fun stored(id: Long, title: String, type: EventType, date: LocalDate, start: String?, minutes: Int = 60, endDate: LocalDate? = null): StoredOccurrence {
    val at = start?.let { LocalDateTime(date, LocalTime.parse(it)).toInstant(zone) }
    return StoredOccurrence(
      id = id, calendarId = 1, eventUid = "u$id", occurrence = "", title = title, group = null, allDay = start == null,
      start = at, end = at?.plus(minutes.minutes), date = date, endDate = endDate, location = null, repeats = false, type = type,
    )
  }

  @Test
  fun aWeeklyClassAShiftAndAnAllDayEventLandInTheirPlaces() {
    val calendar = CalendarInfo(1, "c1", "Personal", "calendar.example.com")
    val tuesday = sunday.days(2)
    val lecture = ScheduleEntry("9", "CS 101", EventType.Class, setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), LocalTime(9, 0), LocalTime(10, 15), place = "ABC 100")
    val shift = stored(10, "Opening", EventType.Shift, tuesday, "06:00", 8 * 60)
    val trip = stored(11, "Made-up trip", EventType.Event, sunday.days(4), null, endDate = sunday.days(7))
    val dentist = stored(12, "Dentist", EventType.Appointment, tuesday, "15:00")
    val paper = stored(13, "Paper 2", EventType.Deadline, tuesday, "23:59", 0)
    val occurrences = listOf(shift, trip, dentist, paper)

    val commitments = Commitments(listOf(lecture), occurrences.mapNotNull { it.toCommitment(calendar) }, zone, SharedFiles.rules)
    val blocks = WeekLayout.commitmentEntries((0 until 7).flatMap { commitments.on(sunday.days(it)) }, zone, occurrences.associateBy { it.id })
    val (events, strip) = WeekLayout.calendarEntries(occurrences, zone)

    val byTitle = (blocks + events).groupBy { it.title }
    assertEquals(listOf(sunday.days(1), sunday.days(3)), byTitle.getValue("CS 101").map { it.date })
    assertEquals(WeekBlockKind.Regular, byTitle.getValue("CS 101").first().kind)
    assertEquals("ABC 100", byTitle.getValue("CS 101").first().detail)
    assertEquals(9L, byTitle.getValue("CS 101").first().entryId)
    assertEquals(WeekBlockKind.Work, byTitle.getValue("Opening").single().kind)
    assertEquals(LocalTime(14, 0), byTitle.getValue("Opening").single().end)
    assertEquals(shift, byTitle.getValue("Opening").single().occurrence)
    assertEquals(WeekBlockKind.Event, byTitle.getValue("Dentist").single().kind)
    assertEquals(WeekBlockKind.Marker, byTitle.getValue("Paper 2").single().kind)
    // The trip is all-day Thursday to Saturday: one strip entry a day.
    assertEquals(listOf(sunday.days(4), sunday.days(5), sunday.days(6)), strip.map { it.date })
  }

  @Test
  fun anEventWithNoLengthTakesAnHourAndOnePastMidnightRunsToTheEndOfItsDay() {
    val day = sunday.days(3)
    val party = stored(20, "Made-up party", EventType.Event, day, "19:00", 0)
    val late = stored(21, "Made-up night out", EventType.Event, day, "23:00", 120)
    val (blocks, _) = WeekLayout.calendarEntries(listOf(party, late), zone)
    val byTitle = blocks.associateBy { it.title }
    assertEquals(LocalTime(20, 0), byTitle.getValue("Made-up party").end)
    assertEquals(LocalTime(0, 0), byTitle.getValue("Made-up night out").end)
  }

  @Test
  fun onAPhoneOneBlockShowsAndTheRestWaitInAMoreChip() {
    val day = LocalDate(2026, 12, 9)
    val placed =
      WeekLayout.place(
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
  fun titlesWrapOnlyAtSpaces() {
    val fits = { s: String -> s.length <= 5 }
    assertEquals(listOf("CHEM 110"), WeekLayout.wrapAtSpaces("CHEM 110", 1, fits))
    assertEquals(listOf("CHEM", "110"), WeekLayout.wrapAtSpaces("CHEM 110", 2, fits))
    assertEquals(listOf("a b", "Lecture", "hall now"), WeekLayout.wrapAtSpaces("a b Lecture hall now", 3, fits))
    assertEquals(listOf("Extraordinary"), WeekLayout.wrapAtSpaces("Extraordinary", 3, fits))
    assertEquals(emptyList(), WeekLayout.wrapAtSpaces("  ", 3, fits))
  }

  @Test
  fun aMoreChipSitsBelowATallBlockAndInARightSlotBesideAShortOne() {
    val day = LocalDate(2026, 12, 9)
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
