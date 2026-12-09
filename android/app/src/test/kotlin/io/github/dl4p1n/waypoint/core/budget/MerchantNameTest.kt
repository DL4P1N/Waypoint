package io.github.dl4p1n.waypoint.core.budget

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ports the merchant name cases of the PC's BudgetTests.cs, plus SearchIndex.Words from its SearchReadsTests.cs. The
 * phone has no bank profile, so only the built-in chains and the clean-up rules apply.
 */
class MerchantNameTest {
  private fun assertClean(expected: String, raw: String) = assertEquals(raw, expected, MerchantName.clean(raw))

  @Test
  fun merchant_names_become_readable() {
    assertClean("Kroger", "KROGER #12")
    assertClean("Bigbox Store", "BIGBOX STORE 800-555-0100 ZZ")
    assertClean("Whole Foods", "WHOLEFDS MKT 10234")
    assertClean("Megamart Online Megamart.Example/Bill", "MEGAMART ONLINE MEGAMART.EXAMPLE/BILL")
    assertClean("Blue Plate", "TST*BLUE PLATE Oakhaven ZZ")
    assertClean("Streamco* Monthly Sub", "STREAMCO* MONTHLY SUB")
    assertClean("Domino's", "DOMINO'S 1234")
    assertClean("Corner Mart", "CORNER MART OAKHAVEN ZZ")
    assertClean("Corner Mart", "CORNER MART  OAKHAVEN")
    assertClean("Quickride", "SQ *QUICKRIDE")
    assertClean("Pixel Cinema", "Pixel Cinema Oakhaven ZZ")
    assertClean("Zentrix, Inc", "ZENTRIX, INC 8005550199 ZZ")
  }

  @Test
  fun without_a_profile_a_store_number_is_just_cut_off() {
    assertClean("Megamart", "MEGAMART #12 OAKHAVEN ZZ")
    assertClean("Kroger", "KROGER #123")
  }

  @Test
  fun a_name_that_is_already_readable_is_kept_as_it_is() {
    assertClean("Trader Joe's", "Trader Joe's")
  }

  @Test
  fun words_drop_short_and_filler_words_and_a_plural_matches_its_singular() {
    assertEquals(listOf("grocery", "coffee"), SearchWords.words("the grocery and coffees!"))
    assertEquals(listOf("Headphone"), SearchWords.words("Headphones, headphones (what)"))
    assertEquals(emptyList<String>(), SearchWords.words(null))
    assertEquals(emptyList<String>(), SearchWords.words("is it on"))
  }

  @Test
  fun a_note_is_mentioned_when_any_of_its_words_appears() {
    assertEquals(true, SearchWords.mentions("Bought new headphones today", "headphone"))
    assertEquals(false, SearchWords.mentions("Bought a keyboard", "headphone"))
  }
}
