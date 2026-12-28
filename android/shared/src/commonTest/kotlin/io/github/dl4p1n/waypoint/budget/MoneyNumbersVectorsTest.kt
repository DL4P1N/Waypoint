package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.core.money.Decimal
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** The money numbers set in Settings, against the cases the PC runs too (MoneyNumbersVectorsTests.cs). */
class MoneyNumbersVectorsTest {
  private fun cases(kind: String): List<JsonObject> =
    Json.parseToJsonElement(RepoFiles.text("shared/budget/money-numbers-vectors.json")).jsonObject.getValue(kind).jsonArray.map { it.jsonObject }

  private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

  private fun read(case: JsonObject): MoneyNumbers {
    val saved = case.getValue("saved").jsonObject
    return MoneyNumbers.read { saved[it]?.jsonPrimitive?.content }
  }

  @Test
  fun what_is_saved_is_used_and_anything_else_is_the_usual_number() {
    for (case in cases("read")) {
      val numbers = read(case)
      val expected = MoneyNumbers(case.text("take_home"), case.getValue("lag_days").jsonPrimitive.int, case.getValue("minimum_cents").jsonPrimitive.long, case.getValue("target_cents").jsonPrimitive.long)
      assertEquals(expected, numbers, case.toString())
      assertEquals(case.getValue("top_cents").jsonPrimitive.long, numbers.cushionTopCents, case.toString())
    }
  }

  @Test
  fun what_is_typed_is_saved_or_says_why_not() {
    for (case in cases("typed")) {
      val which = MoneyNumber.entries.single { it.key == case.text("box") }
      assertEquals(TypedNumber(case.getValue("value").jsonPrimitive.contentOrNull, case.text("says")), MoneyNumbers.typed(which, case.text("typed")), case.toString())
    }
  }

  @Test
  fun paychecks_use_the_share_and_the_days() {
    val paycheck = ScheduledItem("Paycheck", 85_000, listOf(10, 25), true)
    for (case in cases("pay")) {
      val numbers = read(case)
      assertEquals(case.getValue("cents").jsonPrimitive.long, PayEstimate.cents(Decimal.parse(case.text("hours")), Decimal.parse(case.text("rate")), numbers), case.toString())
      assertEquals(LocalDate.parse(case.text("from")) to LocalDate.parse(case.text("through")), PayEstimate.period(paycheck, LocalDate.parse(case.text("payday")), numbers), case.toString())
    }
  }
}
