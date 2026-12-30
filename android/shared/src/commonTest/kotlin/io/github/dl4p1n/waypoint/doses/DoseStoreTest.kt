package io.github.dl4p1n.waypoint.doses

import io.github.dl4p1n.waypoint.data.HistoryAction
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.extras.DoseTakenEntity
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.notify.DoseCard
import io.github.dl4p1n.waypoint.notify.DoseNotifications
import io.github.dl4p1n.waypoint.notify.PhoneActions
import io.github.dl4p1n.waypoint.notify.PhoneReminders
import io.github.dl4p1n.waypoint.todo.TodoStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** Took it, Not now and Skip on the shared database, with a clock the test moves by hand. All made up. */
class DoseStoreTest {
  /** Dec 16, 9 PM: an hour before the made-up 10 PM dose. */
  private var now = LocalDateTime(2026, 12, 16, 21, 0)

  private fun at(day: Int, hour: Int, minute: Int) {
    now = LocalDateTime(2026, 12, day, hour, minute)
  }

  private val night = ItemEntity(kind = "Reminder", title = "Made up vitamin", dueDate = "2026-12-16", dueTime = "22:00", recurrence = "Day/1/", dose = true)

  @Test
  fun took_it_just_after_midnight_counts_for_last_night_and_keeps_tonights() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    // Last night's 10 PM went by untaken, and midnight moved it on to tonight's.
    at(17, 0, 2)
    assertTrue(doses.catchUp().moved.isNotEmpty())
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)

    at(17, 0, 40)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals(listOf(LocalDate(2026, 12, 16)), doses.taken(id).map { it.dueOn })
    // Tonight's is still to come, and last night's now reads Done in History.
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), db.history().forItem(id).map { it.dueDate to it.action })
  }

  @Test
  fun did_i_take_it_after_a_late_took_it_never_says_not_marked_today() = withDoses { _, todo, doses ->
    val id = todo.add(night).id
    at(17, 0, 2)
    doses.catchUp()
    at(17, 0, 20)
    assertTrue(doses.take(id)!!.recorded)

    // Ten minutes later, the question is still about last night's.
    at(17, 0, 30)
    assertEquals("Yes, at 12:20 AM today, for yesterday's dose.", doses.reply("did I take my vitamin?"))
    // The next afternoon the mark made today still comes first, and tonight's is said to be open.
    at(17, 15, 0)
    assertEquals("Marked at 12:20 AM today, for yesterday's dose. Today's isn't marked.", doses.reply("did I take my vitamin?"))
    assertEquals("Last marked today at 12:20 AM, for yesterday's dose.", doses.reply("when did I last take my vitamin?"))

    // Tonight's on time, asked before and after the next midnight.
    at(17, 22, 5)
    assertTrue(doses.take(id)!!.recorded)
    at(17, 23, 50)
    assertEquals("Yes, at 10:05 PM today.", doses.reply("did I take my vitamin?"))
    at(18, 0, 30)
    assertEquals("Yes, at 10:05 PM yesterday.", doses.reply("did I take my vitamin?"))
    at(18, 15, 0)
    assertEquals("Not marked today. Last marked yesterday at 10:05 PM.", doses.reply("did I take my vitamin?"))
  }

  @Test
  fun a_second_took_it_just_after_midnight_changes_nothing() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    at(17, 0, 2)
    doses.catchUp()
    at(17, 0, 40)
    doses.take(id)

    at(17, 0, 41)
    assertEquals(DoseReply("Already marked taken at 12:40 AM, for yesterday's dose.", recorded = false), doses.take(id))
    assertEquals(listOf(LocalDate(2026, 12, 16)), doses.taken(id).map { it.dueOn })
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    assertEquals(1, db.history().forItem(id).size)

    // Tonight's own Took it, once its time has come, still counts.
    at(17, 22, 5)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
  }

  @Test
  fun took_it_after_midnight_once_last_nights_was_taken_on_time_changes_nothing() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    at(16, 22, 3)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)

    at(17, 0, 30)
    assertEquals(DoseReply("Already marked taken yesterday at 10:03 PM.", recorded = false), doses.take(id))
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    assertEquals(listOf(LocalDate(2026, 12, 16)), doses.taken(id).map { it.dueOn })
  }

  @Test
  fun with_nothing_known_about_last_night_took_it_is_todays() = withDoses { _, todo, doses ->
    // Started today, so there was no dose last night.
    at(17, 0, 10)
    val id = todo.add(night.copy(dueDate = "2026-12-17")).id
    at(17, 0, 40)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals(listOf(LocalDate(2026, 12, 17)), doses.taken(id).map { it.dueOn })
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
  }

  @Test
  fun a_card_still_answers_for_its_own_day_in_the_late_window() = withDoses { _, todo, doses ->
    val id = todo.add(night).id
    at(17, 0, 2)
    doses.catchUp()
    at(17, 0, 40)
    doses.take(id)
    // Today's own card names its day, so it's for that one.
    doses.answer(id, LocalDate(2026, 12, 17), DoseAnswer.Took, followUp = false)
    assertEquals(setOf(LocalDate(2026, 12, 16), LocalDate(2026, 12, 17)), doses.taken(id).map { it.dueOn }.toSet())
  }

  @Test
  fun took_it_in_the_afternoon_is_todays_and_only_once() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    at(17, 0, 2)
    doses.catchUp()
    at(17, 15, 0)
    assertEquals("Made up vitamin: marked taken at 3:00 PM.", doses.take(id)!!.text)
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
    at(17, 16, 0)
    assertEquals("Already marked taken at 3:00 PM.", doses.take(id)!!.text)
    assertEquals(1, doses.taken(id).size)

    // Put back from History: the day's Took it goes too.
    assertNotNull(todo.reopen(id))
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertTrue(db.doses().forItem(id).isEmpty())
  }

  @Test
  fun not_now_comes_back_once_and_skip_lets_the_day_go() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    val day = LocalDate(2026, 12, 16)
    at(16, 22, 0)
    assertEquals("Back once in 10 minutes: Made up vitamin", doses.answer(id, day, DoseAnswer.NotNow, followUp = false))
    val back = db.reminders().forItem(id).single { it.followUp }
    assertEquals("2026-12-16T22:10:00" to "2026-12-16", back.remindAt to back.dueOn)

    assertEquals("Skipped: Made up vitamin", doses.answer(id, day, DoseAnswer.Skip, followUp = true))
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf(HistoryAction.PAST), db.history().forItem(id).map { it.action })
    assertTrue(doses.taken(id).isEmpty())
    assertEquals("Made up vitamin has already moved on to its next time.", doses.answer(id, day, DoseAnswer.Skip, followUp = true))
    assertEquals("That reminder is gone.", doses.answer(999, day, DoseAnswer.Took, followUp = false))
  }

  @Test
  fun catching_up_keeps_each_day_that_went_by() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    at(19, 9, 0)
    doses.catchUp()
    assertEquals("2026-12-19", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-16", "2026-12-17", "2026-12-18"), db.history().forItem(id).map { it.dueDate })
    assertEquals(listOf("2026-12-19T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    // Looking again changes nothing.
    doses.catchUp()
    assertEquals(3, db.history().forItem(id).size)

    // A weekly one steps by its own weeks, and one far back goes straight to now.
    val weekly = todo.add(night.copy(title = "Made up weekly", dueDate = "2026-12-04", recurrence = "Week/1/")).id
    val old = todo.add(night.copy(title = "Made up old one", dueDate = "2026-01-01")).id
    doses.catchUp()
    assertEquals("2026-12-25", todo.find(weekly)!!.dueDate)
    assertEquals("2026-12-19", todo.find(old)!!.dueDate)
  }

  @Test
  fun a_day_another_device_marked_taken_is_not_asked_about_again() = withDoses { db, todo, doses ->
    // The PC marked the 17th taken; this phone, asleep since, then put the dose on the 17th and a sync kept that.
    at(17, 9, 0)
    val id = todo.add(night.copy(dueDate = "2026-12-17", dueTime = "08:00")).id
    db.doses().insert(DoseTakenEntity(itemId = id, dueOn = "2026-12-17", takenAt = "2026-12-17T08:05:00"))
    doses.catchUp()
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
    assertTrue(db.history().forItem(id).isEmpty())

    // Moved back by hand since it was taken, it stays where it was put.
    todo.update(todo.find(id)!!.copy(dueDate = "2026-12-17", dueTime = "21:00"))
    doses.catchUp()
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
  }

  @Test
  fun only_a_repeating_item_becomes_a_dose_and_questions_are_answered() = withDoses { _, todo, doses ->
    val plain = todo.add("Made up errand")!!
    assertEquals(Doses.ONLY_REPEATING, doses.setDose(plain.id, true))
    assertEquals(Doses.NONE_YET, doses.reply("did I take my meds?"))
    val id = todo.add(night.copy(dose = false, repeatMinutes = 30)).id
    assertNull(doses.take(id))
    assertEquals("Made up vitamin is now a dose. Its reminder says Took it.", doses.setDose(id, true))
    assertNull(todo.find(id)!!.repeatMinutes)
    assertEquals(LocalDateTime(2026, 12, 17, 0, 0), doses.nextMoveOnAt())
    at(16, 22, 4)
    doses.take(id)
    assertEquals("Yes, at 10:04 PM today.", doses.reply("did I take my vitamin?"))
    assertNull(doses.reply("did I take out the trash?"))
    assertEquals("Made up vitamin is a plain reminder again.", doses.setDose(id, false))
    assertFalse(todo.find(id)!!.dose)
  }

  /** A made-up 8 AM pill, every day, due on the 16th. */
  private val morning = night.copy(title = "Made up morning pill", dueTime = "08:00")

  @Test
  fun a_phone_off_across_two_midnights_keeps_each_night_and_a_late_took_it_leaves_tonights() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    // Off from the 16th until 12:30 AM on the 18th: nothing woke it at either midnight.
    at(18, 0, 30)
    doses.catchUp()
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-16" to HistoryAction.PAST, "2026-12-17" to HistoryAction.PAST), db.history().forItem(id).map { it.dueDate to it.action })

    at(18, 0, 40)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals(listOf(LocalDate(2026, 12, 17)), doses.taken(id).map { it.dueOn })
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-18T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
  }

  @Test
  fun a_day_the_pc_marked_taken_moves_on_when_the_sync_brings_it() = withDoses { db, todo, doses ->
    val id = todo.add(morning).id
    // Off overnight; started at 9 on the 17th before it had synced, so it puts the pill on the 17th.
    at(17, 9, 0)
    doses.catchUp()
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)

    // The sync brings the PC's Took it from 8:05 for the 17th.
    db.doses().insert(DoseTakenEntity(itemId = id, dueOn = "2026-12-17", takenAt = "2026-12-17T08:05:00"))
    // Its card can go: that day is answered.
    assertEquals(setOf(id), doses.catchUp().alreadyTaken)
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-18T08:00:00"), db.reminders().forItem(id).map { it.remindAt })
    assertEquals(listOf("2026-12-16" to HistoryAction.PAST), db.history().forItem(id).map { it.dueDate to it.action })
  }

  @Test
  fun a_day_already_known_taken_is_not_logged_as_past() = withDoses { db, todo, doses ->
    val id = todo.add(morning).id
    db.doses().insert(DoseTakenEntity(itemId = id, dueOn = "2026-12-16", takenAt = "2026-12-16T08:05:00"))
    at(18, 9, 0)
    doses.catchUp()
    assertEquals("2026-12-18", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-17" to HistoryAction.PAST), db.history().forItem(id).map { it.dueDate to it.action })
  }

  /** The made-up 11:50 PM pill on the 16th, with Not now at 11:53, and midnight moving it on to the 17th. */
  private suspend fun notNowAcrossMidnight(db: WaypointDatabase, todo: TodoStore, doses: DoseStore): Long {
    val id = todo.add(night.copy(dueTime = "23:50")).id
    at(16, 23, 53)
    assertEquals("Back once in 10 minutes: Made up vitamin", doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false))
    at(17, 0, 0)
    doses.catchUp()
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    return id
  }

  @Test
  fun not_now_just_before_midnight_still_comes_back_for_that_night() = withDoses { db, todo, doses ->
    val id = notNowAcrossMidnight(db, todo, doses)
    val rows = db.reminders().forItem(id)
    assertEquals(listOf("2026-12-17T00:03:00" to true, "2026-12-17T23:50:00" to false), rows.map { it.remindAt to it.followUp })

    // A sync rewrites the reminders without the day they were for; the card is still for the 16th, with no Not now.
    db.reminders().forItem(id).filter { it.followUp }.forEach { db.reminders().delete(it.id); db.reminders().insert(it.copy(id = 0, dueOn = null)) }
    at(17, 0, 1)
    val card = DoseNotifications.plan(doses.open(), db.reminders().open(), now).first()
    assertEquals(DoseNotifications.id(DoseCard(id, LocalDate(2026, 12, 16), LocalDateTime(2026, 12, 17, 0, 3))), card.id)
    assertEquals(PhoneActions.DOSE_ONCE, card.category)

    // Took it on it counts for the 16th, and tonight's dose and its reminder stay.
    at(17, 0, 4)
    assertEquals("Made up vitamin: marked taken at 12:04 AM, for yesterday's dose.", doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.Took, followUp = true))
    assertEquals(listOf(LocalDate(2026, 12, 16)), doses.taken(id).map { it.dueOn })
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-17T23:50:00"), db.reminders().forItem(id).map { it.remindAt })
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), db.history().forItem(id).map { it.dueDate to it.action })
  }

  @Test
  fun skip_on_the_late_card_ends_that_night_only() = withDoses { db, todo, doses ->
    val id = notNowAcrossMidnight(db, todo, doses)
    at(17, 0, 4)
    assertEquals("Made up vitamin has already moved on to its next time.", doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.Skip, followUp = true))
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-17T23:50:00"), db.reminders().forItem(id).map { it.remindAt })
    assertTrue(doses.taken(id).isEmpty())
  }

  @Test
  fun took_it_from_the_list_before_the_late_card_calls_it_off() = withDoses { db, todo, doses ->
    val id = notNowAcrossMidnight(db, todo, doses)
    at(17, 0, 1)
    assertTrue(doses.take(id)!!.recorded)
    assertEquals(listOf(LocalDate(2026, 12, 16)), doses.taken(id).map { it.dueOn })
    assertEquals(listOf("2026-12-17T23:50:00"), db.reminders().forItem(id).map { it.remindAt })
  }

  @Test
  fun the_late_card_is_kept_only_while_it_is_still_ahead() = withDoses { db, todo, doses ->
    val id = notNowAcrossMidnight(db, todo, doses)
    // Nobody answered it, and the next midnight lets it go with the 17th: nothing carries on to the 18th.
    at(18, 0, 0)
    doses.catchUp()
    assertEquals(listOf("2026-12-18T23:50:00"), db.reminders().forItem(id).map { it.remindAt })
    // Skip, the other way a day ends, keeps nothing either.
    at(18, 23, 53)
    doses.answer(id, LocalDate(2026, 12, 18), DoseAnswer.NotNow, followUp = false)
    doses.answer(id, LocalDate(2026, 12, 18), DoseAnswer.Skip, followUp = false)
    assertEquals(listOf("2026-12-19T23:50:00"), db.reminders().forItem(id).map { it.remindAt })
  }

  /** The made-up 10 PM pill on the 16th went by, and midnight moved it on to the 17th. Its card is still up. */
  private suspend fun lastNightsCard(todo: TodoStore, doses: DoseStore): Long {
    val id = todo.add(night).id
    at(17, 0, 0)
    doses.catchUp()
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    return id
  }

  @Test
  fun not_now_just_after_midnight_on_last_nights_card_comes_back_once() = withDoses { db, todo, doses ->
    val id = lastNightsCard(todo, doses)
    at(17, 0, 5)
    assertEquals("Back once in 10 minutes: Made up vitamin", doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false))
    assertEquals(listOf("2026-12-17T00:15:00" to true, "2026-12-17T22:00:00" to false), db.reminders().forItem(id).map { it.remindAt to it.followUp })
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)

    // The one that comes back is for the 16th and has no Not now, even after a sync took the day off its reminder.
    db.reminders().forItem(id).filter { it.followUp }.forEach { db.reminders().delete(it.id); db.reminders().insert(it.copy(id = 0, dueOn = null)) }
    val card = DoseNotifications.plan(doses.open(), db.reminders().open(), now).first()
    assertEquals(DoseNotifications.id(DoseCard(id, LocalDate(2026, 12, 16), LocalDateTime(2026, 12, 17, 0, 15))), card.id)
    assertEquals(PhoneActions.DOSE_ONCE, card.category)
    // Pressed again while it's on its way, it's still the one.
    assertEquals("Back once in 10 minutes: Made up vitamin", doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false))
    assertEquals(2, db.reminders().forItem(id).size)

    // Its answer counts for that night and leaves tonight's alone.
    at(17, 0, 16)
    assertEquals("Made up vitamin: marked taken at 12:16 AM, for yesterday's dose.", doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.Took, followUp = true))
    assertEquals(listOf(LocalDate(2026, 12, 16)), doses.taken(id).map { it.dueOn })
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    assertEquals(listOf("2026-12-16" to HistoryAction.DONE), db.history().forItem(id).map { it.dueDate to it.action })
  }

  @Test
  fun the_card_not_now_brought_back_after_midnight_doesnt_come_back_again() = withDoses { db, todo, doses ->
    val id = lastNightsCard(todo, doses)
    at(17, 0, 5)
    doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false)
    // It went off, as Android drops it then. It has no Not now; if one reached here anyway, nothing would come back.
    at(17, 0, 16)
    db.reminders().forItem(id).filter { it.followUp }.forEach { db.reminders().delete(it.id) }
    assertEquals("Made up vitamin has already moved on to its next time.", doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = true))
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
  }

  @Test
  fun not_now_on_a_card_from_longer_ago_than_a_late_took_it_reaches_says_it_moved_on() = withDoses { db, todo, doses ->
    val id = lastNightsCard(todo, doses)
    // Six hours after 10 PM, a Took it from To do would be tonight's, so the card no longer comes back.
    at(17, 4, 0)
    assertEquals("Made up vitamin has already moved on to its next time.", doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false))
    at(17, 15, 0)
    assertEquals("Made up vitamin has already moved on to its next time.", doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false))
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
    // A minute sooner it still did.
    at(17, 3, 59)
    assertEquals("Back once in 10 minutes: Made up vitamin", doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false))
  }

  @Test
  fun not_now_after_midnight_on_a_night_already_answered_brings_nothing_back() = withDoses { db, todo, doses ->
    val skipped = todo.add(night).id
    val taken = todo.add(night.copy(title = "Made up drops")).id
    at(16, 22, 30)
    doses.answer(skipped, LocalDate(2026, 12, 16), DoseAnswer.Skip, followUp = false)
    doses.answer(taken, LocalDate(2026, 12, 16), DoseAnswer.Took, followUp = false)
    at(17, 0, 5)
    doses.catchUp()
    assertEquals("Made up vitamin has already moved on to its next time.", doses.answer(skipped, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false))
    assertEquals("Already marked taken yesterday at 10:30 PM.", doses.answer(taken, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false))
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(skipped).map { it.remindAt })
    assertEquals(listOf("2026-12-17T22:00:00"), db.reminders().forItem(taken).map { it.remindAt })
  }

  @Test
  fun not_now_after_midnight_with_several_doses_only_brings_back_its_own() = withDoses { db, todo, doses ->
    val id = lastNightsCard(todo, doses)
    val other = todo.add(night.copy(title = "Made up drops", dueDate = "2026-12-17", dueTime = "21:00")).id
    at(17, 0, 5)
    doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false)
    assertEquals(listOf("2026-12-17T21:00:00"), db.reminders().forItem(other).map { it.remindAt })
    // The next midnight lets it go with its night, unanswered.
    at(18, 0, 0)
    doses.catchUp()
    assertEquals(listOf("2026-12-18T22:00:00"), db.reminders().forItem(id).map { it.remindAt })
  }

  @Test
  fun the_iphone_that_slept_through_midnight_brings_last_nights_card_back_too() = withDoses { db, todo, doses ->
    val id = todo.add(night).id
    val phone = PhoneReminders(db, { now }, todo, doses)
    // Nothing woke it at midnight: the button's own look moves the dose on first.
    at(17, 0, 5)
    assertEquals("Back once in 10 minutes: Made up vitamin", phone.answerDose(id, LocalDate(2026, 12, 16), DoseAnswer.NotNow, followUp = false))
    val card = phone.planned(now).first { DoseNotifications.cardOf(it.id) != null }
    assertEquals(DoseNotifications.id(DoseCard(id, LocalDate(2026, 12, 16), LocalDateTime(2026, 12, 17, 0, 15))), card.id)
    assertEquals(PhoneActions.DOSE_ONCE, card.category)
    assertEquals(listOf("2026-12-16" to HistoryAction.PAST), db.history().forItem(id).map { it.dueDate to it.action })
  }

  @Test
  fun a_card_has_nothing_left_to_answer_only_once_its_own_day_is_taken() = withDoses { db, todo, doses ->
    val id = todo.add(morning).id
    val today = LocalDate(2026, 12, 16)
    val tomorrow = LocalDate(2026, 12, 17)
    at(16, 7, 50)
    assertFalse(doses.cardSettled(id, today))

    // Took it at 7:50, from To do or by a sync: the 8:00 card for today is answered, and tomorrow's never is.
    assertTrue(doses.take(id)!!.recorded)
    assertEquals("2026-12-17", todo.find(id)!!.dueDate)
    assertTrue(doses.cardSettled(id, today))
    assertFalse(doses.cardSettled(id, tomorrow))
    assertFalse(doses.cardSettled(id, LocalDate(2026, 12, 18)))

    // Undo puts today's back to answer.
    assertNotNull(todo.reopen(id))
    assertFalse(doses.cardSettled(id, today))

    // A mark another device made, here before the dose has moved on, settles it too.
    db.doses().insert(DoseTakenEntity(itemId = id, dueOn = "2026-12-16", takenAt = "2026-12-16T07:55:00"))
    assertTrue(doses.cardSettled(id, today))
    assertFalse(doses.cardSettled(id, tomorrow))
  }

  @Test
  fun skip_settles_its_day_and_going_past_at_midnight_doesnt() = withDoses { _, todo, doses ->
    val skipped = todo.add(night).id
    val missed = todo.add(night.copy(title = "Made up drops")).id
    val day = LocalDate(2026, 12, 16)
    at(16, 22, 5)
    assertEquals("Skipped: Made up vitamin", doses.answer(skipped, day, DoseAnswer.Skip, followUp = false))
    assertTrue(doses.cardSettled(skipped, day))
    assertFalse(doses.cardSettled(missed, day))

    // Midnight moves the other one on unanswered: its late card can still be answered with Took it.
    at(17, 0, 2)
    doses.catchUp()
    assertEquals("2026-12-17", todo.find(missed)!!.dueDate)
    assertFalse(doses.cardSettled(missed, day))
    assertTrue(doses.cardSettled(skipped, day))
    assertFalse(doses.cardSettled(skipped, LocalDate(2026, 12, 17)))

    // Took it on the late card settles last night and leaves tonight's to answer.
    at(17, 0, 10)
    doses.answer(missed, day, DoseAnswer.Took, followUp = false)
    assertTrue(doses.cardSettled(missed, day))
    assertFalse(doses.cardSettled(missed, LocalDate(2026, 12, 17)))

    // Undoing the Skip brings its day back.
    assertNotNull(todo.reopen(skipped))
    assertFalse(doses.cardSettled(skipped, day))
  }

  @Test
  fun a_not_now_still_coming_back_is_wanted_until_its_night_is_answered() = withDoses { db, todo, doses ->
    val id = notNowAcrossMidnight(db, todo, doses)
    // 12:03 AM on the 17th: the card that comes back is for the 16th, which nobody answered.
    at(17, 0, 3)
    assertFalse(doses.cardSettled(id, LocalDate(2026, 12, 16)))
    assertFalse(doses.cardSettled(id, LocalDate(2026, 12, 17)))
    doses.answer(id, LocalDate(2026, 12, 16), DoseAnswer.Took, followUp = true)
    assertTrue(doses.cardSettled(id, LocalDate(2026, 12, 16)))
    assertFalse(doses.cardSettled(id, LocalDate(2026, 12, 17)))
  }

  @Test
  fun a_day_nothing_is_known_about_and_an_item_that_isnt_an_open_dose_are_never_settled() = withDoses { db, todo, doses ->
    val id = todo.add(morning).id
    at(16, 9, 0)
    // Moved to the 18th by hand: nothing says the 16th or 17th was answered.
    todo.reschedule(id, LocalDate(2026, 12, 18))
    assertFalse(doses.cardSettled(id, LocalDate(2026, 12, 16)))
    assertFalse(doses.cardSettled(id, LocalDate(2026, 12, 17)))

    val plain = todo.add(morning.copy(title = "Made up call", dose = false)).id
    assertFalse(doses.cardSettled(plain, LocalDate(2026, 12, 16)))
    assertFalse(doses.cardSettled(999, LocalDate(2026, 12, 16)))
    db.doses().insert(DoseTakenEntity(itemId = id, dueOn = "2026-12-16", takenAt = "2026-12-16T08:05:00"))
    assertTrue(doses.cardSettled(id, LocalDate(2026, 12, 16)))
    // Deleted or done, its card goes the usual way, not as an answered day.
    todo.delete(id)
    assertFalse(doses.cardSettled(id, LocalDate(2026, 12, 16)))
  }

  private fun withDoses(block: suspend (WaypointDatabase, TodoStore, DoseStore) -> Unit) {
    val place = databaseTestPlace() ?: return
    val db = inMemoryWaypointDatabaseBuilder(place).build()
    try {
      val todo = TodoStore(db) { now }
      runBlocking { block(db, todo, DoseStore(db, { now }, todo)) }
    } finally {
      db.close()
    }
  }
}
