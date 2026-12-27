package io.github.dl4p1n.waypoint.core

import io.github.dl4p1n.waypoint.filters.TodoFilters
import io.github.dl4p1n.waypoint.find.SearchDoc
import io.github.dl4p1n.waypoint.find.SearchIndex
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.Test

/** What the iPhone keyboard's Smart Punctuation typed, put back straight. */
class SmartPunctuationTest {
  @Test
  fun curly_quotes_go_straight_and_the_text_keeps_its_length() {
    val typed = "Mom\u2019s \u201Cbig\u201D day \u2018soon\u2019 \u2014 ok"
    val straight = SmartPunctuation.straightQuotes(typed)
    assertEquals("Mom's \"big\" day 'soon' \u2014 ok", straight)
    assertEquals(typed.length, straight.length)
    val plain = "nothing to change"
    assertSame(plain, SmartPunctuation.straightQuotes(plain))
  }

  @Test
  fun a_title_typed_on_the_iphone_is_found_by_the_same_words_typed_on_the_pc() {
    val title = SmartPunctuation.straightQuotes("Mom\u2019s birthday")
    assertTrue(TodoFilters.matchesSearch("mom's", listOf(title)))
    assertEquals(1, SearchIndex.find(listOf(SearchDoc(1, title, null)), "mom's").size)
    // And the iPhone's own search box finds what the PC typed.
    assertTrue(TodoFilters.matchesSearch(SmartPunctuation.straightQuotes("don\u2019t"), listOf("Don't forget the keys")))
  }

  @Test
  fun one_typed_mark_goes_back_and_a_paste_stays() {
    assertEquals("'", SmartPunctuation.asTyped("", "\u2019"))
    assertEquals("\"", SmartPunctuation.asTyped("", "\u201C"))
    assertEquals("--", SmartPunctuation.asTyped("-", "\u2014"))
    assertEquals("\u2014", SmartPunctuation.asTyped("", "\u2014"))
    assertEquals("x", SmartPunctuation.asTyped("-", "x"))
    assertEquals("\u201Ca\u201D", SmartPunctuation.asTyped("", "\u201Ca\u201D"))
  }
}
