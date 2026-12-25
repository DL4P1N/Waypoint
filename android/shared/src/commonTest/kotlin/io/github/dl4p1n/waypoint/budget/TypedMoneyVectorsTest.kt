package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.evening.Work
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** What a money box reads as, against the cases the PC runs too (TypedMoneyVectorsTests.cs): the budget forms' boxes and hourly pay. */
class TypedMoneyVectorsTest {
  @Test
  fun every_shared_case_reads_as_expected() {
    val cases = Json.parseToJsonElement(RepoFiles.text("shared/budget/typed-money-vectors.json")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    assertTrue(cases.size >= 40, "The shared file should hold at least 40 cases, has ${cases.size}")
    for (case in cases) {
      val typed = case.getValue("typed").jsonPrimitive.content
      val cents = case.getValue("cents").jsonPrimitive.longOrNull
      val asks = case.getValue("asks").jsonPrimitive.contentOrNull
      assertEquals(cents, TypedMoney.cents(typed), "\"$typed\" in a budget form")
      assertEquals(cents, TypedMoney.cents(typed, Work::parseCents), "\"$typed\" as hourly pay")
      assertEquals(asks, TypedMoney.question(typed), "\"$typed\": what it asks")
      assertEquals(asks ?: Work.RATE_HINT, TypedMoney.problem(typed, Work.RATE_HINT, Work::parseCents), "\"$typed\": what hourly pay says")
    }
  }
}
