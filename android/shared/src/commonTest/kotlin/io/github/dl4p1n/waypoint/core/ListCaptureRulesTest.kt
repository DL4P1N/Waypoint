package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Which To do lines go on a list, by rule, where the PC's sorter decides with Claude. Fixed clock: Mon Nov 2, 2026, 10:00. */
class ListCaptureRulesTest {
  private val now = LocalDateTime(2026, 11, 2, 10, 0)
  private val lists = listOf("Packing", "Morning routine")

  private fun read(text: String) = ListCaptureRules.read(text, lists, now)

  /** The cases the PC's LocalCaptureExtras.ReadListAdd reads too. */
  @Test
  fun every_shared_case_reads_as_expected() {
    val root = Json.parseToJsonElement(RepoFiles.text("tests/vectors/list-capture.json")).jsonObject
    val shared = root.getValue("lists").jsonArray.map { it.jsonPrimitive.content }
    for (case in root.getValue("cases").jsonArray.map { it.jsonObject }) {
      val typed = case.getValue("in").jsonPrimitive.content
      val expected =
        case.getValue("list").takeUnless { it is JsonNull }?.let { list ->
          ListCapture(list.jsonPrimitive.content, case.getValue("entries").jsonArray.map { it.jsonPrimitive.content })
        }
      assertEquals(expected, ListCaptureRules.read(typed, shared, now), typed)
    }
  }

  @Test
  fun buy_puts_it_on_shopping() {
    assertEquals(ListCapture(Lists.SHOPPING, listOf("milk"), buying = true), read("buy milk"))
    assertEquals(ListCapture(Lists.SHOPPING, listOf("oat milk"), buying = true), read("Buy oat milk."))
    assertEquals(ListCapture(Lists.SHOPPING, listOf("milk", "eggs", "bread"), buying = true), read("buy milk, eggs, and bread"))
  }

  @Test
  fun amounts_and_names_that_look_like_a_day_or_a_repeat_still_go_on_shopping() {
    assertEquals(ListCapture(Lists.SHOPPING, listOf("1/2 gallon milk"), buying = true), read("buy 1/2 gallon milk"))
    assertEquals(ListCapture(Lists.SHOPPING, listOf("monthly bus pass"), buying = true), read("buy monthly bus pass"))
  }

  @Test
  fun and_alone_does_not_split() {
    assertEquals(ListCapture(Lists.SHOPPING, listOf("mac and cheese"), buying = true), read("buy mac and cheese"))
  }

  @Test
  fun buy_with_a_day_time_repeat_or_reminder_stays_on_to_do() {
    assertNull(read("buy a gift by friday"))
    assertNull(read("buy tickets tomorrow"))
    assertNull(read("buy milk at 5pm"))
    assertNull(read("buy dog food every week"))
    assertNull(read("buy flowers 11/14"))
  }

  @Test
  fun buy_must_lead_the_line() {
    assertNull(read("remind me to buy milk"))
    assertNull(read("call mom about what to buy"))
    assertNull(read("buy"))
    assertNull(read("buying a car"))
  }

  @Test
  fun add_to_shopping_in_its_ways() {
    assertEquals(ListCapture(Lists.SHOPPING, listOf("milk")), read("add milk to shopping"))
    assertEquals(ListCapture(Lists.SHOPPING, listOf("milk")), read("Add milk to my shopping list"))
    assertEquals(ListCapture(Lists.SHOPPING, listOf("milk")), read("add milk to the Shopping list."))
    assertEquals(ListCapture(Lists.SHOPPING, listOf("milk", "eggs")), read("add milk, eggs to shopping"))
  }

  @Test
  fun add_to_a_list_that_exists_uses_its_own_name() {
    assertEquals(ListCapture("Packing", listOf("sunscreen")), read("add sunscreen to packing"))
    assertEquals(ListCapture("Morning routine", listOf("stretch")), read("add stretch to my morning routine list"))
    assertEquals(ListCapture("Packing", listOf("a trip to the lake map")), read("add a trip to the lake map to packing"))
  }

  @Test
  fun add_to_anything_else_stays_on_to_do() {
    assertNull(read("add notes to the report"))
    assertNull(read("add milk to shopping tomorrow"))
    assertNull(read("add to shopping"))
    assertNull(read("add milk"))
  }
}
