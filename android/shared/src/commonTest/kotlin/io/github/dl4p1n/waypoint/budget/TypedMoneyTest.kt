package io.github.dl4p1n.waypoint.budget

import io.github.dl4p1n.waypoint.evening.Work
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TypedMoneyTest {
  @Test
  fun a_comma_before_one_or_two_digits_is_the_decimal_mark_not_thousands() {
    // The iPhone's number pad has only "," where the region writes decimals with one; this was saved as $1,250.00.
    assertEquals(1250L, TypedMoney.cents("12,50"))
    assertEquals(950L, TypedMoney.cents("9,5"))
    assertEquals(1550L, TypedMoney.cents("15,50"))
    assertEquals(50L, TypedMoney.cents(",5"))
    assertEquals(1200L, TypedMoney.cents("12,"))
    assertEquals(1250L, TypedMoney.cents("$12,50"))
  }

  @Test
  fun a_point_still_reads_as_it_did() {
    assertEquals(1250L, TypedMoney.cents("12.50"))
    assertEquals(1250L, TypedMoney.cents("12.5"))
    assertEquals(1200L, TypedMoney.cents(" 12 "))
    assertEquals(50L, TypedMoney.cents(".5"))
    assertEquals(1L, TypedMoney.cents("0.005"))
    assertEquals(120000L, TypedMoney.cents("1200"))
  }

  @Test
  fun with_both_marks_the_last_one_is_the_decimal_mark() {
    assertEquals(125050L, TypedMoney.cents("$1,250.50"))
    assertEquals(125050L, TypedMoney.cents("1.250,50"))
    assertEquals(125000L, TypedMoney.cents("1,250.00"))
    assertEquals(125000L, TypedMoney.cents("1.250,00"))
    assertEquals(123456789L, TypedMoney.cents("1,234,567.89"))
    assertEquals(123456789L, TypedMoney.cents("1.234.567,89"))
  }

  @Test
  fun a_mark_typed_more_than_once_groups_thousands() {
    assertEquals(125000000L, TypedMoney.cents("1,250,000"))
    assertEquals(125000000L, TypedMoney.cents("1.250.000"))
    assertEquals(100_000_000_000_000L, TypedMoney.cents("1,000,000,000,000"))
  }

  @Test
  fun one_mark_before_exactly_three_digits_could_be_either_so_nothing_is_saved() {
    assertEquals(TypedAmount.Unclear(thousands = "1250", decimal = "1.250"), TypedMoney.read("1,250"))
    assertEquals(TypedAmount.Unclear(thousands = "1250", decimal = "1.250"), TypedMoney.read("1.250"))
    assertNull(TypedMoney.cents("1,250"))
    assertNull(TypedMoney.cents("1.250"))
    assertNull(TypedMoney.cents("12,500"))
    assertNull(TypedMoney.cents("$999.999"))
  }

  @Test
  fun the_question_names_both_amounts_and_how_to_type_each_with_the_mark_that_was_typed() {
    assertEquals("\"1,250\" could be $1,250.00 or $1.25. Type it as 1250 or 1,25.", TypedMoney.question("1,250"))
    assertEquals("\"1.250\" could be $1,250.00 or $1.25. Type it as 1250 or 1.25.", TypedMoney.question("1.250"))
    assertEquals("\"12,345\" could be $12,345.00 or $12.35. Type it as 12345 or 12,35.", TypedMoney.question(" $12,345 "))
    // Each way it says to type is then read one way.
    assertEquals(125000L, TypedMoney.cents("1250"))
    assertEquals(125L, TypedMoney.cents("1,25"))
    assertEquals(125L, TypedMoney.cents("1.25"))
  }

  @Test
  fun an_amount_with_one_reading_has_no_question_and_a_form_says_its_usual_example() {
    assertNull(TypedMoney.question("12,50"))
    assertNull(TypedMoney.question("1,250.50"))
    assertNull(TypedMoney.question("twelve"))
    assertEquals(BudgetOps.BAD_MONEY, TypedMoney.problem("twelve"))
    assertEquals("\"1,250\" could be $1,250.00 or $1.25. Type it as 1250 or 1,25.", TypedMoney.problem("1,250"))
  }

  @Test
  fun three_digits_after_a_mark_are_decimals_when_they_cannot_be_thousands() {
    assertEquals(25L, TypedMoney.cents("0,250"))
    assertEquals(25L, TypedMoney.cents("0.250"))
    assertEquals(123457L, TypedMoney.cents("1234,567"))
    assertEquals(123L, TypedMoney.cents("1,2345"))
  }

  @Test
  fun what_is_not_an_amount_is_refused() {
    assertNull(TypedMoney.cents(""))
    assertNull(TypedMoney.cents("-3"))
    assertNull(TypedMoney.cents("twelve"))
    assertNull(TypedMoney.cents("1.2.3"))
    assertNull(TypedMoney.cents("1,2,3"))
    assertNull(TypedMoney.cents("1,25.50"))
    assertNull(TypedMoney.cents("1.250,000.5"))
    assertNull(TypedMoney.cents(","))
    assertNull(TypedMoney.cents("."))
    assertNull(TypedMoney.cents("12 50"))
    // Past the largest amount, as the PC's ParseCents.
    assertNull(TypedMoney.cents("1,000,000,000,000.01"))
    assertNull(TypedMoney.cents("12345678901234567"))
  }

  @Test
  fun hourly_pay_is_read_the_same_way_with_its_own_limits() {
    assertEquals(1550L, TypedMoney.cents("15,50", Work::parseCents))
    assertEquals(950L, TypedMoney.cents("9,5", Work::parseCents))
    assertEquals(100_000L, TypedMoney.cents("1,000.00", Work::parseCents))
    assertNull(TypedMoney.cents("1,000", Work::parseCents))
    assertEquals("\"1,000\" could be $1,000.00 or $1.00. Type it as 1000 or 1,00.", TypedMoney.problem("1,000", Work.RATE_HINT, Work::parseCents))
    assertEquals(Work.RATE_HINT, TypedMoney.problem("twenty", Work.RATE_HINT, Work::parseCents))
  }
}
