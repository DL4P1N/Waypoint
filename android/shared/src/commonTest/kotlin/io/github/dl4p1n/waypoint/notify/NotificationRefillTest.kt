package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.evening.BedtimeRoutine
import io.github.dl4p1n.waypoint.evening.BedtimeTask
import io.github.dl4p1n.waypoint.evening.EveningLocal
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/**
 * Setting the phone's notifications ahead, on the shared database as the iPhone opens it, with a stand-in for the
 * iPhone's notification center. Made-up hours from home (no commute) and a made-up reminder. Dec 7 2026 is a Monday;
 * the Tuesday shift at 8:00 puts bed at 11:15 PM on Monday.
 */
class NotificationRefillTest {
  // After the morning briefing's hours (until 2 PM), so nothing is due when the tests start.
  private var now = LocalDateTime(2026, 12, 7, 14, 30)
  private val morning = LocalDate(2026, 12, 8)

  @Test
  fun nothing_is_set_until_notifications_are_allowed_then_everything_is() = withRefill { db, center, refill, _ ->
    val dentist = fill(db)
    val before = refill.refill()
    assertEquals(NotificationAccess.NotAsked, before.access)
    // The reminder, seven stages and two briefings, planned but not set.
    assertEquals(1, before.todo)
    assertEquals(9, before.evening)
    assertEquals(0, before.set)
    assertTrue(center.pending.isEmpty())

    center.access = NotificationAccess.Allowed
    val after = refill.refill()
    assertEquals(10, after.set)
    assertEquals(10, after.pending)
    val row = db.reminders().forItem(dentist).single()
    assertEquals("todo:${row.id}", center.pending().first())
    assertEquals(LocalDateTime(2026, 12, 7, 15, 0), center.pending.getValue("todo:${row.id}").at)
    assertTrue(center.categories.any { it.id == PhoneActions.BEDTIME_BED })
    // Set again, the same ids replace the ones there: nothing doubles.
    assertEquals(10, refill.refill().pending)
  }

  @Test
  fun a_summary_due_while_notifications_are_off_is_not_used_up() = withRefill { db, center, refill, store ->
    fill(db)
    // Nine in the morning: the briefing is due, but nothing may show.
    now = LocalDateTime(2026, 12, 7, 9, 0)
    center.access = NotificationAccess.Denied
    assertEquals(0, refill.refill().shownNow)
    assertEquals(null, store.local.lastBriefing)

    now = LocalDateTime(2026, 12, 7, 9, 30)
    center.access = NotificationAccess.Allowed
    assertEquals(1, refill.refill().shownNow)
    assertEquals(listOf("briefing:2026-12-07"), center.shown.map { it.id })
  }

  @Test
  fun what_was_set_ahead_and_came_due_while_notifications_were_off_was_not_sent() = withRefill { db, center, refill, store ->
    fill(db)
    now = LocalDateTime(2026, 12, 7, 20, 0)
    center.access = NotificationAccess.Allowed
    refill.refill()
    center.access = NotificationAccess.Denied
    refill.refill()

    // Tomorrow's briefing came at its time with nothing shown: the phone only drops it.
    now = LocalDateTime(2026, 12, 8, 9, 0)
    center.pending.clear()
    refill.refill()
    assertEquals(null, store.local.lastBriefing)
    center.access = NotificationAccess.Allowed
    refill.refill()
    assertTrue("briefing:2026-12-08" in center.shown.map { it.id })
  }

  @Test
  fun reminders_missed_while_notifications_were_off_come_back_as_a_few_cards_and_one_note() = withRefill { db, center, refill, _ ->
    suspend fun remind(title: String, time: String, day: String = "2026-12-07", repeat: Int? = null): Long {
      val item = db.items().insert(ItemEntity(kind = "Reminder", title = title, dueDate = day, dueTime = time, repeatMinutes = repeat))
      return db.reminders().insert(ReminderEntity(itemId = item, remindAt = "${day}T$time:00"))
    }
    // Came before they were seen to be off, so it was shown then.
    remind("Made-up early call", "14:00")
    val old = remind("Made-up letter", "15:00")
    val recent = remind("Made-up errand", "18:30")
    // One that keeps reminding comes again by itself.
    remind("Made-up stretch", "15:30", repeat = 30)
    val pill = pill(db)
    val done = remind("Made-up done thing", "18:40")
    val later = remind("Made-up later", "21:30")
    center.access = NotificationAccess.Denied
    refill.refill()
    db.items().find(db.reminders().find(done)!!.itemId)!!.let { db.items().update(it.copy(done = true)) }

    now = LocalDateTime(2026, 12, 7, 20, 10)
    assertEquals(0, refill.refill().shownNow)
    center.access = NotificationAccess.Allowed
    refill.refill()
    assertEquals(listOf("todo:$recent", card(pill, "07"), MissedReminders.ID), center.shown.filter { it.kind == PhoneKind.Todo }.map { it.id })
    assertEquals("1 reminder came while notifications were off", center.shown.last().title)
    assertEquals("Made-up letter. See To do.", center.shown.last().body)
    assertTrue("todo:$later" in center.pending)
    assertTrue(center.shown.none { it.id == "todo:$old" })

    // Once only.
    now = LocalDateTime(2026, 12, 7, 20, 20)
    refill.refill()
    assertEquals(3, center.shown.count { it.kind == PhoneKind.Todo })
  }

  @Test
  fun a_reminder_going_off_while_the_list_is_set_again_still_goes_off_once() = withRefill { db, center, refill, _ ->
    val row = db.reminders().forItem(fill(db)).single()
    center.access = NotificationAccess.Allowed
    refill.refill()
    // A refill starts the second before its time, and gets to it the second after.
    now = LocalDateTime(2026, 12, 7, 14, 59, 59)
    center.whenCategoriesSet = { now = LocalDateTime(2026, 12, 7, 15, 0, 1); center.tick() }
    refill.refill()
    center.whenCategoriesSet = {}
    assertEquals(1, center.delivered.count { it == "todo:${row.id}" })
    assertTrue("todo:${row.id}" !in center.pending)
    refill.refill()
    assertEquals(1, center.delivered.count { it == "todo:${row.id}" })
  }

  @Test
  fun a_reminder_whose_time_comes_before_it_could_be_set_is_shown() = withRefill { db, center, refill, _ ->
    val row = db.reminders().forItem(fill(db)).single()
    center.access = NotificationAccess.Allowed
    now = LocalDateTime(2026, 12, 7, 14, 59, 59)
    center.whenCategoriesSet = { now = LocalDateTime(2026, 12, 7, 15, 0, 1) }
    refill.refill()
    assertEquals(1, center.shown.count { it.id == "todo:${row.id}" })
  }

  @Test
  fun what_went_out_is_not_sent_again() = withRefill { db, center, refill, store ->
    fill(db)
    center.access = NotificationAccess.Allowed
    refill.refill()

    // The heads-up went out at 9:45 and is still in the phone's list.
    now = LocalDateTime(2026, 12, 7, 21, 50)
    assertEquals(0, refill.refill().shownNow)
    assertTrue("bedtime:$morning:HeadsUp" in center.delivered)
    assertTrue(store.local.wasSent(morning, BedtimeTask.HeadsUp))

    // The evening step went out at 10:00 and was swiped away: past, and no longer waiting, so it was sent.
    now = LocalDateTime(2026, 12, 7, 22, 5)
    center.tick()
    center.delivered.clear()
    assertEquals(0, refill.refill().shownNow)
    assertTrue(store.local.wasSent(morning, BedtimeTask.EveningStep))
    assertTrue(center.shown.isEmpty())
    assertEquals(5, center.pending().count { it.startsWith("bedtime:") })
  }

  @Test
  fun what_is_due_now_and_was_never_set_is_shown_at_once() = withRefill { db, center, refill, _ ->
    fill(db)
    center.access = NotificationAccess.Allowed
    // Allowed only now, during the wind-down: the latest stage due goes out straight away, once.
    now = LocalDateTime(2026, 12, 7, 22, 31)
    assertEquals(1, refill.refill().shownNow)
    assertEquals("bedtime:$morning:Routine", center.shown.single().id)
    assertEquals(PhoneActions.BEDTIME, center.shown.single().category)
    // Its buttons were there before it went out.
    assertTrue(PhoneActions.BEDTIME in center.categoriesWhenShown.single())
    assertEquals(0, refill.refill().shownNow)
  }

  @Test
  fun the_buttons_do_what_android_does() = withRefill { db, center, refill, store ->
    val dentist = fill(db)
    center.access = NotificationAccess.Allowed
    refill.refill()

    // Not now on the reminder: back once, in 10 minutes, under the same id, as the follow-up with no Not now.
    now = LocalDateTime(2026, 12, 7, 15, 0)
    val row = db.reminders().forItem(dentist).single()
    center.tick()
    assertEquals("Back in 10 minutes: Made-up dentist", refill.answer(PhoneActions.TODO_NOT_NOW, "todo:${row.id}", mapOf(PhoneActions.ITEM to "$dentist", PhoneActions.REMINDER to "${row.id}")))
    assertEquals(LocalDateTime(2026, 12, 7, 15, 10), center.pending.getValue("todo:${row.id}").at)
    assertTrue(db.reminders().forItem(dentist).single().followUp)
    assertEquals(PhoneActions.TODO_ONCE, center.pending.getValue("todo:${row.id}").category)
    assertTrue(center.categories.single { it.id == PhoneActions.TODO_ONCE }.actions.none { it.id == PhoneActions.TODO_NOT_NOW })

    // Done on it: To do's Done, and nothing more is set for it.
    assertEquals("Done: Made-up dentist", refill.answer(PhoneActions.TODO_DONE, "todo:${row.id}", mapOf(PhoneActions.ITEM to "$dentist")))
    assertTrue(db.items().find(dentist)!!.done)
    assertTrue(center.pending.keys.none { it.startsWith("todo:") })

    // Done: <step> checks it off tonight's list.
    now = LocalDateTime(2026, 12, 7, 22, 0)
    refill.answer(PhoneActions.BEDTIME_DONE, "bedtime:$morning:EveningStep", mapOf(PhoneActions.MORNING to "$morning", PhoneActions.STEP to "Evening step"))
    assertEquals(setOf("Evening step"), store.marks(morning))

    // Not now on the bedtime stage comes back once, and an old snooze still in the list doesn't cancel it.
    now = LocalDateTime(2026, 12, 7, 23, 16)
    assertEquals("Bedtime reminder back in 15 minutes.", refill.answer(PhoneActions.BEDTIME_NOT_NOW, "bedtime:$morning:Bed", mapOf(PhoneActions.MORNING to "$morning")))
    center.delivered += "bedtime:snooze"
    refill.refill()
    assertNotNull(store.local.snoozedUntil)
    assertEquals(LocalDateTime(2026, 12, 7, 23, 31), center.pending.getValue("bedtime:snooze").at)

    // Skip tonight: nothing more tonight.
    assertEquals(BedtimeRoutine.SKIPPED, refill.answer(PhoneActions.BEDTIME_SKIP, "bedtime:snooze", mapOf(PhoneActions.MORNING to "$morning")))
    assertTrue(center.pending.keys.none { it.startsWith("bedtime:") })
  }

  @Test
  fun a_long_list_ends_with_a_note_to_open_waypoint() = withRefill { db, center, refill, _ ->
    fill(db)
    val chores = db.items().insert(ItemEntity(kind = "Task", title = "Made-up chores", repeatMinutes = 5))
    for (hour in 13..23) db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T$hour:00:00"))
    center.access = NotificationAccess.Allowed
    val report = refill.refill()
    assertTrue(report.cut)
    assertEquals(64, report.pending)
    assertEquals(NotificationSchedule.MORE_TEXT, center.pending.values.maxBy { it.at }.body)
  }

  @Test
  fun with_a_dose_the_note_to_open_waypoint_is_set_a_day_before_the_last_one_and_moves_on_with_each_refill() = withRefill { db, center, refill, _ ->
    val pill = pill(db)
    center.access = NotificationAccess.Allowed
    val first = refill.refill()
    // Tonight's and the seven after, and the note the evening before the last. Nothing was cut for it.
    assertEquals(false, first.cut)
    assertEquals(8, center.pending.keys.count { it.startsWith("dose:") })
    assertEquals(LocalDateTime(2026, 12, 13, 20, 0), center.pending.getValue(NotificationSchedule.MORE_ID).at)
    assertEquals(LocalDateTime(2026, 12, 14, 20, 0), center.pending.values.maxOf { it.at })

    // Opened two days on: it has moved on with the reminders, and was never said.
    now = LocalDateTime(2026, 12, 9, 9, 0)
    refill.refill()
    assertEquals(LocalDateTime(2026, 12, 15, 20, 0), center.pending.getValue(NotificationSchedule.MORE_ID).at)
    assertTrue(NotificationSchedule.MORE_ID !in center.delivered)

    // Left alone until it's said: one reminder is still to come. Opening Waypoint takes it away and sets it on again.
    now = LocalDateTime(2026, 12, 15, 20, 30)
    center.tick()
    assertTrue(NotificationSchedule.MORE_ID in center.delivered)
    assertEquals(listOf(card(pill, "16")), center.pending.keys.filter { it.startsWith("dose:") })
    refill.refill()
    assertTrue(NotificationSchedule.MORE_ID !in center.delivered)
    assertEquals(LocalDateTime(2026, 12, 21, 20, 0), center.pending.getValue(NotificationSchedule.MORE_ID).at)

    // The dose stopped: nothing is set ahead for it, so there's no note.
    TodoStore(db) { now }.delete(pill)
    refill.refill()
    assertTrue(NotificationSchedule.MORE_ID !in center.pending)
  }

  @Test
  fun reminders_of_an_item_done_or_deleted_leave_the_phones_list() = withRefill { db, center, refill, _ ->
    val dentist = fill(db)
    val chores = db.items().insert(ItemEntity(kind = "Task", title = "Made-up chores", repeatMinutes = 30))
    db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T14:45:00"))
    val dentistRow = db.reminders().forItem(dentist).single().id
    val choresRow = db.reminders().forItem(chores).single().id
    center.access = NotificationAccess.Allowed
    refill.refill()

    // By 3:20 the dentist's card and two of the chores' went out; the dentist's and the chores' latest stay while open.
    now = LocalDateTime(2026, 12, 7, 15, 20)
    refill.refill()
    assertEquals(listOf("todo:$dentistRow", "todo:$choresRow:1"), center.delivered.filter { it.startsWith("todo:") })
    assertEquals(listOf("todo:$choresRow"), center.removedDelivered)

    // Done in To do: every card of the chores goes, the dentist's stays.
    TodoStore(db) { now }.finish(chores)
    refill.refill()
    assertEquals(listOf("todo:$dentistRow"), center.delivered.filter { it.startsWith("todo:") })
    assertEquals(setOf("todo:$choresRow", "todo:$choresRow:1"), center.removedDelivered.toSet())

    // Deleted on another device and merged in: the sync's clear takes the dentist's card at once.
    TodoStore(db) { now }.delete(dentist)
    refill.clearClosed()
    assertTrue(center.delivered.none { it.startsWith("todo:") })
  }

  @Test
  fun a_card_nobody_answered_stays_when_another_device_is_done_with_its_reminder() = withRefill { db, center, refill, _ ->
    val dentist = fill(db)
    val row = db.reminders().forItem(dentist).single().id
    center.access = NotificationAccess.Allowed
    refill.refill()
    now = LocalDateTime(2026, 12, 7, 15, 5)

    // Android rang for it too and dropped the reminder, which syncs.
    db.reminders().deleteForItem(dentist)
    refill.refill()
    refill.clearClosed()
    assertEquals(listOf("todo:$row"), center.delivered.filter { it.startsWith("todo:") })

    // Not now on Android: it comes back there and here, so this card has its answer.
    db.reminders().insert(ReminderEntity(itemId = dentist, remindAt = "2026-12-07T15:15:00", followUp = true))
    refill.refill()
    assertTrue(center.delivered.none { it.startsWith("todo:") })
  }

  @Test
  fun such_a_card_goes_once_its_item_is_done_or_moved() = withRefill { db, center, refill, _ ->
    val dentist = fill(db)
    val call = db.items().insert(ItemEntity(kind = "Reminder", title = "Made-up call", dueDate = "2026-12-07", dueTime = "15:00"))
    db.reminders().insert(ReminderEntity(itemId = call, remindAt = "2026-12-07T15:00:00"))
    center.access = NotificationAccess.Allowed
    refill.refill()
    now = LocalDateTime(2026, 12, 7, 15, 5)
    for (item in listOf(dentist, call)) db.reminders().deleteForItem(item)
    refill.refill()
    assertEquals(2, center.delivered.count { it.startsWith("todo:") })

    db.items().update(db.items().find(call)!!.copy(dueDate = "2026-12-08"))
    refill.refill()
    assertEquals(1, center.delivered.count { it.startsWith("todo:") })
    TodoStore(db) { now }.finish(dentist)
    refill.clearClosed()
    assertTrue(center.delivered.none { it.startsWith("todo:") })
  }

  @Test
  fun one_that_keeps_reminding_leaves_one_card_when_its_reminder_was_made_again() = withRefill { db, center, refill, _ ->
    val chores = db.items().insert(ItemEntity(kind = "Task", title = "Made-up chores", repeatMinutes = 30))
    db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T14:45:00"))
    val row = db.reminders().forItem(chores).single().id
    center.access = NotificationAccess.Allowed
    refill.refill()
    now = LocalDateTime(2026, 12, 7, 14, 50)

    // Android's own ring moved it on 30 minutes, so the sync made the row again.
    db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T15:15:00"))
    db.reminders().delete(row)
    val again = db.reminders().forItem(chores).single().id
    refill.refill()
    assertEquals(listOf("todo:$row"), center.delivered)

    now = LocalDateTime(2026, 12, 7, 15, 20)
    refill.refill()
    assertEquals(listOf("todo:$again"), center.delivered)
  }

  @Test
  fun done_on_the_card_takes_the_cards_returns_away_too() = withRefill { db, center, refill, _ ->
    fill(db)
    val chores = db.items().insert(ItemEntity(kind = "Task", title = "Made-up chores", repeatMinutes = 30))
    db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T14:45:00"))
    val choresRow = db.reminders().forItem(chores).single().id
    center.access = NotificationAccess.Allowed
    refill.refill()
    now = LocalDateTime(2026, 12, 7, 15, 20)
    center.tick()
    refill.answer(PhoneActions.TODO_DONE, "todo:$choresRow:1", mapOf(PhoneActions.ITEM to "$chores"))
    assertTrue(center.delivered.none { it.startsWith("todo:$choresRow") })
    assertTrue(center.pending.keys.none { it.startsWith("todo:$choresRow") })
  }

  @Test
  fun a_reminder_that_keeps_reminding_leaves_one_card_when_the_app_is_not_opened() = withRefill { db, center, refill, _ ->
    fill(db)
    val chores = db.items().insert(ItemEntity(kind = "Task", title = "Made-up chores", repeatMinutes = 30))
    db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T14:45:00"))
    val row = db.reminders().forItem(chores).single().id
    center.access = NotificationAccess.Allowed
    refill.refill()

    // Nobody opens the app: by 4:20 four returns went out (2:45, 3:15, 3:45, 4:15) and pile up in the phone's list.
    now = LocalDateTime(2026, 12, 7, 16, 20)
    assertEquals(setOf("todo:$row", "todo:$row:1", "todo:$row:2", "todo:$row:3"), center.delivered().filter { it.startsWith("todo:$row") }.toSet())

    // The background refresh looks: only the latest stays, the dentist's own card is left alone.
    refill.refill(checkDue = false)
    assertEquals(listOf("todo:$row:3"), center.delivered.filter { it.startsWith("todo:$row") })
    assertEquals(1, center.delivered.count { it.startsWith("todo:") && !it.startsWith("todo:$row") })

    // A return keeps its id across refills, so the same moment is never two requests.
    assertEquals(listOf("todo:$row:4", "todo:$row:5", "todo:$row:6", "todo:$row:7", "todo:$row:8", "todo:$row:9"), center.pending.keys.filter { it.startsWith("todo:$row") })
    refill.refill(checkDue = false)
    assertEquals(6, center.pending.keys.count { it.startsWith("todo:$row") })

    // The next one goes out and the app comes back: still one card.
    now = LocalDateTime(2026, 12, 7, 16, 50)
    refill.refill(checkDue = false)
    assertEquals(listOf("todo:$row:4"), center.delivered.filter { it.startsWith("todo:$row") })
  }

  @Test
  fun a_return_shown_with_the_app_open_takes_the_older_cards_at_once() = withRefill { db, center, refill, _ ->
    val chores = db.items().insert(ItemEntity(kind = "Task", title = "Made-up chores", repeatMinutes = 30))
    db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T14:45:00"))
    val row = db.reminders().forItem(chores).single().id
    center.access = NotificationAccess.Allowed
    refill.refill()
    now = LocalDateTime(2026, 12, 7, 15, 20)
    center.tick()
    assertEquals(2, center.delivered.size)

    refill.shown("todo:$row:2")
    assertEquals(emptyList(), center.delivered)
  }

  @Test
  fun the_one_card_left_keeps_done_and_not_now() = withRefill { db, center, refill, _ ->
    val chores = db.items().insert(ItemEntity(kind = "Task", title = "Made-up chores", repeatMinutes = 30))
    db.reminders().insert(ReminderEntity(itemId = chores, remindAt = "2026-12-07T14:45:00"))
    val row = db.reminders().forItem(chores).single().id
    center.access = NotificationAccess.Allowed
    refill.refill()
    now = LocalDateTime(2026, 12, 7, 16, 20)
    refill.refill(checkDue = false)
    val card = "todo:$row:3"
    assertEquals(listOf(card), center.delivered)
    assertEquals(PhoneActions.TODO_FINISHES, center.pending.getValue("todo:$row:4").category)

    // Not now on it: back after the item's own 30 minutes, still one card to answer.
    assertEquals("Back in 30 minutes: Made-up chores", refill.answer(PhoneActions.TODO_NOT_NOW, card, mapOf(PhoneActions.ITEM to "$chores", PhoneActions.REMINDER to "$row")))
    assertTrue(center.delivered.none { it.startsWith("todo:$row") })
    assertEquals(LocalDateTime(2026, 12, 7, 16, 50), center.pending.getValue("todo:$row").at)
    assertTrue(db.items().find(chores)?.done == false)

    // It comes back at 4:50 as the one card, and answers again.
    now = LocalDateTime(2026, 12, 7, 16, 55)
    refill.refill(checkDue = false)
    assertEquals(listOf("todo:$row"), center.delivered.filter { it.startsWith("todo:$row") })
    val back = "todo:$row"

    // Done on it clears every return, delivered and waiting.
    assertEquals("Done: Made-up chores", refill.answer(PhoneActions.TODO_DONE, back, mapOf(PhoneActions.ITEM to "$chores")))
    assertTrue(center.delivered.none { it.startsWith("todo:$row") })
    assertTrue(center.pending.keys.none { it.startsWith("todo:$row") })
  }

  /** A made-up 8 PM pill, every day, with its reminder for today. */
  private suspend fun pill(db: WaypointDatabase): Long =
    TodoStore(db) { now }.add(ItemEntity(kind = "Reminder", title = "Made-up pill", dueDate = "2026-12-07", dueTime = "20:00", recurrence = "Day/1/", dose = true)).id

  /** The id of the pill's card for a December [day], going off that day at [time]. */
  private fun card(id: Long, day: String, time: String = "20:00") = "dose:$id@2026-12-$day/2026-12-${day}T$time:00"

  private fun doseCards(center: FakeCenter) = center.delivered.filter { it.startsWith("dose:") }

  @Test
  fun took_it_on_a_doses_card_keeps_the_time_and_moves_it_on() = withRefill { db, center, refill, _ ->
    val pill = pill(db)
    center.access = NotificationAccess.Allowed
    refill.refill()
    val extras = center.pending.getValue(card(pill, "07")).extras

    now = LocalDateTime(2026, 12, 7, 20, 5)
    center.tick()
    assertEquals("Made-up pill: marked taken at 8:05 PM.", refill.answer(PhoneActions.DOSE_TOOK, card(pill, "07"), extras))
    assertEquals("2026-12-08", db.items().find(pill)!!.dueDate)
    assertEquals(listOf("2026-12-07"), db.doses().forItem(pill).map { it.dueOn })
    assertEquals(listOf("Done"), db.history().forItem(pill).map { it.action })
    assertTrue(doseCards(center).isEmpty())
    assertEquals(card(pill, "08"), center.pending().first { it.startsWith("dose:") })
  }

  @Test
  fun not_now_brings_a_dose_back_once_and_skip_lets_the_day_go() = withRefill { db, center, refill, _ ->
    val pill = pill(db)
    center.access = NotificationAccess.Allowed
    refill.refill()
    now = LocalDateTime(2026, 12, 7, 20, 5)
    center.tick()
    assertEquals("Back once in 10 minutes: Made-up pill", refill.answer(PhoneActions.DOSE_NOT_NOW, card(pill, "07"), emptyMap()))
    val back = center.pending.getValue(card(pill, "07", "20:15"))
    assertEquals(PhoneActions.DOSE_ONCE, back.category)
    // Only the one coming back is left for today.
    assertEquals(listOf("2026-12-07T20:15:00"), db.reminders().forItem(pill).map { it.remindAt })

    now = LocalDateTime(2026, 12, 7, 20, 16)
    center.tick()
    assertEquals("Skipped: Made-up pill", refill.answer(PhoneActions.DOSE_SKIP, back.id, back.extras))
    assertEquals("2026-12-08", db.items().find(pill)!!.dueDate)
    assertEquals(listOf("Past"), db.history().forItem(pill).map { it.action })
    assertTrue(db.doses().forItem(pill).isEmpty() && doseCards(center).isEmpty())
  }

  @Test
  fun a_doses_card_for_a_later_day_works_though_the_app_never_woke() = withRefill { db, center, refill, _ ->
    val pill = pill(db)
    center.access = NotificationAccess.Allowed
    refill.refill()

    // Nobody opened the app for two days; Dec 9's card is answered after midnight, on Dec 10.
    now = LocalDateTime(2026, 12, 10, 0, 30)
    center.tick()
    assertTrue(card(pill, "09") in center.delivered)
    assertEquals("Made-up pill: marked taken at 12:30 AM, for yesterday's dose.", refill.answer(PhoneActions.DOSE_TOOK, card(pill, "09"), emptyMap()))
    assertEquals("2026-12-10", db.items().find(pill)!!.dueDate)
    assertEquals(listOf("2026-12-09"), db.doses().forItem(pill).map { it.dueOn })
    // History has each day: two gone past, and the last one done.
    assertEquals(listOf("2026-12-07" to "Past", "2026-12-08" to "Past", "2026-12-09" to "Done"), db.history().forItem(pill).map { it.dueDate to it.action })
    // Tonight's is still to come, and the older cards went with the answered one.
    assertTrue(card(pill, "10") in center.pending.keys)
    assertTrue(doseCards(center).isEmpty())
  }

  @Test
  fun a_missed_doses_card_stays_until_the_next_one_and_goes_once_taken() = withRefill { db, center, refill, _ ->
    val pill = pill(db)
    center.access = NotificationAccess.Allowed
    refill.refill()
    // Past midnight, last night's can still be answered, so its card stays.
    now = LocalDateTime(2026, 12, 8, 0, 10)
    refill.refill()
    assertEquals(listOf(card(pill, "07")), doseCards(center))

    // Tonight's goes out and takes its place.
    now = LocalDateTime(2026, 12, 8, 20, 1)
    refill.refill()
    assertEquals(listOf(card(pill, "08")), doseCards(center))

    // Taken from To do: the card goes.
    DoseStore(db, { now }).take(pill)
    refill.refill()
    assertTrue(doseCards(center).isEmpty())
  }

  @Test
  fun only_the_latest_return_of_each_reminder_is_kept() {
    val delivered = listOf("todo:7", "todo:7:1", "todo:7:3", "todo:7:2", "todo:8", "bedtime:2026-12-08:Bed", "remind:7:9", "todo:9:2", "todo:9:2")
    assertEquals(setOf("todo:7", "todo:7:1", "todo:7:2"), TodoNotifications.superseded(delivered).toSet())
    assertEquals(emptyList(), TodoNotifications.superseded(listOf("todo:7:3", "todo:8")))
    assertEquals(0, TodoNotifications.returnOf("todo:7"))
    assertEquals(3, TodoNotifications.returnOf("todo:7:3"))
  }

  @Test
  fun only_to_dos_own_ids_name_a_reminder() {
    assertEquals(12L, TodoNotifications.reminderOf("todo:12"))
    assertEquals(12L, TodoNotifications.reminderOf("todo:12:3"))
    assertEquals(null, TodoNotifications.reminderOf("todo:12:x"))
    assertEquals(null, TodoNotifications.reminderOf("bedtime:2026-12-08:Bed"))
    assertEquals(null, TodoNotifications.reminderOf("remind:12"))
  }

  /** The made-up week: the Tuesday shift from home, a reminder at 3 PM, and no Sunday summary. Returns the reminder's item. */
  private suspend fun fill(db: WaypointDatabase): Long {
    val store = EveningStore(db, { now }, EveningLocal(MemoryKeyValues()), { TimeZone.UTC })
    store.setWorkFromHome(true)
    store.setWeekly(listOf(DayOfWeek.TUESDAY), LocalTime(8, 0), LocalTime(16, 0))
    val dentist = db.items().insert(ItemEntity(kind = "Reminder", title = "Made-up dentist", dueDate = "2026-12-07", dueTime = "15:00"))
    db.reminders().insert(ReminderEntity(itemId = dentist, remindAt = "2026-12-07T15:00:00"))
    return dentist
  }

  private fun withRefill(block: suspend (WaypointDatabase, FakeCenter, NotificationRefill, EveningStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      val prefs = MemoryKeyValues()
      val store = EveningStore(db, { now }, EveningLocal(prefs), { TimeZone.UTC })
      store.setWeekOn(false)
      val center = FakeCenter { now }
      runBlocking { block(db, center, NotificationRefill(center, PhoneReminders(db, { now }), store, prefs), store) }
    } finally {
      db.close()
    }
  }

  /**
   * The iPhone's notification center, in memory: what's waiting, what went out and stays in the list, and what was
   * shown at once. As on the phone, each one goes out when its time comes ([tick], before every look).
   */
  class FakeCenter(private val clock: () -> LocalDateTime) : PhoneNotificationCenter {
    var access = NotificationAccess.NotAsked
    val pending = LinkedHashMap<String, PhoneNotification>()
    val delivered = ArrayList<String>()
    val shown = ArrayList<PhoneNotification>()
    var categories: List<PhoneCategory> = emptyList()

    /** Lets time pass in the middle of a refill. */
    var whenCategoriesSet: () -> Unit = {}
    /** The category ids set when each one shown at once went out. */
    val categoriesWhenShown = ArrayList<Set<String>>()

    override suspend fun access() = access

    override suspend fun pending(): List<String> {
      tick()
      return pending.values.sortedBy { it.at }.map { it.id }
    }

    override suspend fun delivered(): List<String> {
      tick()
      return delivered.toList()
    }

    override suspend fun setCategories(categories: List<PhoneCategory>) {
      this.categories = categories
      whenCategoriesSet()
    }

    override suspend fun add(notification: PhoneNotification, now: Boolean): String? {
      if (access != NotificationAccess.Allowed) return "Notifications are not allowed for this application"
      if (now) {
        categoriesWhenShown += categories.map { it.id }.toSet()
        shown += notification
        delivered += notification.id
      } else {
        pending.remove(notification.id)
        pending[notification.id] = notification
      }
      return null
    }

    override suspend fun remove(ids: List<String>) {
      ids.forEach { pending.remove(it) }
    }

    override suspend fun removeDelivered(ids: List<String>) {
      removedDelivered += ids
      delivered.removeAll(ids.toSet())
    }

    /** Every id [removeDelivered] was asked to take out, in order. */
    val removedDelivered = ArrayList<String>()

    /** What's come due goes out: off the waiting list, into the phone's list. */
    fun tick() {
      val due = pending.values.filter { it.at <= clock() }.map { it.id }
      due.forEach { pending.remove(it) }
      // Going out under an id already in the list replaces that one, as on the phone.
      delivered.removeAll(due.toSet())
      delivered += due
    }
  }
}
