package io.github.dl4p1n.waypoint.data.evening

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.evening.BedtimeChoices
import io.github.dl4p1n.waypoint.evening.BedtimeTask
import io.github.dl4p1n.waypoint.evening.EveningNotice
import io.github.dl4p1n.waypoint.evening.WeeklyHours
import io.github.dl4p1n.waypoint.evening.WorkDate
import io.github.dl4p1n.waypoint.data.MigrationTesting
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.inMemory
import io.github.dl4p1n.waypoint.evening.EveningNotices
import io.github.dl4p1n.waypoint.evening.EveningStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The shared EveningStore on the app's real database (with its sync triggers), and the Android pieces around it: the
 * "PC in use, post quietly" check and the old sent-stages string set taken in. Made-up week; Dec 7 2026 is a Monday.
 */
@RunWith(AndroidJUnit4::class)
class EveningStoreAndroidTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private lateinit var db: WaypointDatabase
  private lateinit var repo: EveningStore
  private var now = LocalDateTime(2026, 12, 7, 21, 0)
  private val monday = LocalDate(2026, 12, 7)
  private val sent = ArrayList<Pair<EveningNotice, Boolean>>()

  @Before
  fun open() {
    db = WaypointDatabase.inMemory(context)
    val prefs = context.getSharedPreferences("evening-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
    repo = EveningStore(db, { now }, EveningPrefs.local(prefs), zone = { TimeZone.of("America/Chicago") })
  }

  @After fun close() = db.close()

  private fun rows(query: String) = MigrationTesting.rows(db.openHelper.writableDatabase, query)

  private fun t(h: Int, m: Int = 0) = LocalTime(h, m)

  @Test
  fun regular_hours_replace_a_days_hours_and_come_back_with_undo() = runTest {
    assertEquals("Work saved: Monday, Tuesday, 9:00 AM to 5:00 PM.", repo.setWeekly(listOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY), t(9), t(17)).text)
    repo.setWeekly(listOf(DayOfWeek.TUESDAY), t(12), t(16))
    assertEquals(listOf(WeeklyHours(DayOfWeek.MONDAY, t(9), t(17)), WeeklyHours(DayOfWeek.TUESDAY, t(12), t(16))), repo.weekly())
    assertEquals(listOf("Monday", "Tuesday"), rows("SELECT day FROM work_hours ORDER BY day").map { it["day"] })

    assertEquals("Off your regular hours: Monday.", repo.removeWeekly(DayOfWeek.MONDAY).text)
    // Tuesday's old hours and Monday's: each change of a day's hours is a new row, as on the PC.
    assertEquals(2, rows("SELECT uid FROM tombstones WHERE table_name = 'work_hours'").size)
    assertEquals("Work saved: Monday, 9:00 AM to 5:00 PM.", repo.putWeeklyBack(WeeklyHours(DayOfWeek.MONDAY, t(9), t(17))).text)
    assertTrue(repo.putWeeklyBack(WeeklyHours(DayOfWeek.MONDAY, t(8), t(12))).isAnswer)
  }

  @Test
  fun a_shift_or_day_off_takes_the_place_of_the_usual_hours() = runTest {
    repo.setWeekly(listOf(DayOfWeek.TUESDAY), t(9), t(17))
    val tuesday = LocalDate(2026, 12, 8)
    assertEquals("Work saved: Tuesday, Dec 8, 7:00 AM to 11:00 AM.", repo.addShift(tuesday, t(7), t(11)).text)
    assertEquals(listOf(t(7)), repo.shiftsOn(tuesday).map { it.start })
    assertEquals("Off work Tuesday, Dec 8.", repo.setDayOff(tuesday).text)
    assertEquals(emptyList<Any>(), repo.shiftsOn(tuesday))
    assertEquals(1, rows("SELECT * FROM work_dates").size)

    assertEquals("Tuesday, Dec 8 is back to the usual hours.", repo.removeDate(tuesday).text)
    assertEquals(listOf(t(9)), repo.shiftsOn(tuesday).map { it.start })
    assertEquals("Off work Tuesday, Dec 8.", repo.putDatesBack(listOf(WorkDate(tuesday, null, null))).text)
    assertEquals(emptyList<Any>(), repo.shiftsOn(tuesday))
  }

  @Test
  fun synced_settings_are_one_row_per_key_with_the_pcs_uid() = runTest {
    assertEquals(15, repo.commuteMinutes())
    assertEquals("Commute saved: 0 minutes.", repo.setWorkFromHome(true).text)
    repo.setWorkFromHome(true)
    assertEquals(0, repo.commuteMinutes())
    assertTrue(repo.setHourlyRate(0).isAnswer)
    assertEquals("Hourly rate is now $22.50. Paychecks are estimated from your shifts at that rate.", repo.setHourlyRate(2_250).text)
    assertNull(repo.setChoices(BedtimeChoices(sleepHours = 7.5, eveningStepName = "Made up stretch")))
    assertEquals("Sleep has to be between 5 and 12 hours.", repo.setChoices(BedtimeChoices(sleepHours = 3.0)))

    val prefs = rows("SELECT uid, value FROM preferences ORDER BY uid").associate { it["uid"] to it["value"] }
    assertEquals(setOf("pref:bedtime_choices", "pref:hourly_rate", "pref:work_commute_minutes"), prefs.keys)
    assertEquals("22.5", prefs["pref:hourly_rate"])
    assertEquals("0", prefs["pref:work_commute_minutes"])
    assertEquals(7.5, repo.bedtimeSettings().sleepHours, 0.0)
    assertEquals("Made up stretch", repo.bedtimeSettings().eveningStepLabel())
  }

  @Test
  fun check_offs_are_kept_per_night_and_unchecking_deletes() = runTest {
    val night = LocalDate(2026, 12, 8)
    repo.setMark(night, "Brush teeth", true)
    repo.setMark(night, "Brush teeth", true)
    assertEquals(setOf("Brush teeth"), repo.marks(night))
    repo.setMark(night, "Brush teeth", false)
    assertEquals(emptySet<String>(), repo.marks(night))
    assertEquals(1, rows("SELECT * FROM tombstones WHERE table_name = 'bedtime_marks'").size)
  }

  @Test
  fun bedtime_runs_from_work_hours_and_a_stage_is_quiet_while_the_pc_is_in_use() = runTest {
    repo.setWeekly(listOf(DayOfWeek.TUESDAY), t(8), t(16))
    repo.setWorkFromHome(true)
    val notices =
      object : EveningNotices {
        override fun stage(stage: EveningNotice.Stage, quiet: Boolean) {
          sent += stage to quiet
        }

        override fun summary(summary: EveningNotice.Summary) {
          sent += summary to false
        }
      }
    // Bed at 11:15 PM for an 8 AM shift from home.
    assertEquals("Bed by 11:15 PM for work.", repo.describeTonight())
    now = LocalDateTime(2026, 12, 7, 21, 45)
    repo.checkDue(notices) { true }
    val (stage, quiet) = sent.single()
    assertEquals(BedtimeTask.HeadsUp, (stage as EveningNotice.Stage).task)
    // The paired PC is in use and shows its own, so the phone's is quiet.
    assertTrue(quiet)
    assertEquals(LocalDateTime(2026, 12, 7, 22, 0), repo.nextAt())

    val tonight = repo.tonight()!!
    assertFalse(tonight.steps.any { it.done })
    assertEquals("Checked off brush teeth. Left tonight: evening step, wind-down step, save project.", repo.markStep("teeth", true).text)
    assertEquals("Bedtime reminder back in 15 minutes.", repo.snooze().text)
    assertEquals("No more bedtime reminders tonight.", repo.skip().text)
    sent.clear()
    now = LocalDateTime(2026, 12, 7, 23, 15)
    repo.checkDue(notices) { true }
    assertEquals(emptyList<Any>(), sent)
  }

  @Test
  fun stages_sent_before_the_update_are_not_sent_again() = runTest {
    // As the app kept them before the evening was shared: a string set in the same file.
    val prefs = context.getSharedPreferences("evening-old-test", Context.MODE_PRIVATE)
    prefs.edit().clear().putStringSet(EveningPrefs.OLD_SENT, setOf("2026-12-08|HeadsUp")).putBoolean("briefing_on", false).commit()
    repo = EveningStore(db, { now }, EveningPrefs.local(prefs), zone = { TimeZone.of("America/Chicago") })
    assertFalse(prefs.contains(EveningPrefs.OLD_SENT))
    assertTrue(repo.local.wasSent(LocalDate(2026, 12, 8), BedtimeTask.HeadsUp))
    assertFalse(repo.local.briefingOn)

    repo.setWeekly(listOf(DayOfWeek.TUESDAY), t(8), t(16))
    repo.setWorkFromHome(true)
    now = LocalDateTime(2026, 12, 7, 21, 45)
    repo.checkDue(
      object : EveningNotices {
        override fun stage(stage: EveningNotice.Stage, quiet: Boolean) {
          sent += stage to quiet
        }

        override fun summary(summary: EveningNotice.Summary) {}
      }
    )
    assertEquals(emptyList<Any>(), sent)
  }
}
