package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.calendar.CalendarReminder
import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.calendar.CommitmentSource
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.evening.BedtimeSettings
import io.github.dl4p1n.waypoint.evening.BedtimeTask
import io.github.dl4p1n.waypoint.evening.NotificationKind
import io.github.dl4p1n.waypoint.evening.PlannedNotification
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** To do's reminders and the evening's as the notifications a phone sets ahead, merged and held to 64. Made-up items. */
class PhoneNotificationsTest {
  private val now = LocalDateTime(2026, 12, 7, 12, 0)

  @Test
  fun each_reminder_is_set_at_its_time_with_its_buttons() {
    val dentist = ItemEntity(id = 1, kind = "Reminder", title = "Made-up dentist", dueDate = "2026-12-11", dueTime = "15:00")
    val exam = ItemEntity(id = 2, kind = "Exam", title = "Made-up exam", dueDate = "2026-12-09", dueTime = "10:00")
    val rows =
      listOf(
        ReminderEntity(id = 10, itemId = 2, remindAt = "2026-12-08T10:00:00"),
        ReminderEntity(id = 11, itemId = 2, remindAt = "2026-12-09T09:15:00"),
        ReminderEntity(id = 12, itemId = 1, remindAt = "2026-12-11T15:00:00", message = "Bring the card"),
        // Gone by already: settled where it went off.
        ReminderEntity(id = 13, itemId = 1, remindAt = "2026-12-07T09:00:00"),
      )
    val list = TodoNotifications.plan(rows, mapOf(1L to dentist, 2L to exam), now)
    assertEquals(listOf("todo:10", "todo:11", "todo:12"), list.map { it.id })
    assertEquals(LocalDateTime(2026, 12, 8, 10, 0), list[0].at)
    assertEquals(PhoneActions.TODO_PLAIN, list[0].category)
    assertEquals("Exam", list[0].subtitle)
    assertEquals("Due Wed, Dec 9 at 10:00 AM", list[0].body)
    assertEquals(PhoneActions.TODO_FINISHES, list[2].category)
    assertEquals("Bring the card", list[2].body)
    assertEquals(mapOf(PhoneActions.ITEM to "1", PhoneActions.REMINDER to "12", PhoneActions.PAGE to "Todo"), list[2].extras)
  }

  @Test
  fun one_that_keeps_reminding_is_set_again_and_again_until_done() {
    val laundry = ItemEntity(id = 3, kind = "Task", title = "Made-up laundry", repeatMinutes = 30)
    // Went off at 11:40 and wasn't answered: it keeps its rhythm, 12:10, 12:40...
    val list = TodoNotifications.plan(listOf(ReminderEntity(id = 20, itemId = 3, remindAt = "2026-12-07T11:40:00")), mapOf(3L to laundry), now)
    assertEquals(TodoNotifications.REPEATS_AHEAD, list.size)
    assertEquals(LocalDateTime(2026, 12, 7, 12, 10), list.first().at)
    assertEquals(LocalDateTime(2026, 12, 7, 14, 40), list.last().at)
    // Numbered by rhythm steps from 11:40, so 12:10 is the first return and keeps that id on every refill.
    assertEquals(listOf("todo:20:1", "todo:20:2"), list.take(2).map { it.id })
    assertEquals(listOf("todo:20:1", "todo:20:2"), TodoNotifications.plan(listOf(ReminderEntity(id = 20, itemId = 3, remindAt = "2026-12-07T11:40:00")), mapOf(3L to laundry), now.plusMinutes(5)).take(2).map { it.id })
    assertEquals(PhoneActions.TODO_FINISHES, list.first().category)
    assertEquals(30, TodoNotifications.notNowMinutes(laundry))
    // Its follow-up keeps Not now: coming back is what it's for.
    assertEquals(PhoneActions.TODO_FINISHES, TodoNotifications.plan(listOf(ReminderEntity(id = 23, itemId = 3, remindAt = "2026-12-07T13:00:00", followUp = true)), mapOf(3L to laundry), now).first().category)
    // A dose is planned apart (DoseNotifications), one that no longer repeats is a plain reminder, and done items get nothing.
    val dose = ItemEntity(id = 4, kind = "Reminder", title = "Made-up pill", dose = true, recurrence = "Day/1/")
    val plain = ItemEntity(id = 6, kind = "Reminder", title = "Made-up tea", dose = true)
    val done = ItemEntity(id = 5, kind = "Task", title = "Made-up done", done = true)
    val more =
      TodoNotifications.plan(
        listOf(ReminderEntity(id = 21, itemId = 4, remindAt = "2026-12-07T20:00:00"), ReminderEntity(id = 22, itemId = 5, remindAt = "2026-12-07T20:00:00"), ReminderEntity(id = 24, itemId = 6, remindAt = "2026-12-07T20:00:00")),
        mapOf(4L to dose, 5L to done, 6L to plain),
        now,
      )
    assertEquals(listOf("todo:24"), more.map { it.id })
    assertEquals(PhoneActions.TODO_FINISHES, more.single().category)
  }

  @Test
  fun a_dose_is_set_for_the_days_ahead_with_took_it_not_now_and_skip() {
    val dose = ItemEntity(id = 4, kind = "Reminder", title = "Made-up pill", dueDate = "2026-12-07", dueTime = "20:00", dose = true, recurrence = "Day/1/")
    val rows =
      listOf(
        ReminderEntity(id = 21, itemId = 4, remindAt = "2026-12-07T20:00:00"),
        // The one Not now brought back.
        ReminderEntity(id = 22, itemId = 4, remindAt = "2026-12-07T20:10:00", followUp = true, dueOn = "2026-12-07"),
      )
    val list = DoseNotifications.plan(listOf(dose), rows, now)
    // Nothing wakes the iPhone at midnight, so the next week's are there already.
    assertEquals(9, list.size)
    assertEquals("dose:4@2026-12-07/2026-12-07T20:00:00", list[0].id)
    assertEquals(PhoneActions.DOSE, list[0].category)
    assertEquals(PhoneActions.DOSE_ONCE, list[1].category)
    assertEquals("true", list[1].extras[PhoneActions.FOLLOW_UP])
    assertEquals("dose:4@2026-12-08/2026-12-08T20:00:00", list[2].id)
    assertEquals("Due Tue, Dec 8 at 8:00 PM", list[2].body)
    assertEquals(mapOf(PhoneActions.ITEM to "4", PhoneActions.DAY to "2026-12-08", PhoneActions.PAGE to "Todo"), list[2].extras)
    assertEquals("dose:4@2026-12-14/2026-12-14T20:00:00", list.last().id)

    val categories = PhoneActions.categories(BedtimeSettings())
    assertEquals(listOf("Took it", "Not now", "Skip"), categories.single { it.id == PhoneActions.DOSE }.actions.map { it.title })
    assertEquals(listOf("Took it", "Skip"), categories.single { it.id == PhoneActions.DOSE_ONCE }.actions.map { it.title })

    assertEquals(DoseCard(4, LocalDate(2026, 12, 8), LocalDateTime(2026, 12, 8, 20, 0)), DoseNotifications.cardOf(list[2].id))
    assertNull(DoseNotifications.cardOf("todo:21"))
    assertNull(DoseNotifications.cardOf("dose:x@y"))
  }

  @Test
  fun the_evening_stages_get_their_buttons() {
    val morning = LocalDate(2026, 12, 8)
    val bed = EveningPhoneNotifications.of(PlannedNotification("bedtime:2026-12-08:Bed", now, "Bedtime", "Time to head to bed for work.", NotificationKind.Stage, BedtimeTask.Bed, morning))
    assertEquals(PhoneActions.BEDTIME_BED, bed.category)
    assertEquals("2026-12-08", bed.extras[PhoneActions.MORNING])
    assertEquals("Bedtime", bed.extras[PhoneActions.PAGE])
    val step =
      EveningPhoneNotifications.of(
        PlannedNotification("bedtime:2026-12-08:EveningStep", now, "Time for stretch", "", NotificationKind.Stage, BedtimeTask.EveningStep, morning, step = "Stretch")
      )
    assertEquals(PhoneActions.bedtimeStep(BedtimeTask.EveningStep), step.category)
    assertEquals("Stretch", step.extras[PhoneActions.STEP])
    // Asks for a spot until one is saved tonight; the button opens the app on the form.
    val spot =
      EveningPhoneNotifications.of(
        PlannedNotification("bedtime:2026-12-08:SaveSpot", now, "Save your spot", "", NotificationKind.Stage, BedtimeTask.SaveSpot, morning, saveSpot = true)
      )
    assertEquals(PhoneActions.BEDTIME_SPOT, spot.category)
    val briefing = EveningPhoneNotifications.of(PlannedNotification("briefing:2026-12-08", now, "Today", "Nothing on the schedule today.", NotificationKind.Briefing))
    assertNull(briefing.category)
    assertEquals("Home", briefing.extras[PhoneActions.PAGE])

    val categories = PhoneActions.categories(BedtimeSettings(eveningStepName = "Stretch"))
    assertEquals(listOf("Done: Stretch", "Skip tonight"), categories.single { it.id == step.category }.actions.map { it.title })
    val spotButtons = categories.single { it.id == PhoneActions.BEDTIME_SPOT }.actions
    assertEquals(listOf("Save my spot", "Skip tonight"), spotButtons.map { it.title })
    assertEquals(listOf(true, false), spotButtons.map { it.opensApp })
    assertEquals(listOf("Done", "Not now"), categories.single { it.id == PhoneActions.TODO_FINISHES }.actions.map { it.title })
  }

  @Test
  fun the_list_is_held_to_64_with_a_note_in_the_last_place() {
    fun at(minutes: Int) = now.plusMinutes(minutes.toLong())
    val todo = (0 until 50).map { PhoneNotification("todo:$it", at(it * 10), "Made-up $it", "", PhoneKind.Todo) }
    val evening = (0 until 20).map { PhoneNotification("bedtime:$it", at(it * 10 + 5), "Made-up stage $it", "", PhoneKind.Evening) }
    val merged = NotificationSchedule.merge(todo, evening)
    assertEquals(NotificationSchedule.MAX_PENDING, merged.size)
    assertTrue(merged.zipWithNext().all { (a, b) -> a.at <= b.at })
    val last = merged.last()
    assertEquals(NotificationSchedule.MORE_ID, last.id)
    assertEquals("Open Waypoint to keep reminders coming.", last.body)
    // A minute after the last one kept, so before the first one left out, 5 minutes after it.
    assertEquals(merged[62].at.plusMinutes(1), last.at)
    // A short list is kept whole, with no note.
    assertEquals(todo.take(3).map { it.id }, NotificationSchedule.merge(todo.take(3), emptyList()).map { it.id })
  }

  @Test
  fun a_time_the_clocks_skip_fires_just_after_the_change_and_others_stay_put() {
    val denver = kotlinx.datetime.TimeZone.of("America/Denver")
    // Mar 14 2027: 2:00 AM jumps to 3:00 AM.
    assertEquals(LocalDateTime(2027, 3, 14, 3, 30), PhoneTimes.firesAt(LocalDateTime(2027, 3, 14, 2, 30), denver))
    assertEquals(LocalDateTime(2027, 3, 14, 3, 0), PhoneTimes.firesAt(LocalDateTime(2027, 3, 14, 2, 0), denver))
    assertEquals(LocalDateTime(2027, 3, 14, 1, 59), PhoneTimes.firesAt(LocalDateTime(2027, 3, 14, 1, 59), denver))
    // Nov 7 2027: 1:30 AM happens twice; it stays 1:30.
    assertEquals(LocalDateTime(2027, 11, 7, 1, 30), PhoneTimes.firesAt(LocalDateTime(2027, 11, 7, 1, 30), denver))
    assertEquals(LocalDateTime(2026, 12, 8, 9, 0), PhoneTimes.firesAt(LocalDateTime(2026, 12, 8, 9, 0), denver))
  }

  @Test
  fun calendar_reminders_and_time_to_leave_go_off_at_their_moment_and_to_do_floats() {
    val chicago = kotlinx.datetime.TimeZone.of("America/Chicago")
    // Nov 1 2026: 1:30 AM happens twice in Chicago, at 6:30 and 7:30 UTC.
    val first = kotlin.time.Instant.parse("2026-11-01T06:30:00Z")
    val second = kotlin.time.Instant.parse("2026-11-01T07:30:00Z")
    val until = kotlin.time.Instant.parse("2026-11-01T09:00:00Z")
    val reminders =
      listOf(
        CalendarReminder(1, "made-up/a", first, until, "Made-up early class", "Starts at 2:00 AM", gotIt = false),
        CalendarReminder(2, "made-up/b", second, until, "Made-up later class", "Starts at 2:00 AM", gotIt = false),
      )
    val planned = CalendarPhoneNotifications.plan(reminders, LocalDateTime(2026, 10, 31, 12, 0), chicago)
    assertEquals(listOf(first, second), planned.map { it.exact })
    // The same wall time twice, but two moments an hour apart.
    assertEquals(listOf(LocalDateTime(2026, 11, 1, 1, 30), LocalDateTime(2026, 11, 1, 1, 30)), planned.map { it.at })
    assertEquals(
      listOf(PhoneTrigger(LocalDateTime(2026, 11, 1, 6, 30), utc = true), PhoneTrigger(LocalDateTime(2026, 11, 1, 7, 30), utc = true)),
      planned.map { PhoneTimes.trigger(it, chicago) },
    )
    // Set in Chicago, the phone flies to Denver: the trigger is the same moment.
    assertEquals(PhoneTimes.trigger(planned[0], chicago), PhoneTimes.trigger(planned[0], kotlinx.datetime.TimeZone.of("America/Denver")))

    val start = kotlin.time.Instant.parse("2026-12-08T16:00:00Z")
    val class101 = Commitment(start, start + kotlin.time.Duration.parse("1h"), "CS 101", EventType.Class, CommitmentSource.Regular, "1", travelMinutes = 20, leaveAlerts = true)
    val leave = LeavePhoneNotifications.plan(listOf(class101), LocalDateTime(2026, 12, 8, 6, 0), chicago)
    assertEquals(listOf(kotlin.time.Instant.parse("2026-12-08T15:25:00Z"), kotlin.time.Instant.parse("2026-12-08T15:40:00Z")), leave.map { it.exact })
    assertTrue(leave.all { PhoneTimes.trigger(it, chicago).utc })

    // To do's 9:00 stays 9:00 wherever the phone is.
    val item = ItemEntity(id = 1, kind = "Reminder", title = "Made-up call")
    val todo = TodoNotifications.plan(listOf(ReminderEntity(id = 3, itemId = 1, remindAt = "2026-12-08T09:00:00")), mapOf(1L to item), LocalDateTime(2026, 12, 8, 6, 0)).single()
    assertNull(todo.exact)
    assertEquals(PhoneTrigger(LocalDateTime(2026, 12, 8, 9, 0), utc = false), PhoneTimes.trigger(todo, chicago))
  }

  @Test
  fun not_now_on_a_plain_reminder_brings_it_back_once_with_no_not_now() {
    val call = ItemEntity(id = 6, kind = "Reminder", title = "Made-up call")
    val talk = ItemEntity(id = 7, kind = "Event", title = "Made-up talk")
    assertEquals(10, TodoNotifications.notNowMinutes(call))
    val back =
      TodoNotifications.plan(
        listOf(ReminderEntity(id = 30, itemId = 6, remindAt = "2026-12-07T12:10:00", followUp = true), ReminderEntity(id = 31, itemId = 7, remindAt = "2026-12-07T12:10:00", followUp = true)),
        mapOf(6L to call, 7L to talk),
        now,
      )
    assertEquals(listOf(PhoneActions.TODO_ONCE, PhoneActions.TODO_PLAIN_ONCE), back.map { it.category })
    val categories = PhoneActions.categories(BedtimeSettings()).associateBy { it.id }
    assertEquals(listOf(PhoneActions.TODO_DONE), categories.getValue(PhoneActions.TODO_ONCE).actions.map { it.id })
    assertEquals(listOf(PhoneActions.TODO_GOT_IT), categories.getValue(PhoneActions.TODO_PLAIN_ONCE).actions.map { it.id })
  }
}
