package io.github.dl4p1n.waypoint.evening

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalTime

/** bedtime_choices as the PC writes and reads it (System.Text.Json's default names, nulls included). Ported from the Android app. */
class BedtimeChoicesTest {
  @Test
  fun written_the_way_the_pc_writes_it() {
    val choices = BedtimeChoices(7.5, 30, "23:30", true, false, listOf("Pack the bag"), true, false, "Made up stretch", null)
    assertEquals(
      """{"SleepHours":7.5,"ReadyMinutes":30,"LatestBedtime":"23:30","EveningStep":true,"WindDownStep":false,"RoutineSteps":["Pack the bag"],""" +
        """"QuietAfterWrapUp":true,"LateCheckIns":false,"EveningStepName":"Made up stretch","WindDownStepName":null}""",
      choices.serialize(),
    )
    assertEquals(choices, BedtimeChoices.parse(choices.serialize()))
    assertEquals("""{"SleepHours":8,""", BedtimeChoices(sleepHours = 8.0).serialize().take(16))
  }

  @Test
  fun the_pcs_json_reads_back_and_anything_unreadable_is_no_choices() {
    val pc = """{"SleepHours":8,"ReadyMinutes":45,"LatestBedtime":null,"EveningStep":true,"WindDownStep":true,"RoutineSteps":[],"QuietAfterWrapUp":false,"LateCheckIns":true,"EveningStepName":"Evening step","WindDownStepName":"Wind-down step"}"""
    val read = BedtimeChoices.parse(pc)
    assertEquals(8.0, read.sleepHours!!, 0.0)
    assertEquals(true, read.lateCheckIns)
    assertEquals(BedtimeChoices.NONE, BedtimeChoices.parse("not json"))
    assertEquals(BedtimeChoices.NONE, BedtimeChoices.parse("""{"SleepHours":"lots"}"""))
    assertEquals(BedtimeChoices.NONE, BedtimeChoices.parse(null))
  }

  @Test
  fun choices_lay_over_the_base_and_a_step_turned_back_on_uses_its_timing() {
    val base = BedtimeSettings(eveningStepMinutes = null)
    val applied = BedtimeChoices(sleepHours = 7.0, latestBedtime = "00:30", eveningStep = true, windDownStep = false, eveningStepName = "  ").applyTo(base)
    assertEquals(7.0, applied.sleepHours, 0.0)
    assertEquals(LocalTime(0, 30), applied.latestBedtime)
    assertEquals(75, applied.eveningStepMinutes)
    assertNull(applied.windDownStepMinutes)
    assertEquals(BedtimeSettings.DEFAULT_EVENING_STEP_NAME, applied.eveningStepLabel())
  }

  @Test
  fun problems_are_the_pcs_words() {
    assertEquals("Sleep has to be between 5 and 12 hours.", BedtimeChoices(sleepHours = 4.0).problem())
    assertEquals("Getting ready has to be between 0 and 240 minutes.", BedtimeChoices(readyMinutes = 241).problem())
    assertEquals("Try a latest bedtime like 1:00 AM.", BedtimeChoices(latestBedtime = "1am").problem())
    assertEquals("Keep the routine to 10 steps or fewer.", BedtimeChoices(routineSteps = List(11) { "Step $it" }).problem())
    assertEquals("Keep each wind-down step's name to 40 characters or fewer.", BedtimeChoices(eveningStepName = "x".repeat(41)).problem())
    assertNull(BedtimeChoices(sleepHours = 12.0, readyMinutes = 0).problem())
  }

  @Test
  fun typed_steps_are_trimmed_with_blanks_and_repeats_dropped() {
    assertEquals(listOf("Pack the bag", "Lay out clothes"), BedtimeChoices.cleanSteps(listOf(" Pack the bag ", "", "pack the bag", "Lay out clothes")))
  }

  @Test
  fun hours_of_sleep_typed_with_a_comma_are_read_as_with_a_point() {
    // A number pad whose decimal key is a comma has no point to type.
    assertEquals(7.5, BedtimeChoices.typedHours("7,5"))
    assertEquals(7.5, BedtimeChoices.typedHours(" 7.5 "))
    assertEquals(8.0, BedtimeChoices.typedHours("8"))
    assertNull(BedtimeChoices.typedHours("eight"))
    assertNull(BedtimeChoices.typedHours("7,5,2"))
    assertNull(BedtimeChoices.typedHours("NaN"))
    assertNull(BedtimeChoices.typedHours(""))
  }
}
