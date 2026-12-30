package io.github.dl4p1n.waypoint.notify

import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusMinutes
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.dueAt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDateTime

/**
 * "Open Waypoint to keep reminders coming" on the iPhone, where a dose's reminders are only set some days ahead: the
 * note is always in the list while a dose is, a day before the last one set. Made-up doses. Dec 7 2026 is a Monday.
 */
class OpenWaypointNoteTest {
  private val now = LocalDateTime(2026, 12, 7, 12, 0)

  private fun dose(id: Long, time: String, recurrence: String? = "Day/1/", day: String = "2026-12-07") =
    ItemEntity(id = id, kind = "Reminder", title = "Made-up pill $id", dueDate = day, dueTime = time, dose = true, recurrence = recurrence)

  private fun row(dose: ItemEntity) = ReminderEntity(id = 20 + dose.id, itemId = dose.id, remindAt = "${dose.dueDate}T${dose.dueTime}:00")

  private fun plan(vararg doses: ItemEntity, at: LocalDateTime = now) = DoseNotifications.plan(doses.toList(), doses.map(::row), at)

  private fun plain(count: Int, every: Int = 10) =
    (0 until count).map { PhoneNotification("todo:$it", now.plusMinutes((it + 1L) * every), "Made-up $it", "", PhoneKind.Todo) }

  private fun note(list: List<PhoneNotification>) = list.singleOrNull { it.id == NotificationSchedule.MORE_ID }

  /** Soonest first, as the list is set. */
  private fun sorted(list: List<PhoneNotification>) = list.sortedWith(compareBy<PhoneNotification> { it.at }.thenBy { it.id })

  @Test
  fun with_a_dose_the_note_is_always_there_a_day_before_the_last_reminder_set() {
    val planned = plan(dose(4, "20:00"))
    assertEquals(LocalDateTime(2026, 12, 14, 20, 0), planned.last().at)
    val list = NotificationSchedule.merge(planned, emptyList(), now = now)
    // Nothing is left out for it, and it comes while one reminder is still to come.
    assertEquals(planned.map { it.id }, list.filter { it.id != NotificationSchedule.MORE_ID }.map { it.id })
    assertEquals(LocalDateTime(2026, 12, 13, 20, 0), note(list)!!.at)
    assertEquals("Open Waypoint to keep reminders coming.", note(list)!!.body)
    assertEquals(planned.last().id, list.last().id)
    assertTrue(list.zipWithNext().all { (a, b) -> a.at <= b.at })
  }

  @Test
  fun each_refill_moves_the_note_on_so_opening_waypoint_now_and_then_never_shows_it() {
    val pill = dose(4, "20:00")
    var at = now
    // Opened every other day for two weeks, the dose untaken and moved on at each midnight.
    repeat(7) {
      val today = pill.copy(dueDate = at.date.toString())
      val list = NotificationSchedule.merge(plan(today, at = at), emptyList(), now = at)
      val note = note(list)!!.at
      assertEquals(LocalDateTime(at.date.plusDays(6), pill.dueAt!!), note)
      assertTrue(note > at.plusMinutes(2 * 24 * 60))
      at = at.plusMinutes(2 * 24 * 60)
    }
  }

  @Test
  fun with_no_dose_there_is_no_note_until_the_list_is_cut() {
    assertNull(note(NotificationSchedule.merge(plain(12), emptyList(), now = now)))
    assertNull(DoseNotifications.openNoteAt(plain(12), now))
    // One dose that doesn't repeat has nothing to run out of.
    val once = dose(4, "20:00", recurrence = null)
    assertEquals(1, plan(once).size)
    assertNull(note(NotificationSchedule.merge(plan(once), emptyList(), now = now)))
    // 70 plain ones: cut as ever, the note just after the last one kept.
    val cut = NotificationSchedule.merge(plain(70), emptyList(), now = now)
    assertEquals(plain(70).take(63).map { it.id } + NotificationSchedule.MORE_ID, cut.map { it.id })
    assertEquals(cut[62].at.plusMinutes(1), cut.last().at)
  }

  @Test
  fun with_several_doses_the_note_goes_by_the_one_that_runs_out_first() {
    // The morning one was taken today, so it's set a day further than the afternoon one.
    val planned = plan(dose(4, "20:00"), dose(5, "08:00", day = "2026-12-08"), dose(6, "13:00"))
    val list = NotificationSchedule.merge(planned, emptyList(), now = now)
    assertEquals(LocalDateTime(2026, 12, 13, 13, 0), note(list)!!.at)
    assertEquals(planned.size + 1, list.size)
  }

  @Test
  fun a_dose_that_comes_less_often_than_the_days_set_ahead_still_has_its_next_one_set() {
    // Every two weeks, and one for the 20th of each month: nothing in the week after today's.
    val planned = plan(dose(4, "20:00", recurrence = "Week/2/"), dose(5, "09:00", recurrence = "Month/1/20", day = "2026-12-20"))
    assertEquals(
      listOf("dose:4@2026-12-07/2026-12-07T20:00:00", "dose:5@2026-12-20/2026-12-20T09:00:00", "dose:4@2026-12-21/2026-12-21T20:00:00", "dose:5@2027-01-20/2027-01-20T09:00:00"),
      planned.map { it.id },
    )
    // So the note isn't said every time one of them is: it waits for the day before the next one.
    assertEquals(LocalDateTime(2026, 12, 20, 20, 0), note(NotificationSchedule.merge(planned, emptyList(), now = now))!!.at)
    // Left since before its day: the ones gone by are skipped and the next one to come is still set.
    val late = plan(dose(4, "20:00", recurrence = "Week/2/"), at = LocalDateTime(2026, 12, 30, 12, 0))
    assertEquals(listOf("dose:4@2027-01-04/2027-01-04T20:00:00"), late.map { it.id })
  }

  @Test
  fun the_note_takes_one_of_the_64_places_and_the_furthest_reminder_waits() {
    val doses = plan(dose(4, "20:00"))
    assertEquals(8, doses.size)
    // 63 with the dose's: the note fits, and nothing is left out.
    val fits = NotificationSchedule.merge(plain(55) + doses, emptyList(), now = now)
    assertEquals(NotificationSchedule.MAX_PENDING, fits.size)
    assertEquals(LocalDateTime(2026, 12, 13, 20, 0), note(fits)!!.at)
    assertEquals((plain(55) + doses).map { it.id }.toSet(), fits.map { it.id }.toSet() - NotificationSchedule.MORE_ID)

    // 64: the one furthest off waits, as it would with 65, and the note goes by the last one kept.
    val all = sorted(plain(56) + doses)
    val full = NotificationSchedule.merge(plain(56) + doses, emptyList(), now = now)
    assertEquals(NotificationSchedule.MAX_PENDING, full.size)
    assertEquals(all.take(63).map { it.id }, full.filter { it.id != NotificationSchedule.MORE_ID }.map { it.id })
    assertEquals(LocalDateTime(2026, 12, 12, 20, 0), note(full)!!.at)
    // Without the time now nothing changes: 64 fit with no note.
    assertEquals(all.map { it.id }, NotificationSchedule.merge(plain(56) + doses, emptyList()).map { it.id })
  }

  @Test
  fun a_cut_list_keeps_the_same_ones_and_still_says_the_note_before_the_doses_stop() {
    val doses = plan(dose(4, "20:00"), dose(5, "21:00"))
    // 60 plain ones an hour apart from tomorrow morning, so the cut falls on Dec 10, among the doses' days.
    val later = (0 until 60).map { PhoneNotification("todo:$it", LocalDateTime(2026, 12, 8, 9, 0).plusMinutes(it * 60L), "Made-up $it", "", PhoneKind.Todo) }
    val all = sorted(later + doses)
    val before = NotificationSchedule.merge(later + doses, emptyList())
    val list = NotificationSchedule.merge(later + doses, emptyList(), now = now)
    // The same 63 are kept, with or without the dose's note: only where the note sits differs.
    assertEquals(all.take(63).map { it.id }, list.filter { it.id != NotificationSchedule.MORE_ID }.map { it.id })
    assertEquals(before.map { it.id }.toSet(), list.map { it.id }.toSet())
    assertEquals(NotificationSchedule.MORE_ID, before.last().id)
    // The last ones kept are Dec 9's, so the note comes the evening before, not after the last one kept.
    assertEquals(LocalDateTime(2026, 12, 9, 20, 0), list.last { DoseNotifications.cardOf(it.id)?.itemId == 4L }.at)
    assertEquals(LocalDateTime(2026, 12, 8, 20, 0), note(list)!!.at)
    assertEquals(LocalDateTime(2026, 12, 10, 17, 1), before.last().at)
    // Money waits only ever take places left over, and there are none.
    val money = listOf(PhoneNotification("money:1", now.plusMinutes(5), "Made-up bill", "", PhoneKind.Money))
    assertEquals(list.map { it.id }, NotificationSchedule.merge(later + doses, emptyList(), money = money, now = now).map { it.id })
  }
}
