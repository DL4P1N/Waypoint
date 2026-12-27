package io.github.dl4p1n.waypoint.todo

import io.github.dl4p1n.waypoint.calendar.CalendarTodoRow
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.look.Accent
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.look.Look
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

/** The iPhone widget's snapshot: To do's open rows in order, their marks, the picked colours, and the JSON names. */
class WidgetSnapshotTest {
  // A Tuesday.
  private val today = LocalDate(2026, 12, 8)

  private fun item(id: Long, title: String, kind: ItemKind = ItemKind.Task, due: String? = null, time: String? = null, done: Boolean = false, body: String? = null, recurrence: String? = null) =
    ItemEntity(id = id, kind = kind.name, title = title, dueDate = due, dueTime = time, done = done, doneAt = if (done) "2026-12-08T08:00:00" else null, body = body, recurrence = recurrence)

  @Test
  fun listsOpenRowsInToDoOrderWithTheirMarks() {
    val items =
      listOf(
        item(1, "Water the made-up fern"),
        item(2, "Lab report", ItemKind.Deadline, due = "2026-12-08"),
        item(3, "Made-up lecture", ItemKind.Event, due = "2026-12-08", time = "09:00"),
        item(4, "Return the library book", due = "2026-12-01"),
        item(5, "Chemistry exam", ItemKind.Exam, due = "2026-12-10", time = "13:30"),
        item(6, "Oat milk", ItemKind.Shopping),
        item(7, "Finished thing", due = "2026-12-08", done = true),
      )
    val snapshot = WidgetSnapshot.of(items, today, Look())
    assertEquals("2026-12-08", snapshot.today)
    assertEquals(listOf("Return the library book", "Made-up lecture", "Lab report", "Chemistry exam", "Water the made-up fern"), snapshot.rows.map { it.title })
    assertEquals(listOf("Overdue", "Today", "Today", "Thursday", "No date"), snapshot.rows.map { it.day })
    assertEquals(listOf(WidgetSnapshot.MARK_OVERDUE, null, WidgetSnapshot.MARK_TODAY, WidgetSnapshot.MARK_SOON, null), snapshot.rows.map { it.mark })
    assertEquals("9:00 AM", snapshot.rows[1].time)
    assertEquals("1:30 PM", snapshot.rows[3].time)
    assertNull(snapshot.rows[4].due)
    assertEquals("2026-12-01", snapshot.rows[0].due)
    assertEquals(0, snapshot.more)
    assertEquals("Return the library book, Overdue", snapshot.rows[0].spoken)
    assertEquals("Chemistry exam, Thursday, 1:30 PM, Exam in the next 3 days", snapshot.rows[3].spoken)
  }

  @Test
  fun keepsAtMostFiveAndCountsTheRest() {
    val items = (1L..8L).map { item(it, "Made-up task $it", due = "2026-12-09") }
    val snapshot = WidgetSnapshot.of(items, today, Look())
    assertEquals(WidgetSnapshot.MAX_ROWS, snapshot.rows.size)
    assertEquals(3, snapshot.more)
  }

  @Test
  fun emptyWhenNothingIsOpen() {
    val snapshot = WidgetSnapshot.of(listOf(item(1, "Done", due = "2026-12-08", done = true)), today, Look())
    assertTrue(snapshot.rows.isEmpty())
    assertEquals(WidgetSnapshot.EMPTY, snapshot.empty)
  }

  @Test
  fun colorsFollowThePickedLook() {
    val black = WidgetColors.of(Look())
    assertEquals("#000000", black.background)
    assertEquals("#FFFFFF", black.text)
    assertEquals("#FF7A70", black.urgent)
    assertTrue(black.dark)
    val sepia = WidgetColors.of(Look(Backgrounds.Sepia, Accent.Amber))
    assertEquals("#F5EEDC", sepia.background)
    assertEquals("#A8231B", sepia.urgent)
    assertFalse(sepia.dark)
    // Mono turns the red into the words colour, as on the page.
    assertEquals("#111111", WidgetColors.of(Look(Backgrounds.Light, Accent.Mono)).urgent)
  }

  @Test
  fun jsonHasTheNamesTheWidgetReadsAndNoNotes() {
    val snapshot = WidgetSnapshot.of(listOf(item(1, "Made-up essay", ItemKind.Deadline, due = "2026-12-08", body = "private words")), today, Look())
    val json = snapshot.toJson()
    for (name in listOf("\"version\":1", "\"today\":\"2026-12-08\"", "\"title\":\"Up next\"", "\"background\":\"#000000\"", "\"mark\":\"today\"", "\"day\":\"Today\"", "\"more\":0")) {
      assertTrue(json.contains(name), "$name in $json")
    }
    assertFalse(json.contains("private words"))
    assertEquals(snapshot, WidgetSnapshot.fromJson(json))
  }

  @Test
  fun eachRowSaysHowItReadsOnTheDaysToComeAsToDoWould() {
    val items =
      listOf(
        item(1, "Lab report", ItemKind.Deadline, due = "2026-12-09"),
        item(2, "Made-up lecture", ItemKind.Event, due = "2026-12-09", time = "09:00"),
        item(3, "Water the made-up fern", due = "2026-12-10", recurrence = "Weekly"),
        item(4, "Chemistry exam", ItemKind.Exam, due = "2026-12-12"),
        item(5, "Return the library book", due = "2026-12-01"),
      )
    val rows = WidgetSnapshot.of(items, today, Look()).rows.associateBy { it.title }

    val report = rows.getValue("Lab report")
    assertNull(report.tomorrow, "Already tomorrow")
    assertEquals(WidgetRowLater("Today", WidgetSnapshot.MARK_TODAY, "Lab report, Today, Due today"), report.dueDay)
    assertEquals(WidgetRowLater("Overdue", WidgetSnapshot.MARK_OVERDUE, "Lab report, Overdue"), report.pastDue)

    // An event has no today bar, and its time is still said once it's overdue.
    val lecture = rows.getValue("Made-up lecture")
    assertEquals(WidgetRowLater("Today", null, "Made-up lecture, Today, 9:00 AM"), lecture.dueDay)
    assertEquals(WidgetRowLater("Overdue", WidgetSnapshot.MARK_OVERDUE, "Made-up lecture, 9:00 AM, Overdue"), lecture.pastDue)

    // A repeating task gets no today bar.
    val fern = rows.getValue("Water the made-up fern")
    assertEquals(WidgetRowLater("Tomorrow", null, "Water the made-up fern, Tomorrow"), fern.tomorrow)
    assertEquals(WidgetRowLater("Today", null, "Water the made-up fern, Today"), fern.dueDay)

    // An exam is soon the day before, and due today on the day.
    val exam = rows.getValue("Chemistry exam")
    assertEquals(WidgetRowLater("Tomorrow", WidgetSnapshot.MARK_SOON, "Chemistry exam, Tomorrow, Exam in the next 3 days"), exam.tomorrow)
    assertEquals(WidgetRowLater("Today", WidgetSnapshot.MARK_TODAY, "Chemistry exam, Today, Due today"), exam.dueDay)

    // Overdue already: nothing more to say.
    val book = rows.getValue("Return the library book")
    assertNull(book.tomorrow)
    assertNull(book.dueDay)
    assertNull(book.pastDue)
  }

  @Test
  fun anOlderSnapshotWithoutTheLaterDaysStillReads() {
    val old =
      """{"version":1,"today":"2026-12-08","title":"Up next","colors":{"background":"#000000","text":"#FFFFFF","secondaryText":"#B8B8B8","rule":"#2A2A2A","urgent":"#FF7A70","soon":"#FFFFFF","dark":true},"rows":[{"title":"Made-up essay","day":"Today","time":null,"due":"2026-12-08","mark":"today","spoken":"Made-up essay, Today, Due today"}],"more":0,"empty":"Nothing up next."}"""
    val row = WidgetSnapshot.fromJson(old).rows.single()
    assertNull(row.dueDay)
    assertNull(row.pastDue)
    val json = WidgetSnapshot.of(listOf(item(1, "Made-up essay", ItemKind.Deadline, due = "2026-12-09")), today, Look()).toJson()
    for (name in listOf("\"dueDay\":{\"day\":\"Today\",\"mark\":\"today\"", "\"pastDue\":{\"day\":\"Overdue\"", "\"tomorrow\":null")) assertTrue(json.contains(name), "$name in $json")
  }

  @Test
  fun aCalendarEventLeavesAfterItsLastDayAndADeadlineTurnsOverdue() {
    fun event(id: Long, title: String, kind: ItemKind, type: String, date: LocalDate, lastDay: LocalDate = date) =
      CalendarTodoRow(id, kind, title, date, null, null, done = false, typeName = type, calendarId = 1, course = null, lastDay = lastDay)
    val events =
      listOf(
        event(1, "Made-up fair", ItemKind.Event, "Event", today, LocalDate(2026, 12, 10)),
        event(2, "Dentist", ItemKind.Event, "Appointment", LocalDate(2026, 12, 9)),
        event(3, "Paper 2", ItemKind.Deadline, "Deadline", today, LocalDate(2026, 12, 9)),
        event(4, "Handed in", ItemKind.Deadline, "Deadline", today).copy(done = true),
      )
    val rows = WidgetSnapshot.of(listOf(item(5, "Laundry", due = "2026-12-08")), today, Look(), events).rows.associateBy { it.title }
    assertEquals(setOf("Made-up fair", "Dentist", "Paper 2", "Laundry"), rows.keys)

    // Today until Thursday, then gone.
    val fair = rows.getValue("Made-up fair")
    assertEquals(listOf<Any?>("Today", "2026-12-10", true, null), listOf(fair.day, fair.lastDay, fair.leaves, fair.pastDue))
    val dentist = rows.getValue("Dentist")
    assertEquals(listOf<Any?>("Tomorrow", null, true, null), listOf(dentist.day, dentist.lastDay, dentist.leaves, dentist.pastDue))
    assertEquals(WidgetRowLater("Today", null, "Dentist, Today"), dentist.dueDay)
    // A deadline stays until it's done, overdue once its last day is over.
    val paper = rows.getValue("Paper 2")
    assertEquals(listOf<Any?>("2026-12-09", false), listOf(paper.lastDay, paper.leaves))
    assertEquals(WidgetRowLater("Overdue", WidgetSnapshot.MARK_OVERDUE, "Paper 2, Overdue"), paper.pastDue)
    assertFalse(rows.getValue("Laundry").leaves)
  }

  @Test
  fun aRowCarriesItsIdAndACheckOnTheWidgetFinishesOnlyOpenRowsItNames() {
    val rows = listOf(item(7, "Laundry"), item(8, "Essay", done = true), item(9, "Dishes"))
    assertEquals(listOf<Long?>(7, 9), WidgetSnapshot.of(rows, LocalDate(2026, 12, 8), Look()).rows.map { it.id })
    assertEquals(listOf(7L), WidgetChecks.toFinish(listOf("7", "8", "12", ".DS_Store", "9x"), rows).map { it.id })
    assertEquals(emptyList(), WidgetChecks.toFinish(emptyList(), rows))
  }

  @Test
  fun sharedTextBecomesAOneLineTitleOldestFirst() {
    assertEquals(listOf("1700000000000-a.txt", "1700000000500-b.txt"), SharedIn.order(listOf("1700000000500-b.txt", ".DS_Store", "1700000000000-a.txt")))
    assertEquals("Made-up article https://example.com/a", SharedIn.title("  Made-up article\n\nhttps://example.com/a "))
    assertNull(SharedIn.title(" \n "))
    assertNull(SharedIn.title(null))
    val long = SharedIn.title("word ".repeat(200))!!
    assertTrue(long.length <= SharedIn.MAX_TITLE && long.endsWith("…"))
    assertEquals("Added to To do from sharing.", SharedIn.added(1))
  }
}
