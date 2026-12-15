package io.github.dl4p1n.waypoint.core.evening

import kotlin.time.toKotlinInstant
import io.github.dl4p1n.waypoint.calendar.Commitment
import io.github.dl4p1n.waypoint.calendar.CommitmentSource
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tonight's checklist and the words of each stage, as the PC's WindDownTests. Made-up names. */
class BedtimeRoutineTest {
  private val settings = BedtimeSettings(eveningStepName = "Made up stretch", windDownStepName = "Dim the lights", routineSteps = listOf("Pack the bag"))
  private val schedule =
    BedtimeSchedule(settings, { day -> if (day.dayOfWeek == DayOfWeek.TUESDAY) MorningCommitment(day.atTime(9, 30), "CS 101", 15) else null })
  private val night = LocalDate.of(2026, 11, 3)
  private val bedtime = LocalDateTime.of(2026, 11, 3, 0, 30)

  @Test
  fun the_list_is_the_named_steps_then_teeth_the_project_and_extras() {
    assertEquals(listOf("Made up stretch", "Dim the lights", "Brush teeth", "Save project", "Pack the bag"), BedtimeRoutine.steps(settings))
    assertEquals(listOf("Brush teeth", "Save project"), BedtimeRoutine.steps(BedtimeSettings(eveningStepMinutes = null, windDownStepMinutes = null)))
  }

  @Test
  fun the_status_shows_only_during_the_wind_down_and_a_saved_spot_counts() {
    assertNull(BedtimeRoutine.status(schedule, LocalDateTime.of(2026, 11, 2, 20, 0), emptySet(), null))
    val now = bedtime.minusMinutes(40)
    val status = BedtimeRoutine.status(schedule, now, setOf("Brush teeth"), lastSpotSaved = now.minusMinutes(5))!!
    assertEquals(night, status.plan.morning)
    assertTrue(status.steps.first { it.label == "Brush teeth" }.done)
    assertTrue(status.steps.first { it.label == "Save project" }.done)
    assertFalse(status.steps.first { it.label == "Made up stretch" }.done)
    assertEquals("Bed by 12:30 AM for CS 101", BedtimeRoutine.label(status.plan))
    // A spot saved before the wind-down started is yesterday's work.
    val earlier = BedtimeRoutine.status(schedule, now, emptySet(), lastSpotSaved = LocalDateTime.of(2026, 11, 2, 18, 0))!!
    assertFalse(earlier.steps.first { it.label == "Save project" }.done)
  }

  @Test
  fun a_step_is_found_by_name_or_by_its_words() {
    val steps = BedtimeRoutine.steps(settings)
    assertEquals("Brush teeth", BedtimeRoutine.match(steps, "teeth"))
    assertEquals("Save project", BedtimeRoutine.match(steps, "my spot"))
    assertEquals("Dim the lights", BedtimeRoutine.match(steps, "dim the lights"))
    assertEquals("Pack the bag", BedtimeRoutine.match(steps, "bag"))
    assertNull(BedtimeRoutine.match(steps, "laundry"))
  }

  @Test
  fun replies_say_what_is_left() {
    assertEquals("Checked off brush teeth. Left tonight: save project.", BedtimeRoutine.marked("Brush teeth", true, listOf("Save project")).text)
    assertEquals("Unchecked brush teeth.", BedtimeRoutine.marked("Brush teeth", false, emptyList()).text)
    assertEquals("Bedtime reminder back in 15 minutes.", BedtimeRoutine.snoozed(15).text)
  }

  @Test
  fun each_stage_says_the_pcs_words() {
    val plan = schedule.plan(LocalDateTime.of(2026, 11, 2, 20, 0))
    fun say(task: BedtimeTask, spot: Boolean = false, working: String? = null, also: List<BedtimeTask>? = null) =
      BedtimeRoutine.describe(BedtimeReminder(task, plan, also), spot, working, settings)
    assertEquals("Choose one last thing to finish" to "Bed by 12:30 AM for CS 101.", say(BedtimeTask.HeadsUp))
    assertEquals(
      "Let's write down where you stopped" to "Use Save my spot to write where you are on Made up essay and what's next.\nBed by 12:30 AM for CS 101.",
      say(BedtimeTask.SaveSpot, working = "Made up essay"),
    )
    assertEquals("Your spot is saved" to "Bed by 12:30 AM for CS 101.", say(BedtimeTask.SaveSpot, spot = true))
    assertEquals("Time for made up stretch" to "Bed by 12:30 AM for CS 101.", say(BedtimeTask.EveningStep))
    assertEquals("Save your stopping point?" to "Last call before bed. Bed by 12:30 AM for CS 101.", say(BedtimeTask.WrapUp))
    assertEquals(
      "Time for dim the lights" to "Bed by 12:30 AM for CS 101.\nAlso: made up stretch",
      say(BedtimeTask.WindDownStep, also = listOf(BedtimeTask.EveningStep)),
    )
    assertEquals("Bedtime" to "Time to head to bed for CS 101. Snooze if you need a little longer.", say(BedtimeTask.Bed))
  }

  @Test
  fun a_saved_spot_quiets_the_save_spot_stage_and_its_button() {
    val plan = schedule.plan(LocalDateTime.of(2026, 11, 2, 20, 0))
    assertTrue(BedtimeRoutine.skips(BedtimeReminder(BedtimeTask.SaveSpot, plan), spotSaved = true))
    assertFalse(BedtimeRoutine.skips(BedtimeReminder(BedtimeTask.SaveSpot, plan, listOf(BedtimeTask.EveningStep)), spotSaved = true))
    assertTrue(BedtimeRoutine.offersSaveSpot(BedtimeReminder(BedtimeTask.WrapUp, plan), spotSaved = false))
    assertFalse(BedtimeRoutine.offersSaveSpot(BedtimeReminder(BedtimeTask.WrapUp, plan), spotSaved = true))
  }

  @Test
  fun tonight_is_described_for_settings() {
    val plan = schedule.plan(LocalDateTime.of(2026, 11, 2, 20, 0))
    assertEquals("Bed by 12:30 AM for CS 101.", BedtimeRoutine.describeTonight(plan, null))
    val free = schedule.plan(LocalDateTime.of(2026, 11, 3, 20, 0))
    assertEquals(BedtimeRoutine.NOTHING_TONIGHT, BedtimeRoutine.describeTonight(free, null))
    val all = BedtimeStatus(plan, listOf(RoutineStep("Brush teeth", true)))
    assertEquals("Bed by 12:30 AM for CS 101. Everything's checked off.", BedtimeRoutine.describeTonight(plan, all))
  }

  @Test
  fun the_morning_commitment_reads_in_the_users_zone() {
    val zone = java.time.ZoneId.of("America/Chicago")
    val start = java.time.ZonedDateTime.of(2026, 11, 3, 15, 30, 0, 0, java.time.ZoneOffset.UTC)
    val c =
      io.github.dl4p1n.waypoint.calendar.Commitment(
        start.toInstant().toKotlinInstant(), start.plusHours(1).toInstant().toKotlinInstant(), "CS 101", io.github.dl4p1n.waypoint.core.calendar.EventType.Class,
        io.github.dl4p1n.waypoint.calendar.CommitmentSource.Regular, "entry-1", travelMinutes = 20,
      )
    val m = MorningCommitment.of(c, zone)
    assertEquals(LocalTime.of(9, 30), m.start.toLocalTime())
    assertEquals(LocalTime.of(9, 10), m.leaveAt.toLocalTime())
  }
}
